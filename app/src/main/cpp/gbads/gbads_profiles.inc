/* ======================================================================
 * GBA DS 原本 profiles.c のゲーム固有コード（カスタム合成・仮想アドレス・
 * ライブビュー等）を、そのまま当方のエンジンで動く形に取り込んだもの。
 * 生成元: ~/workspace/.mgba-gbads-compose/work/extract_profiles.py
 * （テーブル部＝MapProfile 配列と、リポジトリ照合・ダンプ判定などの
 * ホスト側の関数は除く。それらは JSON プロファイル側が担う。）
 * ====================================================================== */
/* ---- logo_masks.c から、実装部が参照するマスク ---- */
static const uint16_t runsM12[783] = {
	46, 11, 213, 17, 208, 21, 204, 25, 201, 27, 199, 29, 145, 8, 8, 5,
	17, 5, 9, 31, 7, 20, 5, 5, 13, 5, 5, 20, 5, 17, 16, 5,
	20, 10, 7, 5, 17, 5, 8, 33, 6, 20, 5, 5, 13, 5, 5, 20,
	5, 18, 14, 6, 18, 14, 5, 6, 15, 6, 7, 35, 5, 20, 5, 5,
	13, 5, 5, 20, 5, 19, 13, 6, 17, 16, 4, 6, 15, 6, 6, 37,
	4, 20, 5, 5, 13, 5, 5, 20, 5, 20, 11, 7, 16, 18, 3, 7,
	13, 7, 6, 37, 12, 5, 12, 5, 13, 5, 5, 5, 20, 5, 10, 5,
	7, 11, 16, 19, 2, 7, 13, 7, 5, 39, 11, 5, 12, 5, 13, 5,
	5, 5, 20, 5, 11, 4, 7, 11, 15, 20, 2, 8, 11, 8, 5, 39,
	11, 5, 12, 5, 13, 5, 5, 5, 20, 5, 11, 4, 7, 11, 14, 9,
	4, 9, 1, 8, 11, 8, 4, 41, 10, 5, 12, 5, 13, 5, 5, 5,
	20, 5, 11, 4, 7, 11, 14, 7, 7, 8, 1, 9, 9, 4, 1, 4,
	4, 41, 10, 5, 12, 5, 13, 5, 5, 5, 20, 5, 11, 4, 7, 11,
	14, 7, 8, 7, 1, 4, 1, 4, 9, 4, 1, 4, 4, 41, 10, 5,
	12, 5, 13, 5, 5, 5, 20, 5, 11, 4, 7, 11, 16, 4, 9, 7,
	1, 4, 2, 4, 7, 4, 2, 4, 3, 43, 9, 5, 12, 5, 13, 5,
	5, 5, 20, 5, 11, 4, 12, 6, 6, 6, 6, 2, 9, 7, 1, 4,
	2, 4, 7, 4, 2, 4, 3, 43, 9, 5, 12, 5, 13, 5, 5, 5,
	20, 5, 11, 4, 12, 6, 6, 6, 17, 7, 1, 4, 3, 4, 5, 4,
	3, 4, 3, 43, 9, 5, 12, 23, 5, 5, 20, 5, 11, 4, 12, 6,
	6, 6, 16, 8, 1, 4, 3, 4, 5, 4, 3, 4, 3, 43, 9, 5,
	12, 23, 5, 14, 11, 5, 10, 5, 12, 6, 6, 6, 16, 8, 1, 4,
	4, 4, 3, 4, 4, 4, 3, 43, 9, 5, 12, 23, 5, 14, 11, 20,
	12, 6, 2, 14, 11, 8, 2, 4, 4, 4, 3, 4, 4, 4, 3, 43,
	9, 5, 12, 23, 5, 14, 11, 20, 12, 6, 2, 14, 10, 8, 3, 4,
	5, 4, 1, 4, 5, 4, 3, 43, 9, 5, 12, 23, 5, 14, 11, 19,
	13, 6, 2, 14, 9, 9, 3, 4, 5, 4, 1, 4, 5, 4, 3, 43,
	9, 5, 12, 5, 13, 5, 5, 5, 20, 18, 14, 6, 2, 14, 8, 9,
	4, 4, 6, 7, 6, 4, 3, 43, 9, 5, 12, 5, 13, 5, 5, 5,
	20, 5, 4, 4, 19, 6, 2, 14, 7, 9, 5, 4, 6, 7, 6, 4,
	3, 43, 9, 5, 12, 5, 13, 5, 5, 5, 20, 5, 5, 4, 18, 6,
	6, 6, 9, 10, 6, 4, 7, 5, 7, 4, 3, 43, 9, 5, 12, 5,
	13, 5, 5, 5, 20, 5, 5, 4, 18, 6, 6, 6, 8, 10, 7, 4,
	7, 5, 7, 4, 4, 41, 10, 5, 12, 5, 13, 5, 5, 5, 20, 5,
	6, 4, 17, 6, 6, 6, 7, 10, 8, 4, 8, 3, 8, 4, 4, 41,
	10, 5, 12, 5, 13, 5, 5, 5, 20, 5, 7, 4, 16, 6, 6, 6,
	6, 10, 9, 4, 8, 3, 8, 4, 4, 41, 10, 5, 12, 5, 13, 5,
	5, 5, 20, 5, 7, 4, 16, 6, 17, 9, 11, 4, 9, 1, 9, 4,
	5, 39, 11, 5, 12, 5, 13, 5, 5, 5, 20, 5, 8, 4, 15, 6,
	16, 8, 13, 4, 9, 1, 9, 4, 5, 39, 11, 5, 12, 5, 13, 5,
	5, 5, 20, 5, 9, 4, 14, 6, 16, 7, 14, 4, 19, 4, 6, 37,
	12, 5, 12, 5, 13, 5, 5, 5, 20, 5, 9, 4, 14, 6, 15, 26,
	19, 4, 7, 35, 13, 5, 12, 5, 13, 5, 5, 5, 20, 5, 10, 4,
	13, 6, 15, 26, 19, 4, 7, 35, 13, 5, 12, 5, 13, 5, 5, 20,
	5, 5, 11, 4, 12, 6, 14, 27, 19, 4, 8, 33, 14, 5, 12, 5,
	13, 5, 5, 20, 5, 5, 11, 4, 12, 6, 14, 27, 19, 4, 9, 31,
	15, 5, 12, 5, 13, 5, 5, 20, 5, 5, 12, 4, 11, 6, 13, 28,
	19, 4, 10, 29, 16, 5, 12, 5, 13, 5, 5, 20, 5, 5, 13, 4,
	10, 6, 13, 24, 38, 27, 202, 23, 205, 21, 209, 15, 215, 9, 171,
};
const LogoMask logoMaskM12 = { 7, 11, 227, 43, runsM12, 783 };
static const uint16_t runsCBJJ[333] = {
	35, 1, 17, 1, 100, 2, 15, 2, 100, 3, 13, 3, 100, 4, 11, 3,
	101, 5, 4, 1, 4, 4, 48, 1, 44, 2, 6, 6, 2, 2, 2, 6,
	47, 2, 23, 36, 1, 2, 2, 58, 21, 99, 20, 99, 21, 98, 21, 98,
	22, 98, 18, 101, 21, 98, 22, 97, 23, 97, 22, 97, 23, 95, 24, 95,
	25, 93, 13, 11, 2, 82, 1, 10, 1, 4, 8, 95, 1, 17, 6, 94,
	26, 115, 4, 116, 3, 118, 2, 117, 2, 116, 4, 115, 4, 114, 6, 113,
	6, 112, 7, 112, 8, 110, 11, 106, 13, 106, 13, 106, 13, 91, 2, 13,
	20, 85, 34, 84, 34, 85, 34, 84, 34, 85, 34, 1, 1, 82, 37, 82,
	36, 82, 37, 82, 35, 85, 34, 86, 33, 86, 34, 84, 35, 86, 33, 87,
	32, 87, 33, 87, 32, 86, 33, 87, 33, 86, 34, 85, 35, 84, 35, 84,
	34, 85, 36, 83, 36, 83, 36, 83, 36, 84, 34, 85, 34, 85, 34, 85,
	34, 5, 1, 73, 1, 5, 36, 2, 3, 71, 3, 2, 43, 71, 48, 71,
	48, 71, 48, 71, 49, 69, 50, 70, 51, 67, 49, 71, 47, 74, 44, 75,
	38, 4, 2, 46, 1, 28, 2, 4, 32, 52, 1, 34, 32, 52, 1, 34,
	32, 52, 1, 34, 32, 52, 1, 29, 1, 5, 37, 46, 1, 28, 44, 1,
	1, 44, 1, 26, 1, 1, 50, 39, 2, 22, 63, 32, 2, 16, 69, 32,
	2, 16, 70, 31, 2, 15, 71, 28, 5, 15, 72, 30, 3, 13, 74, 29,
	2, 13, 76, 28, 2, 12, 88, 17, 2, 1, 99, 17, 1, 2, 99, 17,
	1, 2, 99, 2, 1, 14, 1, 2, 99, 2, 2, 13, 1, 2, 99, 2,
	2, 13, 1, 2, 103, 12, 108, 11, 108, 10, 110, 9, 110, 8, 112, 7,
	112, 6, 114, 5, 114, 4, 116, 3, 116, 2, 118, 1, 59,
};
const LogoMask logoMaskCBJJ = { 9, 16, 119, 114, runsCBJJ, 333 };
static const uint16_t patchAtSFA3P[13] = {
	14351, 14590, 14591, 14830, 15070, 15309, 15549, 15788, 16028, 16267, 16507, 16746, 17225,
};
static const uint32_t patchRgbSFA3P[13] = {
	0x000000, 0x000000, 0x000000, 0x000000, 0x000000, 0x000000, 0x000000, 0x000000,
	0x000000, 0x000000, 0x000000, 0x000000, 0x000000,
};
static const uint16_t runsSFA3P[201] = {
	120, 75, 132, 75, 132, 75, 12, 1, 119, 75, 12, 2, 118, 79, 8, 3,
	117, 79, 8, 4, 116, 79, 8, 5, 115, 79, 8, 6, 1, 192, 8, 199,
	8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199,
	8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199,
	8, 200, 7, 201, 6, 203, 4, 204, 3, 206, 1, 5222, 1, 207, 2, 206,
	2, 205, 4, 204, 4, 203, 6, 202, 6, 201, 8, 200, 8, 199, 10, 197,
	11, 196, 13, 195, 13, 194, 15, 192, 17, 191, 17, 190, 22, 185, 23, 185,
	23, 184, 24, 183, 105, 102, 105, 103, 104, 103, 104, 103, 104, 103, 104, 103,
	104, 103, 104, 103, 104, 103, 104, 103, 104, 103, 104, 102, 107, 100, 109, 98,
	111, 96, 113, 94, 115, 64, 1, 26, 118, 61, 2, 26, 120, 58, 3, 26,
	122, 55, 4, 25, 126, 51, 5, 25, 128, 48, 6, 24, 132, 43, 8, 23,
	136, 39, 9, 23, 138, 35, 10, 23, 142, 30, 12, 21, 149, 21, 16, 20,
	155, 12, 19, 20, 187, 18, 188, 17, 64,
};
const LogoMask logoMaskSFA3P = { 16, 8, 208, 106, runsSFA3P, 201, patchAtSFA3P, patchRgbSFA3P, 13 };
static const uint16_t patchAtSFA3J[13] = {
	14351, 14590, 14591, 14830, 15070, 15309, 15549, 15788, 16028, 16267, 16507, 16746, 17225,
};
static const uint32_t patchRgbSFA3J[13] = {
	0x000000, 0x000000, 0x000000, 0x000000, 0x000000, 0x000000, 0x000000, 0x000000,
	0x000000, 0x000000, 0x000000, 0x000000, 0x000000,
};
static const uint16_t runsSFA3J[201] = {
	120, 75, 132, 75, 132, 75, 12, 1, 119, 75, 12, 2, 118, 79, 8, 3,
	117, 79, 8, 4, 116, 79, 8, 5, 115, 79, 8, 6, 1, 192, 8, 199,
	8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199,
	8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199, 8, 199,
	8, 200, 7, 201, 6, 203, 4, 204, 3, 206, 1, 5222, 1, 207, 2, 206,
	2, 205, 4, 204, 4, 203, 6, 202, 6, 201, 8, 200, 8, 199, 10, 197,
	11, 196, 13, 195, 13, 194, 15, 192, 17, 191, 17, 190, 22, 185, 23, 185,
	23, 184, 24, 183, 105, 102, 105, 103, 104, 103, 104, 103, 104, 103, 104, 103,
	104, 103, 104, 103, 104, 103, 104, 103, 104, 103, 104, 102, 107, 100, 109, 98,
	111, 96, 113, 94, 115, 64, 1, 26, 118, 61, 2, 26, 120, 58, 3, 26,
	122, 55, 4, 25, 126, 51, 5, 25, 128, 48, 6, 24, 132, 43, 8, 23,
	136, 39, 9, 23, 138, 35, 10, 23, 142, 30, 12, 21, 149, 21, 16, 20,
	155, 12, 19, 20, 187, 18, 188, 17, 64,
};
const LogoMask logoMaskSFA3J = { 16, 8, 208, 106, runsSFA3J, 201, patchAtSFA3J, patchRgbSFA3J, 13 };
/* ---- profiles.c 実装部 ---- */

#ifndef GBADS_ARMGBA
#include <mgba/core/core.h>
#endif

#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <time.h>

/* The hidden copy's scratch states (0.8 MiB each on armGBA) are made at its first capture, mid-game, and given back with the game
 * (profile_live_end): kept, one sits above the heap's peak and holds malloc's break there for the rest of the run. */
enum { SCRATCH_COMPOSE = 0, SCRATCH_COMPOSE2, SCRATCH_DBZ, SCRATCH_DBZ2, SCRATCH_TO, SCRATCH_N };
static struct {
	uint8_t* p;
	size_t cap;
} scratch[SCRATCH_N];

static uint8_t* scratch_state(Emu* s, int slot) {
	size_t n = emu_state_size(s);
	if (n > scratch[slot].cap) {
		free(scratch[slot].p);
		scratch[slot].p = malloc(n);
		scratch[slot].cap = scratch[slot].p ? n : 0;
	}
	return scratch[slot].p;
}

/* Values below were found with tools/harness + tools/ramdiff.py against the
 * USA releases. Each profile describes how to bring up the in-game map and
 * how to tell, from memory and from the picture, that it is really showing. */
/* Metroid Fusion's SLEEP / STATUS plates cycle through four palettes
 * (green, teal, blue, bright blue): body, edge, lettering. */
#define PLATE_TEXT { 0x10FF84, 0x31FFAD, 0x52FFD6, 0x7BFFFF, 0x10B55A, 0x18B594, 0x29ADCE, 0x39A5FF }
#define PLATE_FROM { 0x086B31, 0x106B73, 0x1863BD, 0x2963FF, 0x10B55A, 0x18B594, 0x29ADCE, 0x39A5FF, \
                     0x10FF84, 0x31FFAD, 0x52FFD6, 0x7BFFFF, 0x21214A }
#define PLATE_TO   { 0xADC6BD, 0xADC6BD, 0xADC6BD, 0xADC6BD, 0xC6DED6, 0xC6DED6, 0xC6DED6, 0xC6DED6, \
                     0xDEF7EF, 0xDEF7EF, 0xDEF7EF, 0xDEF7EF, 0x5A5A5A }

#define COUNT(a) (sizeof(a) / sizeof(*(a)))

/* The composers' large pictures (issue #140): blocks of the heap, made (zeroed) the first time
 * they're wanted and given back when the game ends (profiles_shutdown), not fixed statics. As
 * statics they were 23 MiB of every program, which the 3DS's installed app couldn't spare;
 * only one game's are ever in use. BIG(type, name, count) in a function: `name`, a type* to
 * count of them, NULL with no memory for it (the composer then fails as it would on any
 * other trouble); BIG2(type, name, n, count): n rows of count; BIG_FILE / BIG_FILE2 at file
 * scope: nameGet() gives it. What a picture holds is kept, as a static's was, until the game
 * ends; the caches saying what that is are reset by composers_forget as each game starts. */
static void* big_get(void** slot, size_t size);
#define BIG(type, name, count) \
	static type* name##Big; \
	type* const name = big_get((void**) &name##Big, sizeof(type) * (size_t) (count))
#define BIG2(type, name, n, count) \
	static type (*name##Big)[count]; \
	type (*const name)[count] = big_get((void**) &name##Big, sizeof(type) * (size_t) (n) * (size_t) (count))
#define BIG_FILE(type, name, count) \
	static type* name##Big; \
	static type* name##Get(void) { return big_get((void**) &name##Big, sizeof(type) * (size_t) (count)); }
#define BIG_FILE2(type, name, n, count) \
	static type (*name##Big)[count]; \
	static type (*name##Get(void))[count] { return big_get((void**) &name##Big, sizeof(type) * (size_t) (n) * (size_t) (count)); }
/* a GBA picture's bytes, where one of these is copied whole (sizeof gives a pointer's) */
#define PICTURE_BYTES (GBA_W * GBA_H * sizeof(uint32_t))
static void** bigSlots[128];
static int bigN;
static size_t bigBytes;
static pthread_mutex_t bigLock = PTHREAD_MUTEX_INITIALIZER;
static void* big_get(void** slot, size_t size) {
	void* p = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
	if (p) return p;
	pthread_mutex_lock(&bigLock);
	if (!(p = *slot) && bigN < (int) COUNT(bigSlots) && (p = calloc(1, size))) {
		bigSlots[bigN++] = slot, bigBytes += size;
		__atomic_store_n(slot, p, __ATOMIC_RELEASE);
	}
	pthread_mutex_unlock(&bigLock);
	if (!p) fprintf(stderr, "profiles: no memory for a picture of %u KiB (%u KiB of them in use)\n", (unsigned) (size >> 10), (unsigned) (bigBytes >> 10));
	return p;
}
/* every one given back: the game is over and its workers stopped (profiles_shutdown) */
static void big_free_all(void) {
	pthread_mutex_lock(&bigLock);
	for (int i = 0; i < bigN; ++i) free(*bigSlots[i]), __atomic_store_n(bigSlots[i], NULL, __ATOMIC_RELEASE);
	bigN = 0, bigBytes = 0;
	pthread_mutex_unlock(&bigLock);
}
/* a release's own logo steps in place of its base's (a variant's patch: regions, below) */
#define SET_LOGO_STEPS(p, steps) do { \
		_Static_assert(sizeof(steps) <= sizeof((p)->logo.steps), "too many logo steps"); \
		memset((p)->logo.steps, 0, sizeof((p)->logo.steps)); \
		memcpy((p)->logo.steps, steps, sizeof(steps)); \
	} while (0)

/* ---------------------------------------------------------- Advance Wars
 *
 * Advance Wars and Advance Wars 2. The second screen, after Advance Wars:
 * Dual Strike's: the unit under the cursor's intel (R, with its text box)
 * when there's a unit there, yours or the enemy's (or the one being moved),
 * or else the Battle Intel (or when R shows nothing: fog). Each is opened
 * on the shadow core from the live state: B (backs out of a move or an
 * action menu), then R, or SELECT > Intel > Status. On the enemy's turn
 * neither opens and the last picture stays. Nothing leaves the game
 * screen. (Until v1.3.2's later test builds the minimap was below them,
 * and the CO plate and the terrain and unit info moved there with a HUD
 * split: see git history.) (USA addresses; Advance Wars 2's in AwRegion.) */
#define AW_ARMY 0x030035E8   /* the army whose turn it is, 1-4; 0 off the battle map */
#define AW_CURSOR 0x030033F0 /* map cursor x, y (stays on a unit while it moves) */
#define AW_UNITS 0x02019F34  /* + 0x300 * (army - 1) + 12 * id (1-64): type, -, x, y, ... */
#define AW_MENU_ROW 0x03000E50 /* the SELECT menu's and its submenus' cursor */
#define AW_MINIMAP_OPEN 0x03000E2E /* counts 0-12 as the START minimap opens */
/* Advance Wars 2 (USA; Europe the same): found by matching the code that
 * reads Advance Wars' (the army) and by watching them change */
#define AW2_ARMY 0x030005D0
#define AW2_CURSOR 0x03003140
#define AW2_UNITS 0x02022684
#define AW2_MENU_ROW 0x030014B2
#define AW2_MINIMAP_OPEN 0x0300148E
/* Game Boy Wars Advance 1+2 (Japan): game 1 (Advance Wars) and game 2
 * (Advance Wars 2) */
#define GBW1_ARMY 0x030033A8
#define GBW1_CURSOR 0x030031B0
#define GBW1_UNITS 0x0201A138
#define GBW2_ARMY 0x030005D8
#define GBW2_CURSOR 0x03003250
#define GBW2_UNITS 0x02022574
/* the weather's sprites: rain (tiles 169, 171), in OBJ palette 2 */
#define AW_WEATHER { -512, -256, 511, 255, 160, 191, 0, 1u << 2, 0 }
#define MAP_BG_NAVY 0xFF382418 /* behind the panels: dark navy (bytes R, G, B) */
#define AW_BG MAP_BG_NAVY

/* The computer's turn (AW-4, AW2-4): an army after the first. The
 * player's is the first in the campaigns (and in Versus from the first
 * slot); nothing found says which armies a person plays (each army's
 * settings, 0x3C / 0x68 bytes from 0x02023284 + 0x3C / 0x0201AB9C, hold
 * 1, 2... at +0x1B whoever plays them; a two-player Versus state
 * (us-co-screen) and two against the computer read alike), so a later
 * army played by a person shows the logo too (a known limitation). */
#define AW_V_CPU 0xF0000050 /* 1 on the computer's turn */
#define AW_TASK 0x03000000 /* the game's first task: its routine (AwRegion.mapTask) */
#define AW_V_OFFMAP 0xF0000051 /* 1 off the battle map: the title, menus, a battle's results */
typedef struct {
	uint32_t army, cursor, units, menuRow, minimapOpen; /* (minimapOpen: counts to 12 as START's minimap opens) */
	int intelItem; /* Intel's row in the SELECT menu */
	uint32_t intelPx[2][3]; /* the Battle Intel is up: x, y, colour (0xRRGGBB) */
	int intelRows;          /* the Battle Intel's panel: the rows above the map */
	uint32_t unitOpen[2];   /* this word holds this value (the screen's routine) while the unit intel (R) is up */
	uint32_t nextArmy; /* the army whose turn is starting: set as soon as End is chosen,
	                    * while the army byte keeps the last one's through the day
	                    * banner (Advance Wars' engine; 0: none, Advance Wars 2's army
	                    * byte changes at once) */
	int cornerTile; /* the yellow corners blinking round the unit intel's picture (AW-1,
	                 * AW2-1): four 8x8 sprites of this tile (flipped), palette 1, left out */
	uint32_t mapTask; /* 0x03000000 holds this (a routine) on the battle map, 0 at moments
	                   * (the computer's turn, fights), anything else elsewhere (a battle's
	                   * results, the title, the mode menu: the army byte keeps the last
	                   * battle's there). Found in Field Training's results (AW1), the mode
	                   * menu and a Versus battle (AW2). */
	int statusItem;   /* Status's row in the Intel menu tried first (the campaign's: Terms,
	                   * Status, CO; other modes: Status, CO, Rules; aw_panel tries the others) */
	int labelTile;    /* the unit intel's label over its panel (INTEL, SPEC): a 32x8 sprite of
	                   * this tile in palette 6, left out of AW-1's frame (0: none) */
} AwRegion;

static const AwRegion awRegions[] = {
	{ AW_ARMY, AW_CURSOR, AW_UNITS, AW_MENU_ROW, AW_MINIMAP_OPEN, 1, { { 4, 4, 0xFFE7C6 }, { 200, 100, 0xFFE7C6 } }, 124, { 0x03000ED0, 0x082E3FD4 }, 0x030036AC, 876, 0x0801FA69, 0, 537 },
	/* (its SELECT menu has no Unit item: CO, Intel, Options, Save, End) */
	{ AW2_ARMY, AW2_CURSOR, AW2_UNITS, AW2_MENU_ROW, AW2_MINIMAP_OPEN, 1, { { 200, 100, 0xFFEFEF }, { 120, 140, 0xFFEFEF } }, 152, { 0x03001530, 0x0849E2C0 }, 0, 873, 0x08022049 },
	/* Game Boy Wars Advance 1+2 (Japan): each game at its own addresses
	 * (game 1's found by the literal pools around its code: 0x240 lower
	 * than Advance Wars' above 0x03003000, 0x10 lower around 0x03000E00;
	 * the unit intel's routine by its shape; game 2's by watching them) */
	{ GBW1_ARMY, GBW1_CURSOR, GBW1_UNITS, 0x03000E40, 0x03000E1E, 1, { { 4, 4, 0xFFE7C6 }, { 200, 100, 0xFFE7C6 } }, 124, { 0x03000EC0, 0x08DEC9D8 }, 0x0300346C, 876, 0x08B1FFA1, 0, 537 },
	{ GBW2_ARMY, GBW2_CURSOR, GBW2_UNITS, AW2_MENU_ROW, AW2_MINIMAP_OPEN, 1, { { 200, 100, 0xFFEFEF }, { 120, 140, 0xFFEFEF } }, 152, { 0x03001530, 0x0881A0A4 }, 0, 873, 0x08322509 },
	/* Advance Wars 1 and 2 in Europe (AWRP, AW2P): the USA's RAM, their
	 * routines elsewhere in the ROM (the map's and the unit intel's,
	 * read from the owner's campaign states) */
	{ AW_ARMY, AW_CURSOR, AW_UNITS, AW_MENU_ROW, AW_MINIMAP_OPEN, 1, { { 4, 4, 0xFFE7C6 }, { 200, 100, 0xFFE7C6 } }, 124, { 0x03000ED0, 0x083C356C }, 0x030036AC, 876, 0x0801FDD1, 1, 537 },
	{ AW2_ARMY, AW2_CURSOR, AW2_UNITS, AW2_MENU_ROW, AW2_MINIMAP_OPEN, 1, { { 200, 100, 0xFFEFEF }, { 120, 140, 0xFFEFEF } }, 152, { 0x03001530, 0x08521548 }, 0, 873, 0x080221B5 },
};

/* Game Boy Wars Advance 1+2: which game is running, by where the
 * interrupt handler is (game 1 runs it from IWRAM, game 2 from the
 * ROM; the compilation's own menus elsewhere): 1, 2, or 0 */
#define GBW_IRQ1 0x03000708
#define GBW_IRQ2 0x083000FC
static int gbw_game(Emu* s) {
	uint32_t v = emu_read32(s, 0x03007FFC);
	return v == GBW_IRQ1 ? 1 : v == GBW_IRQ2 ? 2 : 0;
}

/* Advance Wars (USA) Rev 1 (26fd0fc9): the same RAM, its code and data moved (the battle map's routine, the unit intel's) */
static const AwRegion awRev1 = { AW_ARMY, AW_CURSOR, AW_UNITS, AW_MENU_ROW, AW_MINIMAP_OPEN, 1, { { 4, 4, 0xFFE7C6 }, { 200, 100, 0xFFE7C6 } }, 124, { 0x03000ED0, 0x082E4148 }, 0x030036AC, 876, 0x0801FA95, 0, 537 };

static const AwRegion* aw_r(Emu* s) {
	if (!strncmp(s->gameCode, "BGWJ", 4)) return &awRegions[gbw_game(s) == 1 ? 2 : 3];
	if (!strncmp(s->gameCode, "AWRE", 4) && emu_read8(s, 0x080000BC) == 1) return &awRev1; /* (the header's version byte) */
	return &awRegions[(s->gameCode[2] == '2' ? 1 : 0) + (s->gameCode[3] == 'P' ? 4 : 0)];
}

static uint32_t aw_virt(Emu* e, uint32_t addr) {
	if (!strncmp(e->gameCode, "BGWJ", 4) && !gbw_game(e)) return 0; /* (the compilation's own menus) */
	const AwRegion* r = aw_r(e);
	uint8_t army = emu_read8(e, r->army);
	uint32_t task = emu_read32(e, AW_TASK);
	/* (0 counts as off too: the pictures go and come back once a capture's
	 * possible again, the computer's turn and fights showing the logo anyway) */
	if (addr == AW_V_OFFMAP) return !army || task != r->mapTask;
	if (addr != AW_V_CPU) return 0;
	uint8_t next = r->nextArmy ? emu_read8(e, r->nextArmy) : 0;
	return ((army >= 2 && army <= 4) || (next >= 2 && next <= 4)) && (task == r->mapTask || !task);
}

/* n frames with these buttons held; only the last two drawn (what's
 * looked at next: the second-to-last too, so anything that keeps state
 * from one drawn frame to the next has it) */
static void aw_run(Emu* s, uint32_t keys, int n) {
	for (int i = 0; i < n; ++i) {
		if (i < n - 2) emu_frame_blind(s, keys);
		else emu_frame(s, keys);
	}
}

/* ... none drawn: for frames whose picture nobody looks at before the state is loaded again */
static void aw_run_blind(Emu* s, uint32_t keys, int n) {
	for (int i = 0; i < n; ++i) emu_frame_blind(s, keys);
}

static void aw_tap(Emu* s, uint32_t keys, int n) {
	/* the quickest the game takes presses reliably */
	for (int i = 0; i < n; ++i) {
		aw_run(s, keys, 2);
		aw_run(s, 0, 4);
	}
}

/* The map with the cursor free (the CO plate and terrain info up: window 0
 * alone, as the map has it), where SELECT and START work. */
static bool aw_idle(Emu* s) {
	if ((emu_read16(s, 0x04000000) & 0x6000) != 0x2000 || emu_read16(s, 0x04000048) != 0x003F) return false;
	/* and the CO plate up (picking a target has the info, not the plate):
	 * its first sprite, tile 0 in palette 7 */
	for (uint32_t a = 0x07000000; a < 0x07000400; a += 8) {
		uint16_t a0 = emu_read16(s, a), a2 = emu_read16(s, a + 4);
		if ((a0 & 0x0300) != 0x0200 && (a0 & 0xFF) < 160 && (a2 & 0xF3FF) == 0x7000) return true;
	}
	return false;
}

/* Backs out of whatever is going on (a move, an action menu, a menu)
 * with B until the cursor is free; false if it never is (the enemy's
 * turn, a fight). */
static bool aw_back(Emu* s) {
	for (int i = 0; i < 16; ++i) {
		for (int f = 0; f < 8; ++f) {
			emu_frame(s, 0);
			if (aw_idle(s)) return true;
		}
		aw_tap(s, K_B, 1);
	}
	return false;
}

/* pixel (x, y) of the screen is about this colour (0xRRGGBB) */
static bool aw_px(Emu* s, int x, int y, uint32_t rgb) {
	uint32_t c = emu_pixel(s, x, y);
	int d[3] = { (int) (c & 0xFF) - (int) (rgb >> 16), (int) ((c >> 8) & 0xFF) - (int) ((rgb >> 8) & 0xFF),
	             (int) ((c >> 16) & 0xFF) - (int) (rgb & 0xFF) };
	for (int i = 0; i < 3; ++i) {
		if (d[i] < -16 || d[i] > 16) return false;
	}
	return true;
}

/* the unit intel (R) is up: the CO plate's gone (what's up is checked
 * afterwards: aw_unit_cols) */
static bool aw_unit_up(Emu* s) {
	return !aw_idle(s);
}

static bool aw_intel_up(Emu* s) {
	const AwRegion* r = aw_r(s);
	return aw_px(s, r->intelPx[0][0], r->intelPx[0][1], r->intelPx[0][2]) &&
	       aw_px(s, r->intelPx[1][0], r->intelPx[1][1], r->intelPx[1][2]);
}

/* Runs until `up` holds and the picture stops changing (a few blinking
 * pixels allowed); false if it never does. */
static bool aw_settle(Emu* s, bool (*up)(Emu*), int limit) {
	BIG(uint32_t, prev, GBA_W * GBA_H);
	if (!prev) return false; /* (no memory for it: issue #140) */
	int stable = 0;
	bool have = false;
	for (int f = 0; f < limit; ++f) {
		emu_frame(s, 0);
		if (!up(s)) {
			have = false;
			stable = 0;
			continue;
		}
		if (have) {
			int d = 0;
			for (int i = 0; i < GBA_W * GBA_H && d <= 64; ++i) d += prev[i] != emu_fb(s)[i];
			stable = d <= 64 ? stable + 1 : 0;
			if (stable >= 3) return true;
		}
		memcpy(prev, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
		have = true;
	}
	return false;
}

/* The minimap (START), alone: rendered with only BG0, where the game draws
 * it, and cut out by comparing with a render of no layers at all. */
static bool aw_minimap(Emu* s, const void* state, void* tmp, uint32_t* mm, int* mw, int* mh) {
	const AwRegion* r = aw_r(s);
	if (!emu_state_load(s, state)) return false;
	if (!aw_back(s)) return false;
	/* START (again if a cancelled move was still going back and took no
	 * presses), until the minimap's opening count reaches its end */
	bool open = false;
	for (int tries = 0; tries < 3 && !open; ++tries) {
		aw_run(s, K_START, 2);
		for (int f = 0; f < 30 && !open; ++f) {
			emu_frame(s, 0);
			open = emu_read8(s, r->minimapOpen) == 12;
		}
	}
	if (!open) return false;
	aw_run(s, 0, 2);
	if (!emu_state_save(s, tmp)) return false;
	BIG(uint32_t, none, GBA_W * GBA_H);
	if (!none) return false; /* (no memory for it: issue #140) */
	emu_mark_backdrop(s, true); /* (a pixel the backdrop's colour is still the box's) */
	emu_layers(s, 0);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	memcpy(none, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	emu_layers(s, 0x01);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	int x0 = GBA_W, y0 = GBA_H, x1 = -1, y1 = -1;
	for (int y = 0; y < GBA_H; ++y) {
		for (int x = 0; x < GBA_W; ++x) {
			if (emu_fb(s)[y * GBA_W + x] == none[y * GBA_W + x]) continue;
			if (x < x0) x0 = x;
			if (x > x1) x1 = x;
			if (y < y0) y0 = y;
			if (y > y1) y1 = y;
		}
	}
	/* the minimap is an opaque box in the middle of the screen; anything
	 * else on BG0 (START did nothing: an action menu, a move range) isn't */
	bool ok = x1 - x0 >= 15 && y1 - y0 >= 15 && abs(x0 + x1 - (GBA_W - 1)) <= 4 && abs(y0 + y1 - (GBA_H - 1)) <= 4;
	if (ok) {
		int filled = 0;
		for (int y = y0; y <= y1; ++y) {
			for (int x = x0; x <= x1; ++x) filled += emu_fb(s)[y * GBA_W + x] != none[y * GBA_W + x];
		}
		ok = filled * 100 >= (x1 - x0 + 1) * (y1 - y0 + 1) * 97;
	}
	if (ok) {
		*mw = x1 - x0 + 1;
		*mh = y1 - y0 + 1;
		for (int y = 0; y < *mh; ++y) memcpy(&mm[y * *mw], &emu_fb(s)[(y0 + y) * GBA_W + x0], *mw * sizeof(uint32_t));
	}
	emu_mark_backdrop(s, false);
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	return ok;
}

/* The unit under the map cursor, if it's one of the army whose turn it is:
 * its id (1-64), else 0. */
static int aw_cursor_unit(Emu* s, int army) {
	const AwRegion* r = aw_r(s);
	int cx = emu_read8(s, r->cursor), cy = emu_read8(s, r->cursor + 1);
	uint32_t base = r->units + 0x300 * (uint32_t) (army - 1);
	for (int id = 1; id <= 64; ++id) {
		uint32_t a = base + 12 * (uint32_t) id;
		if (emu_read8(s, a) && emu_read8(s, a + 2) == cx && emu_read8(s, a + 3) == cy) return id;
	}
	return 0;
}

/* Any army's unit under the cursor (R shows enemies' too); true if one is. */
static bool aw_cursor_any(Emu* s) {
	for (int army = 1; army <= 4; ++army) {
		if (aw_cursor_unit(s, army)) return true;
	}
	return false;
}

/* The panel now on screen without the battle map around it: rendered
 * again with BG0 and BG2 (menus and text) and the sprites, less the
 * priority-3 ones (the map's buildings); what that leaves empty is AW_BG.
 * bg2: BG2 alone too (the boxes), AW_BG where it has nothing. */
static void aw_clean(Emu* s, void* tmp, uint32_t* pan, uint32_t* bg2) {
	BIG(uint32_t, none, GBA_W * GBA_H);
	if (!none) return; /* (no memory for it: issue #140) */
	int ct = aw_r(s)->cornerTile;
	/* (palette 1 from the corners' tile on: the corners and the map's
	 * cursors, its targeting pointer too (Advance Wars: 876-928; Advance
	 * Wars 2: 873-906), which can reach into the text box's edge; the
	 * panel's own icons in palette 1 are 960 and up) */
	const SpriteRule rules[3] = { { -512, -256, 511, 255, 0, 1023, 3, 0, 0 }, AW_WEATHER, { -512, -256, 511, 255, ct, ct + 60, 0, 1u << 1, 0 } };
	if (!emu_state_save(s, tmp)) {
		memcpy(pan, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
		/* (and no boxes: not the last capture's, so no unit intel is found) */
		for (int i = 0; bg2 && i < GBA_W * GBA_H; ++i) bg2[i] = AW_BG;
		return;
	}
	emu_mark_backdrop(s, true); /* (the panel's text the backdrop's black is still the panel's) */
	emu_layers(s, 0);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	memcpy(none, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	if (bg2) {
		emu_layers(s, 0x04);
		emu_state_load(s, tmp);
		emu_frame(s, 0);
		for (int i = 0; i < GBA_W * GBA_H; ++i) bg2[i] = emu_fb(s)[i] == none[i] ? AW_BG : emu_fb(s)[i];
	}
	emu_layers(s, 0x15);
	/* (and the unit intel's label, INTEL / SPEC, over its panel: AW-1's
	 * frame has the panel without its edge) */
	int lt = aw_r(s)->labelTile;
	const SpriteRule hide[4] = { rules[0], rules[1], rules[2], { -512, -16, 511, 8, lt, lt, -1, 1u << 6, 0 } };
	emu_hide_sprites(s, hide, lt ? 4 : 3);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	for (int i = 0; i < GBA_W * GBA_H; ++i) pan[i] = emu_fb(s)[i] == none[i] ? AW_BG : emu_fb(s)[i];
	emu_mark_backdrop(s, false);
	emu_hide_sprites(s, &rules[1], 2);
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp);
}

/* The unit intel's panel: the columns where BG2 (the boxes) covers both
 * the top and the bottom of the screen (the text box beside it is only
 * at one or the other); the longest such run. False if there's none (the
 * unit intel isn't what opened). */
static bool aw_unit_cols(const uint32_t* bg2, int* x0, int* x1) {
	int best = 0, run = 0;
	for (int x = 0; x <= GBA_W; ++x) {
		bool tall = x < GBA_W && bg2[12 * GBA_W + x] != AW_BG && bg2[148 * GBA_W + x] != AW_BG;
		if (tall) {
			++run;
			continue;
		}
		if (run > best) best = run, *x0 = x - run, *x1 = x - 1;
		run = 0;
	}
	return best >= 64;
}

/* Moves the open menu's cursor to item i (the menus wrap round). */
static void aw_pick(Emu* s, int i) {
	const AwRegion* r = aw_r(s);
	for (int tries = 0; tries < 6 && emu_read8(s, r->menuRow) != i; ++tries) aw_tap(s, K_DOWN, 1);
}

/* Status's row in the Intel menu where it opened last (-1: not yet) */
static int awStatusRow = -1;

/* tryUnit: the unit intel (R) if the cursor's on a unit, yours or not
 * (*unitPanel says which opened); else the Battle Intel. */
static const char* aw_panel(Emu* s, const void* state, bool tryUnit, bool* unitPanel) {
	const AwRegion* r = aw_r(s);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int army = emu_read8(s, r->army);
	if (army < 1 || army > 4) return "not on the battle map";
	if (!aw_back(s)) return "the cursor isn't free";
	*unitPanel = tryUnit && aw_cursor_any(s);
	if (*unitPanel) {
		aw_tap(s, K_R, 1);
		if (!aw_settle(s, aw_unit_up, 90)) return "unit intel did not open";
	} else {
		/* Status: where it was last time, else the region's guess, else
		 * the other rows (the campaign's menu has Terms first; the menu
		 * keeps its last choice, so each try picks its row) */
		int rows[4] = { awStatusRow, r->statusItem, 0, 1 }, tried = 0;
		bool up = false;
		for (int k = 0; k < 4 && !up; ++k) {
			if (rows[k] < 0 || (tried >> rows[k] & 1)) continue;
			tried |= 1 << rows[k];
			if (k && !emu_state_load(s, state)) return "state load failed";
			if (k) {
				emu_frame(s, 0);
				if (!aw_back(s)) return "the cursor isn't free";
			}
			aw_tap(s, K_SELECT, 1);
			aw_run(s, 0, 8);
			aw_pick(s, r->intelItem); /* Intel */
			aw_tap(s, K_A, 1);
			aw_run(s, 0, 8);
			aw_pick(s, rows[k]);
			aw_tap(s, K_A, 1);
			up = aw_settle(s, aw_intel_up, 90);
			if (up) awStatusRow = rows[k];
		}
		if (!up) return "battle intel did not open";
	}
	return NULL;
}

/* The game's window background (AW-1's frame): in BG2 alone, the 8x8
 * tile repeated most inside the box at x0-x1, y0-y1, among those dithered
 * in exactly two colours (not the plain lines behind the text), at
 * whichever of the 64 alignments repeats it most (the game's tile grid).
 * False if none repeats. *ax, *ay: where a copy of it starts, mod 8;
 * in[2]: its colours. */
static bool aw_window_tile(const uint32_t* bg2, int x0, int y0, int x1, int y1, uint32_t tile[64], int* ax, int* ay, uint32_t in[2]) {
	int best = 0;
	for (int fy = 0; fy < 8; ++fy) {
		for (int fx = 0; fx < 8; ++fx) {
			int sx = x0 + ((fx - x0) % 8 + 8) % 8, sy = y0 + ((fy - y0) % 8 + 8) % 8;
			for (int ty = sy; ty + 7 <= y1; ty += 8) {
				for (int tx = sx; tx + 7 <= x1; tx += 8) {
					uint32_t c0 = bg2[ty * GBA_W + tx], c1 = c0;
					bool two = true;
					for (int i = 0; i < 64 && two; ++i) {
						uint32_t c = bg2[(ty + i / 8) * GBA_W + tx + i % 8];
						if (c == c0 || c == c1) continue;
						if (c1 == c0) c1 = c;
						else two = false;
					}
					if (!two || c1 == c0 || c0 == AW_BG || c1 == AW_BG) continue;
					int same = 0;
					for (int uy = sy; uy + 7 <= y1; uy += 8) {
						for (int ux = sx; ux + 7 <= x1; ux += 8) {
							bool eq = true;
							for (int i = 0; i < 64 && eq; ++i) eq = bg2[(uy + i / 8) * GBA_W + ux + i % 8] == bg2[(ty + i / 8) * GBA_W + tx + i % 8];
							same += eq;
						}
					}
					if (same > best) {
						best = same, *ax = fx, *ay = fy, in[0] = c0, in[1] = c1;
						for (int i = 0; i < 64; ++i) tile[i] = bg2[(ty + i / 8) * GBA_W + tx + i % 8];
					}
				}
			}
		}
	}
	return best >= 2;
}

/* How deep a window's edge is, from (x, y) inward by (dx, dy) in BG2 alone:
 * up to the first of three pixels running as its background's tile has
 * them there (tile, aligned at ax, ay); -1 if there's no such run within
 * 16 (a line behind the text). */
static int aw_edge_depth(const uint32_t* bg2, int x, int y, int dx, int dy, const uint32_t tile[64], int ax, int ay) {
	for (int k = 0; k < 16; ++k) {
		bool run = true;
		for (int j = 0; j < 3 && run; ++j) {
			int xx = x + (k + j) * dx, yy = y + (k + j) * dy;
			uint32_t c = xx >= 0 && yy >= 0 && xx < GBA_W && yy < GBA_H ? bg2[yy * GBA_W + xx] : 0;
			run = c == tile[((yy - ay) & 7) * 8 + ((xx - ax) & 7)];
		}
		if (run) return k;
	}
	return -1;
}

/* the minimap as last taken (AW-1): w x h (0: none), the units' and
 * army's hash it was taken with, and how many pictures it's been kept for */
BIG_FILE(uint32_t, awMini, GBA_W * GBA_H)
static uint32_t awMiniKey;
static int awMiniW, awMiniH, awMiniAge;

/* The second screen (AW-1): the unit intel of the unit under the cursor
 * (R), its panel at the right and its text box at the top left, or else
 * the Battle Intel's panel, centred; on AW_BG. */
static const char* aw_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	const AwRegion* r = aw_r(s);
	BIG(uint32_t, pan, GBA_W * GBA_H);
	BIG(uint32_t, bg2, GBA_W * GBA_H);
	uint32_t* const awMini = awMiniGet();
	if (!pan || !bg2 || !awMini) return "out of memory"; /* (no memory for it: issue #140) */
	bool unitPanel = false;
	/* weather (rain falling over the menus) out of every picture: the
	 * menus settle, and it isn't kept in them */
	int ct = r->cornerTile;
	const SpriteRule weather[2] = { AW_WEATHER, { -512, -256, 511, 255, ct, ct, 0, 1u << 1, 0 } };
	emu_hide_sprites(s, weather, 2);
	if (!emu_state_load(s, state)) return "state load failed";
	void* tmp = malloc(emu_state_size(s));
	if (!tmp) return "out of memory";
	const char* err = aw_panel(s, state, true, &unitPanel);
	if (!err) aw_clean(s, tmp, pan, unitPanel ? bg2 : NULL);
	int c0, c1;
	if (!err && unitPanel && !aw_unit_cols(bg2, &c0, &c1)) {
		/* R showed nothing (a unit hidden in the fog of war): the Battle Intel */
		err = aw_panel(s, state, false, &unitPanel);
		if (!err) aw_clean(s, tmp, pan, NULL);
	}
	/* with the unit intel, the minimap (AW-1): taken again only when a
	 * unit or the army whose turn it is changes (a move, a build, a unit
	 * lost), and every 8th time (a property captured, the fog); a cursor
	 * moving over the map doesn't change it. If START won't open it,
	 * the intel goes without. */
	uint32_t* mm = awMini;
	int mw = awMiniW, mh = awMiniH;
	if (!err && unitPanel) {
		emu_state_load(s, state);
		uint32_t key = 2166136261u;
		for (uint32_t a = r->units; a < r->units + 4 * 0x300; a += 4) key = (key ^ emu_read32(s, a)) * 16777619u;
		key = (key ^ emu_read8(s, r->army)) * 16777619u;
		if (!mw || key != awMiniKey || ++awMiniAge >= 8) {
			mw = mh = 0;
			if (aw_minimap(s, state, tmp, mm, &mw, &mh)) awMiniKey = key, awMiniAge = 0;
			else mw = mh = 0;
			awMiniW = mw, awMiniH = mh;
		}
	}
	free(tmp);
	if (err) return err;
	for (int i = 0; i < w * h; ++i) out[i] = AW_BG;
	/* what goes: the unit intel (its panel and the text box beside it,
	 * as the game has them: what's inside BG2's boxes, not the cursor or
	 * units around them) where it is; or the Battle Intel's panel (the
	 * rows above the map), centred on what it draws */
	int rows = unitPanel ? GBA_H : r->intelRows;
	int x0 = GBA_W, x1 = -1, y0 = rows, y1 = -1;
	for (int y = 0; y < rows; ++y) {
		for (int x = 0; x < GBA_W; ++x) {
			if (pan[y * GBA_W + x] == AW_BG || (unitPanel && bg2[y * GBA_W + x] == AW_BG)) continue;
			x0 = x < x0 ? x : x0, x1 = x > x1 ? x : x1, y0 = y < y0 ? y : y0, y1 = y > y1 ? y : y1;
		}
	}
	if (x1 < 0) return "nothing on the panel";
	if (unitPanel) {
		/* AW-1: the panel at the right and the text box at the top left,
		 * wherever the game put them (it moves both away from the cursor),
		 * each at the game's own distance from the screen's edges */
		int px0 = GBA_W, px1 = -1, py0 = GBA_H, py1 = -1, tx0 = GBA_W, tx1 = -1, ty0 = GBA_H, ty1 = -1;
		for (int y = 0; y < GBA_H; ++y) {
			for (int x = 0; x < GBA_W; ++x) {
				if (pan[y * GBA_W + x] == AW_BG || bg2[y * GBA_W + x] == AW_BG) continue;
				if (x >= c0 && x <= c1) {
					px0 = x < px0 ? x : px0, px1 = x > px1 ? x : px1, py0 = y < py0 ? y : py0, py1 = y > py1 ? y : py1;
				} else {
					tx0 = x < tx0 ? x : tx0, tx1 = x > tx1 ? x : tx1, ty0 = y < ty0 ? y : ty0, ty1 = y > ty1 ? y : ty1;
				}
			}
		}
		int edge = px0 < GBA_W - 1 - px1 ? px0 : GBA_W - 1 - px1;
		int pdx = (GBA_W - 1 - edge) - px1;                                  /* the panel's move */
		int tdx = tx1 < 0 ? 0 : (tx0 < c0 ? tx0 : GBA_W - 1 - tx1) - tx0;    /* the text box's */
		int tdy = tx1 < 0 ? 0 : py0 - ty0;
		int ox = (w - GBA_W) / 2, oy = (h - GBA_H) / 2;
		/* one frame across the screen (AW-1): the game's window background
		 * (its tile, in line with the text box's), a 1-pixel edge in the
		 * colour of the panel's outline; on it the text box's inside (its
		 * text and lines, not its edge) and the panel as the game draws it */
		uint32_t tile[64], in[2] = { 0, 0 };
		int ax = 0, ay = 0, tin[4] = { 0, 0, 0, 0 }; /* the text box's edge: left, top, right, bottom */
		int pin[4] = { 0, 0, 0, 0 };                 /* the panel's */
		bool framed = tx1 >= 0 && aw_window_tile(bg2, tx0, ty0, tx1, ty1, tile, &ax, &ay, in);
		if (framed) {
			/* (each side's edge: the shallowest along all of it but its
			 * corners, as the lines behind the text run into most) */
			for (int k = 0; k < 4; ++k) tin[k] = 16;
			for (int y = ty0 + 3; y <= ty1 - 3; ++y) {
				int l = aw_edge_depth(bg2, tx0, y, 1, 0, tile, ax, ay), r = aw_edge_depth(bg2, tx1, y, -1, 0, tile, ax, ay);
				tin[0] = l >= 0 && l < tin[0] ? l : tin[0], tin[2] = r >= 0 && r < tin[2] ? r : tin[2];
			}
			for (int x = tx0 + 3; x <= tx1 - 3; ++x) {
				int t = aw_edge_depth(bg2, x, ty0, 0, 1, tile, ax, ay), b = aw_edge_depth(bg2, x, ty1, 0, -1, tile, ax, ay);
				tin[1] = t >= 0 && t < tin[1] ? t : tin[1], tin[3] = b >= 0 && b < tin[3] ? b : tin[3];
			}
			/* the panel's edge the same way: its inside goes in the frame
			 * too (one window across the screen) */
			for (int k = 0; k < 4; ++k) pin[k] = 16;
			for (int y = py0 + 3; y <= py1 - 3; ++y) {
				int l = aw_edge_depth(bg2, px0, y, 1, 0, tile, ax, ay), r = aw_edge_depth(bg2, px1, y, -1, 0, tile, ax, ay);
				pin[0] = l >= 0 && l < pin[0] ? l : pin[0], pin[2] = r >= 0 && r < pin[2] ? r : pin[2];
			}
			for (int x = px0 + 3; x <= px1 - 3; ++x) {
				int t = aw_edge_depth(bg2, x, py0, 0, 1, tile, ax, ay), b = aw_edge_depth(bg2, x, py1, 0, -1, tile, ax, ay);
				pin[1] = t >= 0 && t < pin[1] ? t : pin[1], pin[3] = b >= 0 && b < pin[3] ? b : pin[3];
			}
			for (int k = 0; k < 4; ++k) pin[k] = pin[k] == 16 ? 0 : pin[k];
			/* the edge's colour: the panel's outline, outside in, the first
			 * colour that's neither its background's nor near black (Advance
			 * Wars 2's red or blue); else its outermost (Advance Wars' dark edge) */
			/* (the commonest such colour down the panel's left edge, its
			 * depth measured above) */
			uint32_t line = pan[((py0 + py1) / 2) * GBA_W + px0], seen[8];
			int counts[8], ns = 0, bestN = 0;
			for (int y = py0 + 8; y <= py1 - 8; ++y) {
				for (int x = px0; x < px0 + pin[0] && x <= px1; ++x) {
					uint32_t c = pan[y * GBA_W + x]; /* (Advance Wars' dark edge isn't BG2's) */
					if (c == in[0] || c == in[1] || (c & 0xFF) + ((c >> 8) & 0xFF) + ((c >> 16) & 0xFF) < 120) continue;
					int k = 0;
					while (k < ns && seen[k] != c) ++k;
					if (k == ns) {
						if (ns == 8) continue;
						seen[ns] = c, counts[ns++] = 0;
					}
					if (++counts[k] > bestN) bestN = counts[k], line = c;
				}
			}
			int fx = ((ax + tdx) % 8 + 8) % 8, fy = ((ay + tdy) % 8 + 8) % 8;
			for (int y = 0; y < GBA_H; ++y) {
				for (int x = 0; x < GBA_W; ++x) {
					bool rim = x == 0 || y == 0 || x == GBA_W - 1 || y == GBA_H - 1;
					uint32_t c = rim ? line : tile[((y - fy) % 8 + 8) % 8 * 8 + ((x - fx) % 8 + 8) % 8];
					int nx = x + ox, ny = y + oy;
					if (nx >= 0 && ny >= 0 && nx < w && ny < h) out[ny * w + nx] = c;
				}
			}
		}
		for (int y = 0; y < GBA_H; ++y) {
			for (int x = 0; x < GBA_W; ++x) {
				uint32_t c = pan[y * GBA_W + x];
				if (c == AW_BG || bg2[y * GBA_W + x] == AW_BG) continue;
				bool inPanel = x >= c0 && x <= c1;
				if (framed && !inPanel && (x < tx0 + tin[0] || x > tx1 - tin[2] || y < ty0 + tin[1] || y > ty1 - tin[3])) continue;
				if (framed && inPanel && (x < px0 + pin[0] || x > px1 - pin[2] || y < py0 + pin[1] || y > py1 - pin[3])) continue;
				int nx = x + (inPanel ? pdx : tdx) + ox, ny = y + (inPanel ? 0 : tdy) + oy;
				if (nx >= 0 && ny >= 0 && nx < w && ny < h) out[ny * w + nx] = c;
			}
		}
		/* the minimap at the bottom left: in line with the text box's left
		 * edge and the panel's bottom */
		int mx = (tx1 < 0 ? edge : tx0 + tdx) + ox, my = py1 - mh + 1 + oy;
		if (framed) mx = 2 + ox, my = GBA_H - 2 - mh + oy; /* (a pixel in from the frame's edge) */
		for (int y = 0; y < mh; ++y) {
			for (int x = 0; x < mw; ++x) {
				int nx = mx + x, ny = my + y;
				if (nx >= 0 && ny >= 0 && nx < w && ny < h) out[ny * w + nx] = mm[y * mw + x];
			}
		}
		return NULL;
	}
	int dx = unitPanel ? (w - GBA_W) / 2 : (w - (x1 - x0 + 1)) / 2 - x0;
	int dy = unitPanel ? (h - GBA_H) / 2 : (h - (y1 - y0 + 1)) / 2 - y0;
	for (int y = y0; y <= y1; ++y) {
		for (int x = x0; x <= x1; ++x) {
			uint32_t c = pan[y * GBA_W + x];
			int nx = x + dx, ny = y + dy;
			if (c == AW_BG || (unitPanel && bg2[y * GBA_W + x] == AW_BG)) continue;
			if (nx >= 0 && ny >= 0 && nx < w && ny < h) out[ny * w + nx] = c;
		}
	}
	return NULL;
}

static const char* gbw_pick(Emu* e) {
	int g = gbw_game(e);
	return g == 1 ? "BGW1" : g == 2 ? "BGW2" : NULL;
}

/* Super Mario Advance 4 (USA): a revision after the first (the ROM
 * header's version byte) keeps its RAM as Europe and Japan do: AX4R */
static const char* sma4_pick(Emu* e) {
	return emu_read8(e, 0x080000BC) ? "AX4R" : NULL;
}

/* -------------------------------------------------- Summon Night: Swordcraft Story
 *
 * The second screen is the Status screen (START > Status), the whole
 * screen, with the menu's Place bar (where you are) over its bottom rows:
 * the box with the name across the whole width, its PLACE heading only as
 * far as the stats' lines start (clear of the item row under the stats).
 * Both are brought up on the shadow core: START (from walking about), DOWN
 * to Status, A; the Place bar is taken from the menu on the way. With
 * several characters (SN-5), R turns to each in turn: one page each, shown
 * 5 seconds. Every half second (SN-6, profile interval), and after a fade
 * to black (a new area). Where the menu won't open (a scene, a fight), the
 * last picture stays, and the next try isn't held back. (The Japanese
 * release, Craft Sword Monogatari, has the same addresses.) */
#define SN_MENU 0x03000120     /* 0 in the START menu, 4 on its Status screen */
#define SN_MENU_ROW 0x03000122 /* the START menu's cursor: Status is 5 */
#define SN_MENU_DISP 0x3340    /* DISPCNT in the menu and its screens */
#define SN_PLACE_Y 136         /* the Place bar: the menu's rows 136-159 */
#define SN_PLACE_HEAD 144      /* its heading (PLACE) above this row, the box with the name below */
#define SN_STATS_X 80          /* where the Status's lines between ATK, DEF... start */
#define SN_CAP_X0 233          /* the heading's end piece, columns 233-238 */
#define SN_CAP_X1 238
#define SN_V_TITLE 0xF0000020  /* 1 on the title screen (BG1-3 set up as there) or in a battle: the logo */
#define SN_SCENE 0x02000400    /* 1 in a battle (walking about 2-4, by area; 0 on the title) */

static uint32_t sn_virt(Emu* e, uint32_t addr) {
	if (addr != SN_V_TITLE) return 0;
	if (emu_read16(e, 0x0400000A) == 0x1F0B && emu_read16(e, 0x0400000C) == 0x0F06) return 1;
	/* a battle (SN-7): the scene byte and display mode 1 */
	return emu_read8(e, SN_SCENE) == 1 && (emu_read16(e, 0x04000000) & 7) == 1;
}

static bool sn_in(Emu* s, int menu) {
	return emu_read16(s, 0x04000000) == SN_MENU_DISP && emu_read8(s, SN_MENU) == menu;
}

static bool sn_wait(Emu* s, int menu, int frames) {
	for (int f = 0; f < frames && !sn_in(s, menu); ++f) emu_frame(s, 0);
	return sn_in(s, menu);
}

#define SN_PAGES 6 /* characters on the Status at most (the hero and the guardian beasts) */

/* the Status page in fb, with the menu's Place bar over its bottom (SN-2) */
static void sn_page(const uint32_t* status, const uint32_t* place, uint32_t* out, int w, int h) {
	int cw = w < GBA_W ? w : GBA_W;
	for (int y = 0; y < h && y < GBA_H; ++y) {
		uint32_t* o = &out[y * w];
		memcpy(o, &status[y * GBA_W], (size_t) cw * 4);
		if (y < SN_PLACE_Y) continue;
		const uint32_t* pl = &place[(y - SN_PLACE_Y) * GBA_W];
		if (y >= SN_PLACE_HEAD) {
			memcpy(o, pl, (size_t) cw * 4); /* the box with the name: the full width */
			continue;
		}
		/* its heading only as far as the stats' lines start, with the
		 * heading's end piece (columns 233-238) moved there */
		int cap = SN_CAP_X1 - SN_CAP_X0 + 1, x0 = SN_STATS_X - cap;
		memcpy(o, pl, (size_t) x0 * 4);
		memcpy(o + x0, pl + SN_CAP_X0, (size_t) cap * 4);
	}
}

/* most of the picture dark (the pause between two characters' pages) */
static bool sn_dark(const uint32_t* fb) {
	int dark = 0;
	for (int i = 0; i < GBA_W * GBA_H; i += 7) {
		uint32_t c = fb[i];
		if ((c & 0xFF) + ((c >> 8) & 0xFF) + ((c >> 16) & 0xFF) < 96) ++dark;
	}
	return dark * 7 > GBA_W * GBA_H * 3 / 4;
}

/* runs frames until the picture has held still for 3, not dark (the next
 * character's page has slid in: the last one slides out, the screen stays
 * dark ~18 frames, the next slides in, ~47 frames in all); false if it
 * hasn't within max */
static bool sn_settle(Emu* s, int max) {
	BIG(uint32_t, prev, GBA_W * GBA_H);
	if (!prev) return false; /* (no memory for it: issue #140) */
	int still = 0;
	for (int f = 0; f < max; ++f) {
		emu_frame(s, 0);
		still = f && !memcmp(prev, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H))) && !sn_dark(emu_fb(s)) ? still + 1 : 0;
		if (still >= 3) return true;
		memcpy(prev, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	return false;
}

/* The Status with the Place bar; with several characters (SN-5), one page
 * each, R turning to the next, until the first comes round again. Where the
 * menu won't open (a scene, a fade), "map button did nothing": a quick
 * failure that doesn't hold the next capture back (SN-6). */
static const char* sn_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	static uint32_t place[GBA_W * (GBA_H - SN_PLACE_Y)];
	BIG(uint32_t, first, GBA_W * GBA_H);
	if (!first) return "out of memory"; /* (no memory for it: issue #140) */
	int max = *nOut < SN_PAGES ? *nOut : SN_PAGES;
	*nOut = 1;
	*step = 300; /* 5 seconds a character */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (sn_in(s, 4)) {
		/* the Status open: back to the menu for the Place bar first */
		aw_tap(s, K_B, 1);
		if (!sn_wait(s, 0, 90)) return "the menu didn't come back";
	} else if (!sn_in(s, 0)) {
		aw_tap(s, K_START, 1);
		if (!sn_wait(s, 0, 60)) return "map button did nothing";
	}
	aw_run(s, 0, 20); /* (past its fade-in) */
	memcpy(place, &emu_fb(s)[SN_PLACE_Y * GBA_W], sizeof(place));
	for (int i = 0; i < 10 && emu_read8(s, SN_MENU_ROW) != 5; ++i) aw_tap(s, K_DOWN, 1);
	if (emu_read8(s, SN_MENU_ROW) != 5) return "Status not reached in the menu";
	aw_tap(s, K_A, 1);
	if (!sn_wait(s, 4, 90)) return "the Status didn't open";
	aw_run(s, 0, 40); /* (past its fade-in) */
	memcpy(first, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	sn_page(first, place, out[0], w, h);
	/* the next characters: R, until the first is back (one character: R
	 * changes nothing) */
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(last, first, (sizeof(uint32_t) * (GBA_W * GBA_H)));
	int n = 1;
	for (int tries = 0; n < max && tries < 3;) {
		aw_tap(s, K_R, 1);
		aw_run(s, 0, 30); /* (the page sliding out, the dark between: not drawn) */
		if (!sn_settle(s, 90)) break;
		if (!memcmp(first, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)))) break; /* round to the first again */
		if (!memcmp(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)))) {
			/* (R not taken yet, just after a page slid in: again; one
			 * character, R never changes anything) */
			++tries;
			continue;
		}
		memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
		sn_page(emu_fb(s), place, out[n], w, h);
		++n, tries = 0;
	}
	*nOut = n;
	return NULL;
}

/* ----------------------------------------- Summon Night: Swordcraft Story 2
 *
 * The Status screen (START, UP twice past the page arrow to Status, A),
 * whole, as the game draws it; with more than one character (SN2-5), R
 * wipes to the next, one page each, 5 seconds apart, until R changes
 * nothing (the last: it has only the L icon). No Place bar (no clean place
 * to take it from). Where the menu won't open, the quick failure, as for
 * Swordcraft Story (USA and Japan alike). */
#define SN2_DISP 0x3F40      /* DISPCNT in the menu and the Status */
#define SN2_SCREEN 0x03000002 /* 0x0434 on the Status, 0x03AC in the menu */

static bool sn2_status(Emu* s) {
	return emu_read16(s, 0x04000000) == SN2_DISP && emu_read16(s, SN2_SCREEN) == 0x0434;
}

/* The L and R icons in the Status's bottom corners (several characters:
 * R on the first, L on the last, both between), covered: an icon pixel
 * becomes the clean page's (the last's corner has no R, the first's no L)
 * where that's the panel's frame, else the nearest pixel further in on its
 * own row (the portrait or the panel behind). Boxes: L x 0-12, R x 226-238,
 * rows 148-159 (SN2-5). */
#define SN2_ICON_Y0 148
static bool sn2_icon_px(uint32_t c) {
	c &= 0xFFFFFF;
	return c == 0x525252 || c == 0xFFFFFF || c == 0xC6C6C6 || c == 0xA5A5A5;
}

static bool sn2_frame_px(uint32_t c) {
	/* (the frame's browns, in the framebuffer's R, G, B byte order) */
	static const uint32_t frame[] = { 0x4284AD, 0x428CAD, 0x398CAD, 0x3984AD, 0x396B84, 0x315A6B, 0x31526B, 0x73ADCE };
	c &= 0xFFFFFF;
	for (size_t i = 0; i < sizeof(frame) / sizeof(*frame); ++i) {
		if (c == frame[i]) return true;
	}
	return false;
}

static void sn2_cover(uint32_t* page, int w, const uint32_t* clean, int x0, int x1, int dir) {
	for (int y = SN2_ICON_Y0; y < GBA_H; ++y) {
		for (int x = x0; x <= x1; ++x) {
			uint32_t* p = &page[y * w + x];
			if (!sn2_icon_px(*p)) continue;
			uint32_t c = clean[y * w + x];
			if (!sn2_frame_px(c)) {
				int i = x;
				while (i >= x0 && i <= x1 && sn2_icon_px(page[y * w + i])) i += dir;
				if (i >= 0 && i < GBA_W) c = page[y * w + i];
			}
			*p = c;
		}
	}
}

static const char* sn2_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return "out of memory"; /* (no memory for it: issue #140) */
	int max = *nOut < SN_PAGES ? *nOut : SN_PAGES;
	*nOut = 1;
	*step = 300; /* 5 seconds a character */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (emu_read16(s, 0x04000000) != 0x1F40) return "map button did nothing"; /* (not walking about) */
	aw_tap(s, K_START, 1);
	int f = 0;
	while (f < 60 && emu_read16(s, 0x04000000) != SN2_DISP) emu_frame(s, 0), ++f;
	if (f >= 60) return "map button did nothing";
	aw_run(s, 0, 36); /* (the menu takes input ~30 frames after START) */
	aw_tap(s, K_UP, 2);
	aw_tap(s, K_A, 1);
	for (f = 0; f < 60 && !sn2_status(s); ++f) emu_frame(s, 0);
	if (!sn2_status(s)) return "the Status didn't open";
	if (!sn_settle(s, 120)) return "the Status didn't settle";
	int cw = w < GBA_W ? w : GBA_W;
	memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[0][y * w], &last[y * GBA_W], (size_t) cw * 4);
	int n = 1;
	for (int tries = 0; n < max && tries < 3;) {
		aw_tap(s, K_R, 1);
		aw_run(s, 0, 10);
		if (!sn_settle(s, 120)) break;
		if (!memcmp(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)))) {
			/* (R not taken yet, or the last character) */
			++tries;
			continue;
		}
		memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
		for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[n][y * w], &last[y * GBA_W], (size_t) cw * 4);
		++n, tries = 0;
	}
	*nOut = n;
	if (n > 1 && w == GBA_W && h >= GBA_H) {
		/* the icons covered on every page, from copies of the first and the
		 * last as taken (rows GBA_W apart, as the profile's crop is) */
		BIG(uint32_t, firstC, GBA_W * GBA_H);
		BIG(uint32_t, lastC, GBA_W * GBA_H);
		if (!firstC || !lastC) return "out of memory"; /* (no memory for it: issue #140) */
		memcpy(firstC, out[0], (sizeof(uint32_t) * (GBA_W * GBA_H)));
		memcpy(lastC, out[n - 1], (sizeof(uint32_t) * (GBA_W * GBA_H)));
		for (int i = 0; i < n; ++i) {
			if (i > 0) sn2_cover(out[i], w, firstC, 0, 12, 1);         /* (L: all but the first) */
			if (i < n - 1) sn2_cover(out[i], w, lastC, 226, 238, -1);  /* (R: all but the last) */
		}
	}
	return NULL;
}

/* ------------------------------------------ Final Fantasy Tactics Advance
 *
 * In battles the second screen shows, with the cursor on a unit, that
 * unit's Status screen (the whole screen, as the game draws it), turning
 * between its Equip and Abilities pages every 5 seconds; with the cursor
 * on no unit (or one whose Status won't open), the turn order (L's list)
 * centred, with the Laws (SYSTEM > Laws) above it. All are brought up on
 * the shadow core: B to back out of whatever's open, then for the Status A
 * (twice if the first only puts the cursor on the unit), DOWN to its
 * menu's Status (the last item, highlighted orange), A; RIGHT for the
 * other page. Before the first picture, and outside battles, the logo
 * (hud.logoUnder, logoAlways). They're taken only with the map (or a
 * Status) showing: while a unit moves or acts, on the enemy's turn and in
 * scenes the last ones stay. (The earlier versions: the game's menus and
 * dialogue moved to the second screen with a ROM patch tagging its UI
 * sprites, until v1.3.1; the Status, Mission, Laws and turn order in the
 * corners of a bigger picture, until v1.3.2's later test builds: both in
 * git history.) */
#define FT_MAP_CNT 0x4C03    /* BG0CNT on the battle map */
#define FT_STATUS_CNT 0x8E0B /* BG0CNT on a unit's Status screen */
#define FT_CURSOR 0x0200F6A4 /* the map cursor's x, y (Japan: 0x30 lower) */
#define FT_AT_UNIT 0x0200F6A0 /* the unit under the cursor (its data), 0 if none, while
                               * nothing's open on the map (Japan: 0x30 lower) */
#define FT_ACTIVE 0x0200F4EC  /* the unit whose turn it is (its data; Japan: 0x30 lower) */
#define FT_UI 0x0200F5C6     /* 1 with nothing open on the map (0 the active unit's menu,
                              * 2 another unit's, the system menu or a Status, 3 the turn
                              * order, 5 the active unit's menu once it's moved...; Japan:
                              * 0x30 lower) */
#define FT_IN_BATTLE 0x03000E4E /* 1 in a battle (its scenes, moves, menus too), else 0 */
#define FT_SCENE 0x0201639C /* 0 while a battle's fought; set while a scene plays on the
                             * battle map (the camera turning to the last enemy KO'd,
                             * the talk once it's won, the snowball fight's end), so
                             * the battle's over for the second screen (Japan's
                             * FT_SCENE_: 0x30 lower). (0x03000E08 stays set
                             * from the first battle won on; 0x0202F254 is set at the
                             * snowball fight's end only.) */
/* The world map (FT-14; Japan's addresses: the FT_*_ lookups) */
#define FT_MODE_TOWN 60      /* FT_MODE in a town's Pub, Shop and Prison (early on and
                                * by Kingmoon alike) */
#define FT_WM_BG01 0x8C028A03u /* BG0CNT, BG1CNT on the world map (its Laws, notices and
                                * town menus too; Japan the same) */
#define FT_WM_BG23 0x2F082E09u /* BG2CNT, BG3CNT there */
#define FT_MODE 0x02002191     /* not the screen: it follows the story (0x02001F6C, 0 on
                                * the title, 1, 2, 3 by Kingmoon): that in a battle, one
                                * more on the world map (3 early on, 4 by Kingmoon);
                                * 1 or 2 in a battle, 60 in a town's Pub... */
#define FT_WM_STATE 0x0200FD2B /* on the world map: 255 free, 1 the Laws (L) open, 2 a
                                * town's menu, 0 a notice */
#define FT_LOC 0x02001F69      /* the location the clan is at (18 Cyril, 19 Sprohm...), from
                                * when it gets there */
#define FT_WM_STILL 0x02002C29 /* 0 while the clan travels and in a place's menu, else 24
                               * (climbing back over ~15 frames as a menu closes) */
#define FT_WM_CURSOR 0x02002C2A /* the location under the world map's cursor, 0 between
                                 * them. The Laws window shows the laws on the day the
                                 * clan would get there (lettered on blue and red); on the
                                 * clan's own place or between places, today's (orange) */
/* (Japan's: its world map's found by what they do, its scene's 0x30 lower) */
#define FT_JP(e, usa, jpn) ((e)->gameCode[3] == 'J' ? (uint32_t) (jpn) : (uint32_t) (usa))
#define FT_JP30(e, usa) ((usa) - FT_JP(e, 0, 0x30)) /* (the battle's addresses: Japan's 0x30 lower) */
#define FT_MODE_(e) FT_JP(e, FT_MODE, 0x02002221)
#define FT_WM_STATE_(e) FT_JP(e, FT_WM_STATE, 0x0200FB63)
#define FT_LOC_(e) FT_JP(e, FT_LOC, 0x02001F59)
#define FT_WM_CURSOR_(e) FT_JP(e, FT_WM_CURSOR, 0x02002C3A)
#define FT_WM_STILL_(e) FT_JP(e, FT_WM_STILL, 0x02002C39)
#define FT_SCENE_(e) FT_JP(e, FT_SCENE, 0x0201636C)
#define FT_V_BATTLE 0xF0000010 /* 1 in a battle, outside its scenes (FT_SCENE) */
#define FT_V_IDLE 0xF0000011   /* 1 on a battle's map or a unit's Status (not a move or an
                                * action), or on the world map with nothing or the Laws open */
#define FT_V_SHOWN 0xF0000012  /* 1 in a battle (FT_V_BATTLE) or on the world map */
#define FT_V_TURN 0xF0000015   /* in a battle, the active unit's data (its low 16 bits),
                                * + 0x10000 if it isn't yours (FT_V_THEIRS), its top
                                * bits from the other units' turn counters
                                * (ft_turn_sig); 0 for a few frames between two turns:
                                * each turn's start a change, one unit's second in a
                                * row too (FT-13) */
#define FT_V_THEIRS 0xF0000014 /* 1 in a battle when it isn't your turn: the active unit
                               * an enemy, the judge or a guest (its data's flags, +0x29 of
                               * the unit FT_ACTIVE's record points to: 0x80 an enemy, 0x10
                               * the judge, 0x20 a guest; 0 a clan member) */
#define FT_V_LOC 0xF0000013    /* on the world map, the clan's location + 1, FT_WM_STATE
                                * << 8 and 1 << 16 with the cursor on it; else 0 */

static bool ft_world(Emu* e) {
	/* (the world map's own screen: its four BG layers set up so, with its
	 * Laws, a notice or a town's menu open too, in Japan as well; FT_MODE
	 * isn't the world map's: it climbs with the story, 3 there early on,
	 * 4 by Kingmoon) */
	return emu_read8(e, FT_IN_BATTLE) == 0 && emu_read32(e, 0x04000008) == FT_WM_BG01 &&
	       emu_read32(e, 0x0400000C) == FT_WM_BG23;
}

/* A unit's second turn in a row (FT-13): the other units' turn counters
 * (CT, 16 bits at +0xD0 of each unit's data; whoever reaches 1000 gets the
 * turn), hashed. They stay put all through a turn and all move on in the
 * gap between two turns, the same unit's next one too, which reads the
 * same active record and its CT 1000 again. The units are a table of
 * 0x90-byte records, each starting with a pointer to its unit's data
 * (0x020223AC in the USA's battles, Japan's 0x30 lower), the active one
 * (FT_ACTIVE) among them; the words either side of the table aren't EWRAM
 * pointers, so it's walked out from the active record. With no other
 * unit's counter moving (all stopped or KO'd), a second turn still goes
 * unnoticed. (The game keeps no count of turns and no previous unit; the
 * gap alone was missed: game.c's back-off after the facing prompt's
 * failed captures covers it.) */
static uint32_t ft_turn_sig(Emu* e, uint32_t rec) {
	uint32_t h = 2166136261u, lo = rec, hi = rec;
	while (emu_read32(e, lo - 0x90) >> 24 == 0x02 && rec - lo < 0x90 * 16) lo -= 0x90;
	while (emu_read32(e, hi + 0x90) >> 24 == 0x02 && hi - rec < 0x90 * 16) hi += 0x90;
	for (uint32_t r = lo; r <= hi; r += 0x90) {
		uint32_t ch = emu_read32(e, r);
		if (r == rec || ch >> 24 != 0x02) continue;
		h = (h ^ emu_read16(e, ch + 0xD0)) * 16777619u;
	}
	return h;
}

static uint32_t ft_virt(Emu* e, uint32_t addr) {
	/* (a scene on the battle map is out of it: the logo; above all the
	 * one once the battle's won) */
	/* (the scene's word is a pointer into EWRAM while one plays; else 0,
	 * or in some battles a stray byte: Japan's read 0x80 in one) */
	bool in = emu_read8(e, FT_IN_BATTLE) == 1 && (emu_read32(e, FT_SCENE_(e)) >> 24) != 0x02 &&
	          emu_read8(e, FT_MODE_(e)) != FT_MODE_TOWN; /* (a town's Pub, Shop or Prison reads in a battle too) */
	if (addr == FT_V_BATTLE) return in;
	if (addr == FT_V_TURN) {
		if (!in) return 0;
		uint32_t rec = emu_read32(e, FT_JP30(e, FT_ACTIVE));
		if (rec >> 24 != 0x02) return 0;
		/* (the other units' counters in its top bits: the key stays changed
		 * after a unit's second turn has begun, not only for the gap) */
		return ((rec & 0xFFFF) | ft_virt(e, FT_V_THEIRS) << 16) ^ (ft_turn_sig(e, rec) & 0xFFFE0000u);
	}
	if (addr == FT_V_THEIRS) {
		uint32_t rec = emu_read32(e, FT_JP30(e, FT_ACTIVE));
		uint32_t ch = rec >> 24 == 0x02 ? emu_read32(e, rec) : 0;
		return in && ch >> 24 == 0x02 && (emu_read8(e, ch + 0x29) & 0xF0) != 0;
	}
	if (addr == FT_V_SHOWN) return in || ft_world(e);
	if (addr == FT_V_LOC) {
		if (!ft_world(e)) return 0;
		uint8_t at = emu_read8(e, FT_LOC_(e)), cur = emu_read8(e, FT_WM_CURSOR_(e));
		return (at + 1u) | (uint32_t) emu_read8(e, FT_WM_STATE_(e)) << 8 | (cur == at || !cur) << 16;
	}
	if (addr != FT_V_IDLE) return 0;
	if (ft_world(e)) {
		/* (a place's menu, a town's or a mission's: the clan's there; it
		 * reads FT_WM_STILL 0 too) */
		uint8_t w = emu_read8(e, FT_WM_STATE_(e));
		return ((w == 255 || w == 1) && emu_read8(e, FT_WM_STILL_(e))) || w == 2;
	}
	uint16_t c = emu_read16(e, 0x04000008);
	return in && (c == FT_MAP_CNT || c == FT_STATUS_CNT);
}

static uint32_t ft_cursor(Emu* e) {
	return FT_JP30(e, FT_CURSOR);
}

/* the bottom row of a unit's menu (always Status) has orange lettering in
 * it when it's selected (white when not); counts of each */
static void ft_menu_row(Emu* s, int* orange, int* white) {
	*orange = *white = 0;
	for (int y = 128; y < 144; ++y) {
		for (int x = 180; x < 236; ++x) {
			uint32_t c = emu_fb(s)[y * GBA_W + x];
			int r = c & 0xFF, g = (c >> 8) & 0xFF, b = (c >> 16) & 0xFF;
			if (r > 200 && g > 60 && g < 170 && b < 90) ++*orange;
			else if (r > 220 && g > 220 && b > 220) ++*white;
		}
	}
}

/* B until nothing's open on the map (out of the Status, a menu, a move,
 * the list), and no more: B with nothing open hides the unit's panel and
 * then changes the view. False if it never gets there. */
static bool ft_back(Emu* s) {
	uint32_t ui = FT_JP30(s, FT_UI);
	for (int i = 0; i < 8; ++i) {
		aw_run(s, 0, 12);
		if (emu_read8(s, ui) == 1 && emu_read16(s, 0x04000008) == FT_MAP_CNT) return true;
		aw_tap(s, K_B, 1);
	}
	return false;
}

static bool ft_bg0(Emu* s, uint16_t cnt) {
	return emu_read16(s, 0x04000008) == cnt;
}

/* FT-9's background: the Status screen's angled checkerboard (BG0 alone),
 * from the first Status the hidden copy opens; the same in every battle. */
BIG_FILE(uint32_t, ftChecker, GBA_W * GBA_H)
static bool ftCheckerOk;
static void ft_take_checker(Emu* s) {
	uint32_t* const ftChecker = ftCheckerGet();
	if (ftCheckerOk || !ftChecker) return;
	void* t = malloc(emu_state_size(s));
	if (!t) return;
	if (emu_state_save(s, t)) {
		emu_layers(s, 0x01);
		emu_state_load(s, t);
		emu_frame(s, 0);
		memcpy(ftChecker, emu_fb(s), PICTURE_BYTES);
		int other = 0;
		for (int i = 1; i < GBA_W * GBA_H; ++i) other += ftChecker[i] != ftChecker[0];
		ftCheckerOk = other > GBA_W * GBA_H / 8; /* (a pattern, not a blank) */
		emu_layers(s, 0x1F);
		emu_state_load(s, t);
	}
	free(t);
}

/* The Status screen's two pages into page[0], page[1], of the unit under
 * the cursor (or the one open already); false if there's none there or
 * it didn't open. */
static bool ft_status(Emu* s, const void* state, uint32_t page[2][GBA_W * GBA_H]) {
	if (!emu_state_load(s, state)) return false;
	emu_frame(s, 0);
	if (!ft_bg0(s, FT_STATUS_CNT)) {
		uint32_t ui = FT_JP30(s, FT_UI);
		/* the active unit's menu up once it's moved (5): its Status from
		 * there (B on it frees the cursor only for a moment, with the unit
		 * under it not yet known) */
		bool other = false;
		if (!(ft_bg0(s, FT_MAP_CNT) && emu_read8(s, ui) == 5)) {
			if (!ft_bg0(s, FT_MAP_CNT) || !ft_back(s)) return false;
			/* no unit under the cursor: no Status (FT-9: the turn order) */
			uint32_t at = emu_read32(s, FT_JP30(s, FT_AT_UNIT));
			if (!at) return false;
			/* another unit than the one whose turn it is: A brings up its own
			 * menu (2); the judge has none, and A on it brings up the active
			 * unit's (0) instead: no Status for the judge (FT-9) */
			other = at != emu_read32(s, FT_JP30(s, FT_ACTIVE));
		}
		bool sel = false;
		int moves = 0;
		for (int i = 0; i < 14 && !sel; ++i) {
			aw_run(s, 0, 8);
			int orange, white;
			ft_menu_row(s, &orange, &white);
			uint8_t u = emu_read8(s, ui);
			bool menu = u == 0 || u == 2 || u == 5; /* (the active unit's, another unit's, the active one's once it's moved) */
			if (other && u == 0) return false; /* (the judge: the active unit's menu came up) */
			sel = menu && orange > 40;
			if (sel) break;
			/* to Status, the last item: UP once (the menu wraps round),
			 * else DOWN; A while there's no menu yet */
			if (menu) aw_tap(s, moves++ ? K_DOWN : K_UP, 1);
			else aw_tap(s, K_A, 1);
		}
		if (!sel) return false;
		aw_tap(s, K_A, 1);
		int f = 0;
		while (f < 120 && !ft_bg0(s, FT_STATUS_CNT)) emu_frame(s, 0), ++f;
		if (!ft_bg0(s, FT_STATUS_CNT)) return false;
	}
	aw_run(s, 0, 40); /* (past its fade-in) */
	memcpy(page[0], emu_fb(s), sizeof(page[0]));
	ft_take_checker(s);
	aw_tap(s, K_RIGHT, 1);
	aw_run(s, 0, 30);
	memcpy(page[1], emu_fb(s), sizeof(page[1]));
	return ft_bg0(s, FT_STATUS_CNT);
}

/* A window the game draws on BG2 (lettering, frame) over BG3 (its box)
 * cut out of the frame showing now, without the map: the box around
 * BG2's and BG3's pixels, w x h within the limits given, FT_HOLE where
 * they have nothing (its corners); false if not. */
#define FT_HOLE 0x00000001u
/* (bg3 given: out gets BG2 alone and bg3 BG3 alone, over the same box) */
static bool ft_cut(Emu* s, void* tmp, uint32_t* out, uint32_t* bg3, int* ow, int* oh, int minW, int maxW, int minH, int maxH) {
	if (!emu_state_save(s, tmp)) return false;
	BIG(uint32_t, none, GBA_W * GBA_H);
	BIG(uint32_t, only3, GBA_W * GBA_H);
	if (!none || !only3) return false; /* (no memory for it: issue #140) */
	emu_mark_backdrop(s, true);
	emu_layers(s, 0);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	memcpy(none, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	if (bg3) {
		emu_layers(s, 0x08);
		emu_state_load(s, tmp);
		emu_frame(s, 0);
		memcpy(only3, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	emu_layers(s, bg3 ? 0x04 : 0x0C);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	int x0 = GBA_W, y0 = GBA_H, x1 = -1, y1 = -1;
	for (int y = 0; y < GBA_H; ++y) {
		for (int x = 0; x < GBA_W; ++x) {
			int i = y * GBA_W + x;
			if (emu_fb(s)[i] == none[i] && (!bg3 || only3[i] == none[i])) continue;
			x0 = x < x0 ? x : x0, x1 = x > x1 ? x : x1, y0 = y < y0 ? y : y0, y1 = y > y1 ? y : y1;
		}
	}
	int w = x1 - x0 + 1, h = y1 - y0 + 1;
	bool ok = x1 >= 0 && w >= minW && w <= maxW && h >= minH && h <= maxH;
	if (ok) {
		*ow = w, *oh = h;
		for (int y = 0; y < h; ++y) {
			for (int x = 0; x < w; ++x) {
				int i = (y0 + y) * GBA_W + x0 + x;
				uint32_t c = emu_fb(s)[i];
				out[y * w + x] = c == none[i] ? FT_HOLE : c | 0xFF000000;
				if (bg3) bg3[y * w + x] = only3[i] == none[i] ? FT_HOLE : only3[i] | 0xFF000000;
			}
		}
	}
	emu_mark_backdrop(s, false);
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp);
	return ok;
}

/* The turn order list (L) cut out; false if it didn't open. */
static uint16_t ftListBlend; /* BLDALPHA with the list up (its box over the battle) */
static bool ft_list(Emu* s, const void* state, void* tmp, uint32_t* out, uint32_t* bg3, int* ow, int* oh) {
	if (!emu_state_load(s, state)) return false;
	emu_frame(s, 0);
	if (!ft_bg0(s, FT_MAP_CNT) && !ft_bg0(s, FT_STATUS_CNT)) return false;
	/* (the active unit's menu once it's moved (5): B on it frees the
	 * cursor only for a moment, L then brings the menu back (0); B there,
	 * and L again. Only from that menu: elsewhere, as it comes) */
	uint32_t ui = FT_JP30(s, FT_UI);
	bool moved = emu_read8(s, ui) == 5;
	if (!ft_back(s)) return false;
	for (int i = 0; i < 3; ++i) {
		aw_tap(s, K_L, 1);
		aw_run(s, 0, 40);
		if (!moved || emu_read8(s, ui) != 0) break;
		aw_tap(s, K_B, 1);
		aw_run(s, 0, 12);
	}
	ftListBlend = emu_read16(s, 0x04000052);
	return ft_cut(s, tmp, out, bg3, ow, oh, 100, 180, 100, GBA_H);
}

/* SYSTEM (Start on the map) > row (1 Mission, 2 Laws) and its window cut
 * out; false if it didn't open. The menu's rows are 16 lines apart from
 * line 48, the selected one lettered in orange. */
static bool ft_system(Emu* s, const void* state, void* tmp, int row, uint32_t* out, uint32_t* bg3, int* ow, int* oh) {
	if (!emu_state_load(s, state)) return false;
	emu_frame(s, 0);
	if (!ft_bg0(s, FT_MAP_CNT) && !ft_bg0(s, FT_STATUS_CNT)) return false;
	/* (as in ft_list: the moved unit's menu coming back, B, START again) */
	uint32_t ui = FT_JP30(s, FT_UI);
	bool moved = emu_read8(s, ui) == 5;
	if (!ft_back(s)) return false;
	for (int i = 0; i < 3; ++i) {
		aw_tap(s, K_START, 1);
		if (!moved) break;
		aw_run(s, 0, 16);
		if (emu_read8(s, ui) != 0) break;
		aw_tap(s, K_B, 1);
		aw_run(s, 0, 12);
	}
	bool sel = false;
	for (int i = 0; i < 8 && !sel; ++i) {
		aw_run(s, 0, 16);
		int orange = 0;
		for (int y = 48 + row * 16; y < 64 + row * 16; ++y) {
			for (int x = 170; x < 236; ++x) {
				uint32_t c = emu_fb(s)[y * GBA_W + x];
				int r = c & 0xFF, g = (c >> 8) & 0xFF, b = (c >> 16) & 0xFF;
				if (r > 200 && g > 60 && g < 170 && b < 90) ++orange;
			}
		}
		sel = orange > 40;
		if (!sel) aw_tap(s, K_DOWN, 1);
	}
	if (!sel) return false;
	aw_tap(s, K_A, 1);
	aw_run(s, 0, 40);
	return row == 1 ? ft_cut(s, tmp, out, bg3, ow, oh, 150, GBA_W, 100, GBA_H)
	                : ft_cut(s, tmp, out, bg3, ow, oh, 90, GBA_W, 24, 90); /* (Japan's Laws: about 104 wide) */
}

static void ft_put(uint32_t* o, int w, int h, const uint32_t* src, int sw, int sh, int px, int py) {
	for (int y = 0; y < sh; ++y) {
		for (int x = 0; x < sw; ++x) {
			uint32_t c = src[y * sw + x];
			int nx = px + x, ny = py + y;
			if (c != FT_HOLE && nx >= 0 && ny >= 0 && nx < w && ny < h) o[ny * w + nx] = c | 0xFF000000;
		}
	}
}

/* the Status screen's checkerboard as a background (FT-9, FT-14), dark
 * grey before there's one */
static void ft_backdrop(uint32_t* o, int w, int h) {
	const uint32_t* const ftChecker = ftCheckerOk ? ftCheckerGet() : NULL;
	for (int y = 0; y < h; ++y) {
		for (int x = 0; x < w; ++x) {
			int cx = x - (w - GBA_W) / 2, cy = y - (h - GBA_H) / 2;
			o[y * w + x] = ftChecker && cx >= 0 && cy >= 0 && cx < GBA_W && cy < GBA_H ? ftChecker[cy * GBA_W + cx] | 0xFF000000 : SCREEN_GREY;
		}
	}
}

static bool ft_is_cyan(uint32_t c);

/* The checkerboard from the Party screen (FT-14): what's open on the
 * world map closed (B: the Laws, a place's menu or Info), then START,
 * Party (the menu's first row): the party's screen has it on BG0, as a
 * Status has. True if it got as far as START (a try), false if the map
 * never came free (a notice, travelling). Leaves the copy where it got. */
static bool ft_party_checker(Emu* s) {
	for (int i = 0; i < 6 && emu_read8(s, FT_WM_STATE_(s)) != 255; ++i) {
		aw_tap(s, K_B, 1);
		for (int f = 0; f < 30 && emu_read8(s, FT_WM_STATE_(s)) != 255; ++f) emu_frame_blind(s, 0);
	}
	for (int f = 0; f < 90 && (emu_read8(s, FT_WM_STATE_(s)) != 255 || emu_read8(s, FT_WM_STILL_(s)) < 24); ++f) emu_frame_blind(s, 0);
	if (emu_read8(s, FT_WM_STATE_(s)) != 255 || !emu_read8(s, FT_WM_STILL_(s))) return false;
	aw_run(s, 0, 15); /* (START just after a window closes does nothing) */
	aw_tap(s, K_START, 1);
	aw_run(s, 0, 30);
	aw_tap(s, K_A, 1);
	for (int f = 0; f < 90 && !ft_bg0(s, FT_STATUS_CNT); ++f) emu_frame_blind(s, 0);
	aw_run(s, 0, 40); /* (past its fade-in) */
	if (ft_bg0(s, FT_STATUS_CNT)) ft_take_checker(s);
	return true;
}

/* The world map's Laws (FT-14): the Laws window (L) cut out (BG2 its
 * boxes, BG3 its lettering: not the map, the L Law sign or the pointer,
 * sprites), centred on dark grey; taken again when the clan's somewhere new (or the Laws are
 * open in the game), else the last one again; only with the cursor on the
 * clan or between places (elsewhere it shows another day's laws). */
BIG_FILE(uint32_t, ftLaws, GBA_W * GBA_H)
static int ftLawsW, ftLawsH;
static uint32_t ftLawsAt; /* the location it was taken at + 1; 0 none */
static const char* ft_world_laws(Emu* s, uint32_t* const* out, int w, int h) {
	uint32_t* const ftLaws = ftLawsGet();
	BIG(uint32_t, cut, GBA_W * GBA_H);
	if (!ftLaws || !cut) return "out of memory"; /* (no memory for it: issue #140) */
	uint32_t at = emu_read8(s, FT_LOC_(s)) + 1u;
	/* (a place's menu opening on arrival passes through 4 and 6: let it
	 * finish) */
	for (int f = 0; f < 30 && emu_read8(s, FT_WM_STATE_(s)) != 1 && emu_read8(s, FT_WM_STATE_(s)) != 2 && emu_read8(s, FT_WM_STATE_(s)) != 255; ++f) emu_frame_blind(s, 0);
	uint8_t st = emu_read8(s, FT_WM_STATE_(s));
	uint8_t cur = emu_read8(s, FT_WM_CURSOR_(s));
	if ((st == 1 || at != ftLawsAt) && cur && cur + 1u != at) return "the cursor's on another place";
	if (st == 2 && at != ftLawsAt) {
		/* just arrived, the place's menu up (a town's, a mission's): B
		 * closes it */
		for (int i = 0; i < 4 && emu_read8(s, FT_WM_STATE_(s)) == 2; ++i) {
			aw_tap(s, K_B, 1);
			for (int f = 0; f < 30 && emu_read8(s, FT_WM_STATE_(s)) == 2; ++f) emu_frame_blind(s, 0);
		}
		/* (it passes through other values as it closes, and FT_WM_STILL
		 * climbs back to 24 over about 15 frames) */
		for (int f = 0; f < 90 && (emu_read8(s, FT_WM_STATE_(s)) != 255 || emu_read8(s, FT_WM_STILL_(s)) < 24); ++f) emu_frame_blind(s, 0);
		st = emu_read8(s, FT_WM_STATE_(s));
		if (st != 255) return "the place's menu didn't close";
		cur = emu_read8(s, FT_WM_CURSOR_(s));
		if (cur && cur + 1u != at) return "the cursor's on another place";
	}
	if (st != 1 && at != ftLawsAt) {
		if (st != 255 || !emu_read8(s, FT_WM_STILL_(s))) return "not free on the world map";
		/* (L does nothing while a town's menu is still closing: again) */
		for (int i = 0; i < 6 && emu_read8(s, FT_WM_STATE_(s)) != 1; ++i) {
			aw_tap(s, K_L, 1);
			for (int f = 0; f < 20 && emu_read8(s, FT_WM_STATE_(s)) != 1; ++f) emu_frame_blind(s, 0);
		}
		if (emu_read8(s, FT_WM_STATE_(s)) != 1) return "the Laws didn't open";
	}
	if (st == 1 || at != ftLawsAt) {
		aw_run(s, 0, 40); /* (the window's opening) */
		if (emu_cancelled(s)) return "called off";
		void* tmp = malloc(emu_state_size(s));
		if (!tmp) return "out of memory";
		int cw, ch;
		bool ok = ft_cut(s, tmp, cut, NULL, &cw, &ch, 150, GBA_W, 100, GBA_H);
		free(tmp);
		if (emu_cancelled(s)) return "called off";
		if (!ok) return "the Laws window wasn't found";
		/* (R on the world map opens a place's Info window, with the same
		 * FT_WM_STATE as the Laws: the Laws have their cyan fields, the
		 * Info window none) */
		int cyan = 0;
		for (int i = 0; i < cw * ch; ++i) cyan += ft_is_cyan(cut[i]);
		if (getenv("GBADS_DEBUG")) fprintf(stderr, "ft laws: %d cyan of %dx%d\n", cyan, cw, ch);
		if (cyan < cw * ch / 10) return "not the Laws (a place's Info?)";
		memcpy(ftLaws, cut, (size_t) cw * ch * 4), ftLawsW = cw, ftLawsH = ch;
		ftLawsAt = at;
	}
	ft_backdrop(out[0], w, h);
	ft_put(out[0], w, h, ftLaws, ftLawsW, ftLawsH, (w - ftLawsW) / 2, (h - ftLawsH) / 2);
	return NULL;
}

/* FT-9 / FT-12's screen: the turn order in two columns under its LIST
 * bar made wide enough for both, its box see-through over the Status
 * screen's checkerboard by the list's own blend, the Laws below it
 * without their empty fields; centred across, together centred down.
 * lb2/lb3: the list's BG2 (lettering, bar, line) and BG3 (box) cut out,
 * lw x lh; wb2/wb3 the Laws' (BG2 the laws' names, BG3 the window).
 * False if the list isn't as expected (then FT-9's old way). */
static bool ft_is_cyan(uint32_t c) { return c != FT_HOLE && ((c >> 16) & 0xFF) > (c & 0xFF) + 40; }
static bool ft_is_tan(uint32_t c) { return c != FT_HOLE && (c & 0xFF) > ((c >> 16) & 0xFF) + 40; }
static uint32_t ft_blend(uint32_t top, uint32_t under, int eva, int evb) {
	uint32_t o = 0xFF000000;
	for (int sh = 0; sh < 24; sh += 8) {
		int v = ((int) ((top >> sh) & 0xFF) * eva + (int) ((under >> sh) & 0xFF) * evb) / 16;
		o |= (uint32_t) (v > 255 ? 255 : v) << sh;
	}
	return o;
}
static bool ft_turn_layout(uint32_t* o, int w, int h, const uint32_t* lb2, const uint32_t* lb3, int lw, int lh,
                           const uint32_t* wb2, const uint32_t* wb3, int aw, int ah) {
	/* the list: its lettering in bands (the bar, an entry a band, the line) */
	int bs[12], be[12], nb = 0;
	for (int y = 0, on = 0; y <= lh; ++y) {
		bool row = false;
		for (int x = 0; y < lh && x < lw && !row; ++x) row = lb2[y * lw + x] != FT_HOLE;
		if (row && !on && nb < 12) bs[nb] = y, on = 1;
		else if (!row && on) be[nb++] = y - 1, on = 0;
	}
	int n = nb - 2, p0 = -1, p1 = -1;
	for (int y = 0; y < lh; ++y) {
		for (int x = 0; x < lw; ++x) {
			if (lb3[y * lw + x] == FT_HOLE) continue;
			if (p0 < 0) p0 = y;
			p1 = y;
		}
	}
	if (n < 1 || n > 8 || p0 <= be[0] || p1 >= bs[nb - 1]) return false;
	int sh = n >= 2 ? (bs[n] - bs[1]) / (n - 1) : p1 - p0 + 1;
	if (sh < 8 || p0 + n * sh > p1 + 1 + 2) return false;
	int nL = (n + 1) / 2, nR = n - nL, right = 0;
	for (int k = 1; k <= n; ++k) {
		for (int y = bs[k]; y <= be[k]; ++y) {
			for (int x = 0; x < lw; ++x) if (lb2[y * lw + x] != FT_HOLE && x > right) right = x;
		}
	}
	int colW = right + 1 + 8, lim = w < GBA_W ? w : GBA_W;
	/* (two columns wider than the GBA's screen: the first alone, 01-04,
	 * rather than names cut off) */
	if (nR && 2 * colW > lim) nR = 0, n = nL;
	colW = colW > lim ? lim : colW;
	int W = nR ? 2 * colW : colW, bottom = lh - 1 - p1, H = p0 + nL * sh + bottom;
	/* the Laws: each row of fields (where the cyan field is, down its left
	 * quarter), each field empty or not (its name a dash, or nothing) */
	int rs[4], re[4], nr = 0;
	for (int y = 0, on = 0; wb3 && y <= ah; ++y) {
		bool cy = y < ah && ft_is_cyan(wb3[y * aw + aw / 4]);
		if (cy && !on && nr < 4) rs[nr] = y, on = 1;
		else if (!cy && on) {
			on = 0;
			if (y - rs[nr] >= 8) re[nr] = y - 1, ++nr; /* (a field's rows, not the heading's rim) */
		}
	}
	bool full[4][2], keep[4];
	int split[GBA_H], lawsH = 0, kept = 0;
	for (int y = 0; y < ah && y < GBA_H; ++y) {
		split[y] = aw;
		for (int x = 0; x < aw; ++x) if (ft_is_tan(wb3[y * aw + x])) { split[y] = x; break; }
	}
	for (int r = 0; r < nr; ++r) {
		for (int c = 0; c < 2; ++c) {
			int x0 = aw, x1 = -1;
			for (int y = rs[r]; y <= re[r]; ++y) {
				for (int x = 0; x < aw; ++x) {
					if (wb2[y * aw + x] == FT_HOLE || (x < split[(rs[r] + re[r]) / 2]) != (c == 0)) continue;
					x0 = x < x0 ? x : x0, x1 = x > x1 ? x : x1;
				}
			}
			full[r][c] = x1 - x0 + 1 >= 10; /* (a dash is about 6 wide) */
		}
		keep[r] = full[r][0] || full[r][1];
		kept += keep[r];
	}
	/* (the window's rows: its head, each kept row with the line below it,
	 * its foot) */
	int rowsOf[GBA_H], nRows = 0;
	if (kept) {
		for (int y = 0; y < rs[0]; ++y) rowsOf[nRows++] = y;
		for (int r = 0; r < nr; ++r) {
			if (!keep[r]) continue;
			for (int y = rs[r]; y <= re[r] + 1 && y < ah; ++y) rowsOf[nRows++] = y;
		}
		for (int y = re[nr - 1] + 2; y < ah && nRows < GBA_H; ++y) rowsOf[nRows++] = y;
		lawsH = nRows;
	}
	int gap = kept ? 4 : 0, top = (h - H - gap - lawsH) / 2;
	top = top < 0 ? 0 : top;
	ft_backdrop(o, w, h);
	/* the list */
	int eva = ftListBlend & 31, evb = (ftListBlend >> 8) & 31;
	eva = eva > 16 ? 16 : eva, evb = evb > 16 ? 16 : evb;
	if (!eva && !evb) eva = 16;
	int ox = (w - W) / 2;
	for (int y = 0; y < H; ++y) {
		for (int x = 0; x < W; ++x) {
			int sx, sy;
			uint32_t c2 = FT_HOLE, c3 = FT_HOLE;
			if (y < p0 || y >= p0 + nL * sh) {
				/* the bar and the line: their left part, then their middle
				 * repeated, then their end */
				sx = x >= W - 8 ? lw - 8 + (x - (W - 8)) : x < lw - 8 ? x : lw - 16 + (x - (lw - 8)) % 8;
				sy = y < p0 ? y : y - (p0 + nL * sh) + p1 + 1;
				if (sx >= 0 && sx < lw && sy < lh) c2 = lb2[sy * lw + sx], c3 = lb3[sy * lw + sx];
			} else {
				int r = y - p0, col = x < colW ? 0 : 1, xx = x - col * colW, k = r / sh + col * nL;
				if (k < n && xx < lw) c2 = lb2[(p0 + k * sh + r % sh) * lw + xx];
				/* (the box's colours top to bottom once over the shorter box) */
				int g = p0 + r * (p1 - p0 + 1) / (nL * sh);
				c3 = lb3[(g > p1 ? p1 : g) * lw + lw / 2];
			}
			uint32_t* d = &o[(top + y) * w + ox + x];
			if (top + y >= h || ox + x < 0 || ox + x >= w) continue;
			if (c2 != FT_HOLE) *d = c2 | 0xFF000000;
			else if (c3 != FT_HOLE) *d = ft_blend(c3, *d, eva, evb);
		}
	}
	/* the Laws, without their empty fields */
	int lx = (w - aw) / 2, ly = top + H + gap;
	for (int i = 0; i < nRows; ++i) {
		int y = rowsOf[i], r = -1;
		for (int k = 0; k < nr; ++k) if (y >= rs[k] && y <= re[k]) r = k;
		for (int x = 0; x < aw; ++x) {
			if (r >= 0 && !full[r][x < split[y] ? 0 : 1]) continue;
			uint32_t c = wb2[y * aw + x] != FT_HOLE ? wb2[y * aw + x] : wb3[y * aw + x];
			int dx = lx + x, dy = ly + i;
			if (c != FT_HOLE && dx >= 0 && dy >= 0 && dx < w && dy < h) o[dy * w + dx] = c | 0xFF000000;
		}
	}
	return true;
}

/* the turn order and the Laws as last taken: BG2, BG3, w x h */
BIG_FILE2(uint32_t, ftWin, 2, GBA_W * GBA_H)
BIG_FILE2(uint32_t, ftWin3, 2, GBA_W * GBA_H)
static int ftWw[2], ftWh[2];
/* the active unit whose turn the turn order was last checked for, and
 * whether it's been taken in that turn (FT-13) */
static uint32_t ftTurnRec, ftTurnSig;
static bool ftTurnTaken;
static unsigned ftTurnN; /* (turns noticed since the world map, for GBADS_DEBUG) */
/* FT-9's screen from the turn order and the Laws as last taken */
static void ft_draw_turn(uint32_t* o, int w, int h) {
	uint32_t (*win)[GBA_W * GBA_H] = ftWinGet(), (*win3)[GBA_W * GBA_H] = ftWin3Get();
	int *ww = ftWw, *wh = ftWh;
	for (int i = 0; i < w * h; ++i) o[i] = SCREEN_GREY;
	if (!win || !win3) return; /* (no memory for them: issue #140) */
	if (ww[0] && ft_turn_layout(o, w, h, win[0], win3[0], ww[0], wh[0], ww[1] ? win[1] : NULL, ww[1] ? win3[1] : NULL, ww[1], ww[1] ? wh[1] : 0)) return;
	/* (else as before: the Laws above the list, its last rows off the
	 * bottom) */
	for (int y = 0; y < wh[1] && ww[1]; ++y) {
		for (int x = 0; x < ww[1]; ++x) if (win[1][y * ww[1] + x] == FT_HOLE) win[1][y * ww[1] + x] = win3[1][y * ww[1] + x];
	}
	for (int y = 0; y < wh[0] && ww[0]; ++y) {
		for (int x = 0; x < ww[0]; ++x) if (win[0][y * ww[0] + x] == FT_HOLE) win[0][y * ww[0] + x] = win3[0][y * ww[0] + x];
	}
	int lh = ww[1] ? wh[1] : 0, th = ww[0] ? wh[0] : 0;
	int y0 = lh + th <= h ? (h - lh - th) / 2 : 0;
	if (ww[1]) ft_put(o, w, h, win[1], ww[1], wh[1], (w - ww[1]) / 2, y0);
	if (ww[0]) ft_put(o, w, h, win[0], ww[0], wh[0], (w - ww[0]) / 2, y0 + lh);
}

/* the Status as last taken (its 2 pages, or none: ftPages 0), the cursor's
 * key it was taken with and how many pictures it's been kept for; the
 * Party screen's tries for the checkerboard (FT-14) */
BIG_FILE2(uint32_t, ftPage, 2, GBA_W * GBA_H)
static int ftPages, ftAge, ftPartyTries;
static uint32_t ftKey;

static const char* ft_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	uint32_t (*win)[GBA_W * GBA_H] = ftWinGet(), (*win3)[GBA_W * GBA_H] = ftWin3Get();
	uint32_t (*const ftPage)[GBA_W * GBA_H] = ftPageGet();
	if (!win || !win3 || !ftPage) return "out of memory"; /* (issue #140) */
	int *ww = ftWw, *wh = ftWh;
	int max = *nOut;
	*nOut = 1;
	*step = 300; /* 5 seconds a page */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (ft_world(s)) {
		ftWw[0] = ftWw[1] = 0; /* (a battle's turn order isn't the next one's) */
		ftTurnRec = 0, ftTurnN = 0;
		/* no checkerboard yet (FT-14): taken from the Party screen; the
		 * Laws aren't drawn until it is (the logo or the last picture
		 * stays), three tries at most, then on dark grey */
		if (!ftCheckerOk && ftPartyTries < 3) {
			if (ft_party_checker(s)) ++ftPartyTries;
			if (emu_cancelled(s)) return "called off";
			if (!emu_state_load(s, state)) return "state load failed";
			emu_frame(s, 0);
			if (!ftCheckerOk && ftPartyTries < 3) return "no checkerboard yet";
		}
		return ft_world_laws(s, out, w, h);
	}
	ftLawsAt = 0; /* (a battle: opened again on the world map next time) */
	/* each turn's start (FT-13): between two turns the game has no active
	 * unit for a few frames; the turn order is taken again in the next of
	 * your units' turns, whatever's under the cursor */
	if (ft_virt(s, FT_V_BATTLE)) {
		uint32_t rec = emu_read32(s, FT_JP30(s, FT_ACTIVE));
		/* (between two turns, or in a scene once the battle's won (no
		 * unit's turn either): nothing taken, the last picture or the logo
		 * stays) */
		if (rec >> 24 != 0x02) {
			ftTurnRec = 0;
			return "between turns";
		}
		/* (the same unit again, its second turn in a row: the other units'
		 * counters have moved on) */
		uint32_t sig = ft_turn_sig(s, rec);
		if (rec != ftTurnRec || sig != ftTurnSig) ftTurnRec = rec, ftTurnSig = sig, ftTurnTaken = false, ++ftTurnN;
	}
	/* not your turn (FT-13): the turn order and the Laws as last taken */
	if (ft_virt(s, FT_V_THEIRS)) {
		if (!ww[0] && !ww[1]) return "not your turn";
		*nOut = 1;
		ft_draw_turn(out[0], w, h);
		return NULL;
	}
	if (!ft_virt(s, FT_V_IDLE)) return "not on the battle map";
	/* taken again when the cursor moves, or every 4th picture (the units
	 * act, the turn order turns) */
	uint32_t k = emu_read32(s, ft_cursor(s)) ^ (uint32_t) emu_read16(s, 0x04000008) << 16;
	/* (and what's open: A on the judge brings up the active unit's menu
	 * with the cursor where it was; that's when its Status shows) */
	k = (k ^ emu_read8(s, FT_JP30(s, FT_UI))) * 16777619u;
	bool again = k != ftKey || ++ftAge >= 4 || (!ftPages && !ww[0]) || !ftTurnTaken;
	BIG2(uint32_t, np, 2, GBA_W * GBA_H);
	BIG2(uint32_t, nw, 2, GBA_W * GBA_H);
	BIG2(uint32_t, nw3, 2, GBA_W * GBA_H);
	BIG2(uint32_t, scratch, 2, GBA_W * GBA_H);
	if (!np || !nw || !nw3 || !scratch) return "out of memory"; /* (no memory for them: issue #140) */
	void* tmp = malloc(emu_state_size(s));
	if (!tmp) return "out of memory";
	if (again) {
		/* a unit under the cursor: its Status (FT-8); else the turn order
		 * and the Laws (FT-9, FT-12); kept only if the capture wasn't
		 * called off on the way (the cursor moved on) */
		bool st = ft_status(s, state, np), ok[2] = { false, false };
		int a[2] = { 0 }, b[2] = { 0 };
		/* (your unit's turn just begun: the turn order too, beside its
		 * Status; kept for the enemy's turns, not shown now) */
		bool turn = st && !ftTurnTaken && !emu_cancelled(s);
		for (int i = 0; (!st || turn) && i < 2; ++i) {
			ok[i] = i == 0 ? ft_list(s, state, tmp, nw[i], nw3[i], &a[i], &b[i]) : ft_system(s, state, tmp, 2, nw[i], nw3[i], &a[i], &b[i]);
		}
		/* (no checkerboard yet: the first unit's Status, once, by A on the
		 * list's first: FT-9) */
		if (!st && !ftCheckerOk && !emu_cancelled(s) && emu_state_load(s, state)) {
			emu_frame(s, 0);
			if (ft_back(s)) {
				aw_tap(s, K_L, 1);
				aw_run(s, 0, 40);
				aw_tap(s, K_A, 1);
				aw_run(s, 0, 30);
				void* at = malloc(emu_state_size(s));
				if (at && emu_state_save(s, at)) ft_status(s, at, scratch);
				free(at);
			}
		}
		if (emu_cancelled(s)) {
			free(tmp);
			return "called off";
		}
		/* (neither a Status nor the turn order opened, as while a unit
		 * picks what to hit: the last picture stays, FT-13) */
		if (!st && !ok[0]) {
			ftKey = k, ftAge = 0;
			free(tmp);
			return "nothing opened";
		}
		if (st) memcpy(ftPage, np, 2 * PICTURE_BYTES), ftPages = 2;
		else ftPages = 0;
		if (!st || turn) {
			if (ok[0] && !ftTurnTaken && getenv("GBADS_DEBUG")) fprintf(stderr, "ft turn %u (unit %04x): turn order taken\n", ftTurnN, (unsigned) (ftTurnRec & 0xFFFF));
			if (ok[0]) ftTurnTaken = true;
			for (int i = 0; i < 2; ++i) {
				if (ok[i]) memcpy(win[i], nw[i], (size_t) a[i] * b[i] * 4), memcpy(win3[i], nw3[i], (size_t) a[i] * b[i] * 4), ww[i] = a[i], wh[i] = b[i];
			}
		}
		ftKey = k, ftAge = 0;
	}
	free(tmp);
	if (!ftPages && !ww[0] && !ww[1]) return "nothing opened";
	*nOut = ftPages && max >= 2 ? 2 : 1;
	for (int n = 0; n < *nOut; ++n) {
		uint32_t* o = out[n];
		for (int i = 0; i < w * h; ++i) o[i] = SCREEN_GREY;
		if (ftPages) {
			ft_put(o, w, h, ftPage[n], GBA_W, GBA_H, (w - GBA_W) / 2, (h - GBA_H) / 2);
			continue;
		}
		ft_draw_turn(o, w, h);
	}
	return NULL;
}

/* ----------------------------------------------------------- Fire Emblem
 *
 * The second screen: with the cursor free on a unit, its status screen
 * (brought up on the shadow core: fe_compose); otherwise the game's logo
 * (hud.logoUnder, hud.logoAlways). Nothing leaves the game screen. (Until
 * v1.3.2's later test builds the windows, menus, conversations and
 * banners moved to the second screen, with the minimap: see git history,
 * fe_find_pieces.) (Each release's addresses: FeRegion.)
 *
 * What the game is doing comes from its processes (the engine's "procs":
 * 64 slots of 0x6C bytes from FE_PROCS, each starting with its script's
 * start and current position), found by script wherever they are. */
/* Each release's addresses (USA; Europe, both En/Es/It and En/Fr/De: the
 * same RAM, their own ROM; Japan: both moved), found by matching the code
 * and the process scripts that use the USA ones. fe_r is the running
 * game's (fe_region: the main and the shadow core run the same game). */
typedef struct {
	char game, region; /* the game code's third and last letters (AE7E: '7', 'E'; The Sacred Stones, BE8E: '8', 'E') */
	uint32_t chapter; /* the chapter's data: 0 off the map (its play time) */
	uint32_t procs; /* the process slots */
	uint32_t cursor; /* the map cursor's x, y (16 bits each) */
	uint32_t units; /* every unit's data (0x48 bytes each) */
	uint32_t phase, event, battle, banner, status, status2; /* process scripts (Europe: a status screen per language) */
	/* the player phase's positions: the minimap and map menu, the cursor
	 * free, a unit's menu, a fight */
	uint16_t atMini, atIdle, atMenu, atFight;
	/* a unit's x, y bytes in its data, and how many units there are (Fire
	 * Emblem: Fuuin no Tsurugi's units keep them 2 bytes earlier, and it
	 * has fewer) */
	uint8_t unitXY, nUnits;
} FeRegion;
#define FE7_AT .atMini = 0x50, .atIdle = 0x70, .atMenu = 0xD0, .atFight = 0xF0, .unitXY = 0x10, .nUnits = 144
#define FE8_AT .atMini = 0x60, .atIdle = 0x80, .atMenu = 0xE8, .atFight = 0x108, .unitXY = 0x10, .nUnits = 144
/* (Fuuin no Tsurugi: its player phase script from the fireemblem6j
 * decompilation, ProcScr_PlayerPhase; the map menu opens from the cursor
 * free, so atMini is the idle loop's label, unused) */
#define FE6_AT .atMini = 0x50, .atIdle = 0x70, .atMenu = 0xC8, .atFight = 0xE8, .unitXY = 0x0E, .nUnits = 62 + 50 + 20 + 5
static const FeRegion feRegions[] = {
	{ '7', 'E', 0x0202BBF8, 0x02024E28, 0x0202BBCC, 0x0202BD50, 0x08B93374, 0x08B90D88, 0x08B9A99C, 0x08B937AC, 0x08CC1F5C, 0, FE7_AT },
	{ '7', 'Y', 0x0202BBF8, 0x02024E28, 0x0202BBCC, 0x0202BD50, 0x08C57730, 0x08C54ECC, 0x08C5ECE8, 0x08C57B8C, 0x08D88F1C, 0x08DC195C, FE7_AT },
	{ '7', 'X', 0x0202BBF8, 0x02024E28, 0x0202BBCC, 0x0202BD50, 0x08C8EBA0, 0x08C8C33C, 0x08C96158, 0x08C8EFFC, 0x08DC195C, 0, FE7_AT },
	{ '7', 'J', 0x0202BBF4, 0x02024E20, 0x0202BBC8, 0x0202BD4C, 0x08C02630, 0x08BFFF78, 0x08C09CE8, 0x08C02A68, 0x08D8A520, 0, FE7_AT },
	/* Fire Emblem: The Sacred Stones (the same engine; its RAM mapped
	 * from Fire Emblem's by tools/romxref.py, its process scripts found
	 * running in the owner's states and a new game played through: the
	 * player phase by its code, the banner by its commands, the event
	 * engine with the text boxes, the battle scene in a fight, the
	 * status with R) */
	{ '8', 'E', 0x0202BCF0, 0x02024E68, 0x0202BCC4, 0x0202BE4C, 0x0859AAD8, 0x08591AC0, 0x085B9358, 0x0859AF80, 0x08A009D8, 0, FE8_AT },
	/* (Europe: the USA's RAM; Japan: 4 bytes lower but the process slots.
	 * Their scripts found by the USA ones' commands) */
	{ '8', 'P', 0x0202BCF0, 0x02024E68, 0x0202BCC4, 0x0202BE4C, 0x087ABDB8, 0x087A2ADC, 0x087DBBCC, 0x087AC29C, 0x08A8EE00, 0, FE8_AT },
	{ '8', 'J', 0x0202BCEC, 0x02024E68, 0x0202BCC0, 0x0202BE48, 0x085C2F58, 0x085B98A0, 0x085E3538, 0x085C3400, 0x08A72A90, 0, FE8_AT },
	/* Fire Emblem: Fuuin no Tsurugi (Japan only; AFEJ: 'E', 'J'): its RAM
	 * mapped from Rekka no Ken's by tools/romxref.py (gPlaySt, the units)
	 * and the process slots by their free list; its scripts by matching
	 * the fireemblem6j decompilation's (ProcScr_PlayerPhase, ProcScr_Event,
	 * ProcScr_EkrBattle, ProcScr_PhaseIntro, ProcScr_StatScreen). The fan
	 * translation (FE6 Localization) keeps all of them. */
	{ 'E', 'J', 0x0202AA48, 0x02023CC4, 0x0202AA1C, 0x0202AB78, 0x085C56A8, 0x085C40A4, 0x085CB528, 0x085C5AA0, 0x08677680, 0, FE6_AT },
};
static const FeRegion* fe_r = &feRegions[0];
static void fe_region(Emu* e) {
	for (size_t i = 0; i < COUNT(feRegions); ++i) {
		if (e->gameCode[2] == feRegions[i].game && e->gameCode[3] == feRegions[i].region) fe_r = &feRegions[i];
	}
}
#define FE_CHAPTER (fe_r->chapter)
#define FE_TURN (fe_r->chapter + 0xF) /* whose turn: 0 yours, 0x40 other, 0x80 the enemy's */
#define FE_PROCS (fe_r->procs)
#define FE_CURSOR (fe_r->cursor)
#define FE_P_PHASE (fe_r->phase) /* the player phase */
/* (its positions: each game's) */
#define FE_AT_MINI (fe_r->atMini)   /* the minimap (and the map menu) */
#define FE_AT_IDLE (fe_r->atIdle)   /* the cursor free */
#define FE_AT_MENU (fe_r->atMenu)   /* a unit's menu: Attack, Wait... */
#define FE_AT_FIGHT (fe_r->atFight) /* a fight */
#define FE_IDLE (FE_P_PHASE + FE_AT_IDLE)
#define FE_MINI (FE_P_PHASE + FE_AT_MINI)
#define FE_FIGHT (FE_P_PHASE + FE_AT_FIGHT)
#define FE_MENU (FE_P_PHASE + FE_AT_MENU)
#define FE_P_EVENT (fe_r->event)   /* the event engine: a conversation, the tutorial */
#define FE_P_BATTLE (fe_r->battle) /* a fight's battle scene (any army's turn) */
#define FE_P_BANNER (fe_r->banner) /* ENEMY PHASE / PLAYER PHASE across the map */
/* virtual addresses (fe_virt) */
#define FE_V_PHASE 0xF0000001 /* the player phase's position (FE_AT_*) + 1, 0 if it isn't running */
#define FE_V_HUD 0xF0000002   /* what goes to the second screen: FE_HUD_* */
#define FE_V_FREE 0xF0000003  /* 1 while the cursor's free (no unit selected, no menu) */
#define FE_V_OFFMAP 0xF0000004 /* 1 off the battle map: the title, a story scene */
#define FE_V_CHAPTER 0xF0000005 /* FE_CHAPTER's word */
#define FE_V_TURN 0xF0000006   /* FE_TURN's byte */
#define FE_V_CURSOR 0xF0000007 /* the cursor's x, y */
#define FE_V_FIGHT 0xF0000008  /* 1 in a fight (the player phase at FE_AT_FIGHT) */
#define FE_IN_CHAPTER { FE_V_CHAPTER, 0xFFFFFFFF, 1, 4, true, 0xFFFFFFFF, true }
enum { FE_HUD_NONE, FE_HUD_IDLE, FE_HUD_TALK, FE_HUD_MENU, FE_HUD_BANNER = 5 };

/* The current position of the process running `start`, 0 if none is. */
static uint32_t fe_proc(Emu* e, uint32_t start) {
	for (int i = 0; i < 64; ++i) {
		uint32_t a = FE_PROCS + i * 0x6C;
		if (emu_read32(e, a) == start) return emu_read32(e, a + 4);
	}
	return 0;
}

/* A talking portrait on screen: sprites in palettes 6-7, tiles from 640
 * (on the map: a slot from 640 and one from 768), or palette 3, tiles 64-159 (before and after a fight). */
static bool fe_portrait(Emu* e) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a2 = emu_read16(e, 0x07000004 + i * 8);
		if ((a0 & 0x0300) == 0x0200 || ((a0 & 0xFF) >= 160 && (a0 & 0xFF) < 192)) continue;
		if ((a2 & 0x3FF) >= 640 && (a2 >> 12 == 6 || a2 >> 12 == 7)) return true;
		/* (in a fight's battle scene: palette 3, tiles 64-159) */
		if ((a2 & 0x3FF) >= 64 && (a2 & 0x3FF) < 160 && a2 >> 12 == 3) return true;
	}
	return false;
}

/* Units on the map on screen: sprites in palettes 12-15. A story scene
 * (a picture behind the talk, or black: before and after the battle) has
 * none; the battle map nearly always does. */
static bool fe_units_shown(Emu* e) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a2 = emu_read16(e, 0x07000004 + i * 8);
		if ((a0 & 0x0300) == 0x0200 || ((a0 & 0xFF) >= 160 && (a0 & 0xFF) < 240)) continue;
		if (a2 >> 12 >= 12) return true;
	}
	return false;
}

/* Off the battle map: the title and menus (no chapter), or an event with
 * no units on screen, outside a fight. */
static bool fe_off_map(Emu* e) {
	if (!emu_read32(e, FE_CHAPTER)) return true;
	return fe_proc(e, FE_P_EVENT) && fe_proc(e, FE_P_PHASE) != FE_FIGHT && !fe_proc(e, FE_P_BATTLE) && !fe_units_shown(e);
}

/* The tutorial's boxes and a unit's own small speech bubbles (no
 * portrait: those stay on the map, by the unit) are the same sprites in
 * palette 5: the tutorial's are parchment yellow (its 5th colour has
 * little blue), the bubbles white. */
static bool fe_tutorial_box(Emu* e) {
	uint16_t c = emu_read16(e, 0x05000200 + 5 * 32 + 4 * 2);
	return ((c >> 10) & 31) + 6 < ((c >> 5) & 31);
}

static uint32_t fe_virt(Emu* e, uint32_t addr) {
	fe_region(e);
	switch (addr) {
	case FE_V_PHASE: {
		uint32_t at = fe_proc(e, FE_P_PHASE);
		return at ? at - FE_P_PHASE + 1 : 0;
	}
	case FE_V_CHAPTER: return emu_read32(e, FE_CHAPTER);
	case FE_V_TURN: return emu_read8(e, FE_TURN);
	case FE_V_CURSOR: return emu_read32(e, FE_CURSOR);
	case FE_V_FIGHT: return fe_proc(e, FE_P_PHASE) == FE_FIGHT;
	case FE_V_FREE: return fe_proc(e, FE_P_PHASE) == FE_IDLE;
	case FE_V_OFFMAP: return fe_off_map(e);
	case FE_V_HUD: {
		if (fe_proc(e, FE_P_BANNER)) return FE_HUD_BANNER;
		uint32_t ph = fe_proc(e, FE_P_PHASE);
		/* (a story scene's talk stays on the game screen) */
		if (fe_proc(e, FE_P_EVENT) && (!ph || fe_portrait(e) || fe_tutorial_box(e))) return fe_off_map(e) ? FE_HUD_NONE : FE_HUD_TALK;
		if (ph == FE_IDLE) return FE_HUD_IDLE;
		if (ph == FE_MENU) return FE_HUD_MENU;
		return FE_HUD_NONE;
	}
	}
	return 0;
}

/* The map pictures (FE-3): with the cursor free on a unit, that unit's
 * status screen (R) as the game draws it, filling the picture, one for
 * each of its three pages (shown in turn, 5 seconds each); otherwise
 * (no unit there, or a unit selected: its commands take the place) a
 * picture of nothing but the background, which hud.logoUnder fills with
 * the logo (FE-1). The status is opened once the cursor is free (B out of
 * whatever's open first), on this copy of the game. */
#define FE_CHAPTER_NO (FE_CHAPTER + 0xE)
#define FE_P_STATUS (fe_r->status) /* a unit's status screen */
#define FE_PAGES 3
#define FE_UNITS (fe_r->units)
#define FE_UNITS_LEN (0x48 * fe_r->nUnits)
/* the status pages as last taken (FE-3): the units', cursor's and
 * chapter's key they were taken for (0: none), how many, and the chapter */
static uint32_t fePageKey;
static int fePageN, feLastChapter = -1;

static const char* fe_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	BIG2(uint32_t, page, FE_PAGES, GBA_W * GBA_H);
	BIG2(uint32_t, fresh, FE_PAGES, GBA_W * GBA_H);
	if (!page || !fresh) return "out of memory"; /* (no memory for it: issue #140) */
	int max = *nOut;
	fe_region(s);
	*nOut = 1;
	*step = 300; /* 5 seconds a page */
	int pages = 0;
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int chapter = emu_read8(s, FE_CHAPTER_NO);
	/* a unit selected (or its menu): no status (its commands take the place) */
	bool cursorFree = fe_proc(s, FE_P_PHASE) == FE_IDLE;
	if (chapter != feLastChapter) feLastChapter = chapter, fePageKey = 0, fePageN = 0;
	if (cursorFree) {
		/* the status of the unit under the cursor, if there's one: taken
		 * again only when the cursor or a unit changes (so it doesn't move
		 * between pictures: a blink, a step) */
		uint32_t key = 2166136261u;
		for (uint32_t a = FE_UNITS; a < FE_UNITS + FE_UNITS_LEN; a += 4) key = (key ^ emu_read32(s, a)) * 16777619u;
		key = (key ^ emu_read32(s, FE_CURSOR)) * 16777619u;
		key = (key ^ (uint32_t) chapter) * 16777619u;
		if (key == fePageKey) {
			pages = fePageN;
		} else {
			/* (the cursor still gliding to its place takes no R: let it
			 * settle first) */
			aw_run(s, 0, 12);
			aw_tap(s, K_R, 1);
			aw_run(s, 0, 8);
			if (fe_proc(s, FE_P_STATUS) || (fe_r->status2 && fe_proc(s, fe_r->status2))) {
				aw_run(s, 0, 40); /* (past its fade-in, which rewrites the palette) */
				for (; pages < FE_PAGES && pages < max; ++pages) {
					if (pages) {
						aw_tap(s, K_RIGHT, 1);
						aw_run(s, 0, 24);
					}
					memcpy(fresh[pages], emu_fb(s), sizeof(fresh[pages]));
				}
			}
			/* kept for this cursor and these units only when R opened a
			 * status, or there's no unit under the cursor: a status that
			 * didn't open for a moment (the cursor still moving) is tried
			 * again at the next picture */
			bool unit = false;
			uint32_t cur = emu_read32(s, FE_CURSOR);
			for (uint32_t a = FE_UNITS; a < FE_UNITS + FE_UNITS_LEN && !unit; a += 0x48) {
				unit = emu_read8(s, a + 3) == 8 && emu_read8(s, a + fe_r->unitXY) == (cur & 0xFF) && emu_read8(s, a + fe_r->unitXY + 1) == ((cur >> 16) & 0xFF);
			}
			if (emu_cancelled(s)) return "called off";
			memcpy(page, fresh, sizeof(page[0]) * (size_t) pages);
			fePageKey = pages || !unit ? key : 0, fePageN = pages;
		}
	}
	*nOut = pages ? pages : 1;
	for (int k = 0; k < *nOut; ++k) {
		uint32_t* o = out[k];
		for (int i = 0; i < w * h; ++i) o[i] = MAP_BG_NAVY; /* (the logo goes there) */
		for (int y = 0; pages && y < GBA_H && y < h; ++y) {
			for (int x = 0; x < GBA_W && x < w; ++x) o[y * w + x] = page[k][y * GBA_W + x] | 0xFF000000;
		}
	}
	return NULL;
}

/* ---------------------------------------------------------- Sword of Mana
 *
 * The second screen: the Status screen (START's ring > Status > Status),
 * opened on the shadow core from the live state at every capture, so it's
 * up to date without the player opening it, at the game screen's size. The open ring's items are a
 * list of 8-byte entries from som_ring - 0x64 (the item first: in the main
 * ring 1 Items, 2 Weapons, 5 Spirits, 8 Status, as far as the story has
 * them; in Status's own, 1 Status, 2 NPC Setting...), their number at
 * - 0x0C and the one turned to at the ring address itself, each ring
 * starting where it was left. (Each release's address: SomRegion.) */
#define SOM_MAIN_STATUS 8
#define SOM_SUB_STATUS 1
typedef struct {
	char region;
	uint32_t ring;
	/* the title's lettering, where it doesn't shimmer (and isn't the
	 * clouds drifting behind it): 7 of them on the title screen */
	Probe title[8];
} SomRegion;
#define SOM_TITLE_EN { { 6, 83, 0xFFFFFF }, { 55, 75, 0xFFF7EF }, { 83, 76, 0xFFFFFF }, { 143, 66, 0xFFFFFF }, \
	                   { 159, 68, 0xF7DED6 }, { 184, 68, 0xFFF7EF }, { 37, 68, 0x737BD6 }, { 234, 93, 0x427BD6 } }
static const SomRegion somRegions[] = {
	{ 'E', 0x02013EC4, SOM_TITLE_EN },
	{ 'Y', 0x02013ED4, SOM_TITLE_EN },
	{ 'J', 0x02013EC4, { { 54, 67, 0xFFBD6B }, { 79, 82, 0xF7DED6 }, { 171, 91, 0xF79C31 }, { 200, 63, 0xBDCEDE },
	                     { 112, 77, 0xFFFFFF }, { 137, 56, 0xFFFFFF }, { 34, 57, 0xF7DED6 }, { 222, 52, 0xFFFFFF } } },
};
static const SomRegion* som_r(Emu* e) {
	for (size_t i = 0; i < COUNT(somRegions); ++i) {
		if (e->gameCode[3] == somRegions[i].region) return &somRegions[i];
	}
	return &somRegions[0];
}
#define som_ring(e) (som_r(e)->ring)
#define SOM_V_TITLE 0xF0000001 /* 1 on the title screen */

/* a probe's colour within `tol` of c (each channel) */
static bool probe_hit(uint32_t c, const Probe* p, int tol) {
	int d[3] = { (int) (c & 0xFF) - (int) (p->rgb >> 16), (int) ((c >> 8) & 0xFF) - (int) ((p->rgb >> 8) & 0xFF),
	             (int) ((c >> 16) & 0xFF) - (int) (p->rgb & 0xFF) };
	return abs(d[0]) <= tol && abs(d[1]) <= tol && abs(d[2]) <= tol;
}
/* at least `need` of the n probes within `tol` of their colour in a GBA-sized
 * picture (px_probes) or the emulator's frame (som_probes, a pixel at a time:
 * emu_pixel) */
static bool px_probes(const uint32_t* px, const Probe* p, int n, int need, int tol) {
	int hit = 0;
	for (int i = 0; i < n; ++i) hit += probe_hit(px[p[i].y * GBA_W + p[i].x], &p[i], tol);
	return hit >= need;
}
static bool som_probes(Emu* e, const Probe* p, int n, int need, int tol) {
	int hit = 0;
	for (int i = 0; i < n; ++i) hit += probe_hit(emu_pixel(e, p[i].x, p[i].y), &p[i], tol);
	return hit >= need;
}

/* the Status screen's panels and stat icons (not the portrait) */
static const Probe somStatus[7] = { { 90, 10, 0x945229 }, { 68, 111, 0xFF3100 }, { 115, 123, 0xFF3100 }, { 150, 46, 0x945229 },
                                    { 150, 148, 0x945229 }, { 197, 120, 0x945229 }, { 121, 148, 0x945229 } };
static uint32_t som_virt(Emu* e, uint32_t addr) {
	return addr == SOM_V_TITLE && som_probes(e, som_r(e)->title, 8, 7, 8);
}

/* Turns the open ring to item `item` (RIGHT, a step at a time; the first
 * steps may come while it's still opening). */
static bool som_turn(Emu* s, int item) {
	uint32_t ring = som_ring(s);
	for (int i = 0; i < 8; ++i) {
		int at = emu_read8(s, ring), n = emu_read8(s, ring - 0x0C);
		if (n > 0 && n <= 8 && at < n && emu_read16(s, ring - 0x64 + 8 * at) == item) {
			aw_run(s, 0, 20);
			return true;
		}
		aw_run(s, K_RIGHT, 2);
		aw_run(s, 0, 22);
	}
	return false;
}

static bool som_status_up(Emu* s) {
	return som_probes(s, somStatus, 7, 6, 8);
}

static const char* som_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	aw_run(s, K_START, 2);
	aw_run(s, 0, 40);
	if (!som_turn(s, SOM_MAIN_STATUS)) return "the ring did not open";
	aw_run(s, K_A, 2);
	aw_run(s, 0, 40);
	if (!som_turn(s, SOM_SUB_STATUS)) return "the Status ring did not open";
	/* (the Status ring takes presses once it's done opening: A again if
	 * the first came too early) */
	aw_run(s, 0, 30);
	bool up = false;
	for (int tries = 0; tries < 3 && !up; ++tries) {
		aw_run(s, K_A, 2);
		up = aw_settle(s, som_status_up, 90);
	}
	if (!up) return "the Status screen did not open";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}

/* ---------------------------------------------------------- Dragon Ball Z: The Legacy of Goku
 *
 * The second screen (DBZ-2): the pause menu (START), opened on the shadow
 * core from the live state at every capture, with its list of options left
 * out (the panel drawn again from its layers alone: BG2's panel over BG3's
 * picture, without BG1's text or the cursor sprite). In that empty panel
 * goes the game's top-left HUD, live (hud: the HP / Ki bars, or SELECT's /
 * flying's counter, DBZ-3 and DBZ-4).
 */
#define DBZ_FIELD_DISP 0x1F40
#define DBZ_PAUSE_DISP 0x1F00
#define DBZ_PAUSE_BG0 0x1C0F
#define DBZ_COUNTER 0x0200384C /* bit 0x08: the counter at the top left, not the bars */
/* the options panel's inside */
#define DBZ_PANEL_X0 11
#define DBZ_PANEL_Y0 84
#define DBZ_PANEL_X1 147
#define DBZ_PANEL_Y1 147
static bool dbz_pause_up(Emu* s) {
	return emu_io16(s, 0x00) == DBZ_PAUSE_DISP && emu_io16(s, 0x08) == DBZ_PAUSE_BG0;
}
static const char* dbz_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	uint8_t* st = scratch_state(s, SCRATCH_DBZ);
	if (!st) return "no memory";
	if (!emu_state_load(s, state)) return "state load failed";
	if (emu_io16(s, 0x00) != DBZ_FIELD_DISP) return "not walking about";
	/* the pause menu, once it's settled */
	emu_frame(s, 0);
	aw_run(s, K_START, 3);
	if (!aw_settle(s, dbz_pause_up, 90)) return "the pause menu did not open";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	/* the options panel again without its text and cursor */
	if (!emu_state_save(s, st)) return "state save failed";
	emu_layers(s, 0x0C);
	emu_state_load(s, st);
	emu_frame(s, 0);
	for (int y = DBZ_PANEL_Y0; y <= DBZ_PANEL_Y1 && y < h; ++y)
		for (int x = DBZ_PANEL_X0; x <= DBZ_PANEL_X1 && x < w; ++x) out[y * w + x] = emu_fb(s)[y * GBA_W + x];
	emu_layers(s, 0x1F);
	emu_state_load(s, st);
	return NULL;
}

/* ---------------------------------------------------------- Dragon Ball Z: The Legacy of Goku II
 *
 * The second screen (DBZ2-2): the Scouter's map of the area (R), opened on
 * the shadow core from the live state at every capture, once it has faded
 * in (BLDALPHA up to 16), without its four scroll arrows. Where R opens
 * nothing (before the Scouter), the pause menu's Status page (START,
 * DBZ2-3). An attack under way takes no R, so R is tried a few times
 * before giving up on the map.
 */
#define DBZ2_FIELD_DISP 0x1F40
#define DBZ2_MAP_DISP 0x1D40
#define DBZ2_PAUSE_DISP 0x0E00
static const SpriteRule dbz2Arrows[4] = {
	{ 2, 70, 6, 74, 0, 1023, 0, 1u << 0, 0, 1u << 8 },     /* left (8x16) */
	{ 226, 70, 230, 74, 0, 1023, 0, 1u << 0, 0, 1u << 8 }, /* right */
	{ 110, 2, 114, 6, 0, 1023, 0, 1u << 0, 0, 1u << 4 },   /* top (16x8) */
	{ 110, 146, 114, 150, 0, 1023, 0, 1u << 0, 0, 1u << 4 }, /* bottom */
};
/* the pause menu, faded in (BLDALPHA up to 16, as the map) */
/* DBZ2-8: the button prompts that don't apply on the second screen. The
 * map's L and R (the scouter frame's top corners, BG0): their greys and
 * the black outline round them (within 2 pixels) painted the frame's own
 * dark green, its bright lines left as they are */
#define DBZ2_FRAME_BG 0x004218 /* (24, 66, 0) as mGBA's XBGR */
static bool dbz2_grey(uint32_t c) {
	int r = c & 0xFF, g = (c >> 8) & 0xFF, b = (c >> 16) & 0xFF;
	return (r == g && g == b && r > 40) || (r > 150 && g > 150 && b > 150); /* (and its highlights) */
}
static bool dbz2_black(uint32_t c) {
	return (c & 0xF8F8F8) == 0;
}
static void dbz2_map_prompts(uint32_t* out, int w, int h) {
	static const int box[2][4] = { { 0, 0, 31, 25 }, { 208, 0, 239, 25 } };
	static uint8_t mask[26][32];
	for (int k = 0; k < 2; ++k) {
		const int* b = box[k];
		memset(mask, 0, sizeof(mask));
		for (int y = b[1]; y <= b[3] && y < h; ++y)
			for (int x = b[0]; x <= b[2] && x < w; ++x) mask[y - b[1]][x - b[0]] = dbz2_grey(out[y * w + x]);
		for (int y = b[1]; y <= b[3] && y < h; ++y) {
			for (int x = b[0]; x <= b[2] && x < w; ++x) {
				uint32_t* c = &out[y * w + x];
				bool nearby = false;
				for (int dy = -2; dy <= 2 && !nearby; ++dy)
					for (int dx = -2; dx <= 2 && !nearby; ++dx) {
						int yy = y + dy - b[1], xx = x + dx - b[0];
						nearby = yy >= 0 && yy < 26 && xx >= 0 && xx < 32 && mask[yy][xx] == 1;
					}
				if (mask[y - b[1]][x - b[0]] || (nearby && dbz2_black(*c))) *c = (*c & 0xFF000000) | DBZ2_FRAME_BG;
			}
		}
	}
}
/* The Status page's: its corner arrows (BG1) from the page drawn without
 * BG1; L JOURNAL and ITEMS R (BG1, BG2) below the orange tab line from the
 * stars alone (BG3); the panel's UP and DOWN arrows (BG2) its own blue */
#define DBZ2_PANEL 0xDEB56B /* (107, 181, 222) */
static bool dbz2_line(uint32_t c) {
	int r = c & 0xFF, g = (c >> 8) & 0xFF, b = (c >> 16) & 0xFF;
	return r > 150 && g > 60 && b < 100; /* (orange, yellow) */
}
static const char* dbz2_status_prompts(Emu* s, uint32_t* out, int w, int h) {
	BIG(uint32_t, noBg1, GBA_W * GBA_H);
	if (!noBg1) return "out of memory"; /* (no memory for it: issue #140) */
	uint8_t* st = scratch_state(s, SCRATCH_DBZ2);
	if (!st) return "no memory";
	if (!emu_state_save(s, st)) return "state save failed";
	emu_layers(s, 0x0C);
	emu_state_load(s, st);
	emu_frame(s, 0);
	memcpy(noBg1, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	emu_layers(s, 0x08);
	emu_state_load(s, st);
	emu_frame(s, 0);
	/* the corner arrows */
	static const int arrows[2][4] = { { 4, 0, 27, 28 }, { 212, 0, 235, 28 } };
	for (int k = 0; k < 2; ++k)
		for (int y = arrows[k][1]; y <= arrows[k][3] && y < h; ++y)
			for (int x = arrows[k][0]; x <= arrows[k][2] && x < w; ++x) out[y * w + x] = noBg1[y * GBA_W + x];
	/* the tabs either side of STATUS: below the line, column by column */
	static const int tabs[2][2] = { { 0, 82 }, { 160, 239 } };
	for (int k = 0; k < 2; ++k) {
		for (int x = tabs[k][0]; x <= tabs[k][1] && x < w; ++x) {
			int cut = 140;
			for (int y = 124; y < GBA_H && y < h; ++y)
				if (dbz2_line(out[y * w + x])) cut = y + 2; /* (its dark edge below) */
			for (int y = cut; y < GBA_H && y < h; ++y) out[y * w + x] = emu_fb(s)[y * GBA_W + x];
			/* (the icons' tops, over the line's ends: their greys) */
			for (int y = 124; y < cut && y < h; ++y)
				if (dbz2_grey(out[y * w + x])) out[y * w + x] = emu_fb(s)[y * GBA_W + x];
		}
	}
	/* the orange line where the L and R icons covered it: its four rows
	 * (orange, yellow, orange, dark edge) along the straight ends, copied
	 * from a clean column of the line beside them */
	static const int ends[2][3] = { { 0, 75, 40 }, { 165, 239, 200 } };
	for (int k = 0; k < 2; ++k)
		for (int y = 136; y <= 139 && y < h; ++y)
			for (int x = ends[k][0]; x <= ends[k][1] && x < w; ++x) out[y * w + x] = out[y * w + ends[k][2]];
	/* UP and DOWN */
	static const int ud[2][4] = { { 23, 35, 40, 53 }, { 23, 99, 40, 117 } };
	for (int k = 0; k < 2; ++k)
		for (int y = ud[k][1]; y <= ud[k][3] && y < h; ++y)
			for (int x = ud[k][0]; x <= ud[k][2] && x < w; ++x) out[y * w + x] = (out[y * w + x] & 0xFF000000) | DBZ2_PANEL;
	emu_layers(s, 0x1F);
	emu_state_load(s, st);
	return NULL;
}
static bool dbz2_pause_up(Emu* s) {
	return emu_io16(s, 0x00) == DBZ2_PAUSE_DISP && emu_io16(s, 0x52) == 0x0010;
}
static const char* dbz2_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	if (emu_io16(s, 0x00) != DBZ2_FIELD_DISP) return "not walking about";
	/* the map: R (three tries), then its fade-in */
	bool map = false;
	for (int t = 0; t < 3 && !map; ++t) {
		aw_run(s, K_R, 3);
		for (int f = 0; f < 40 && !map; ++f) {
			emu_frame_blind(s, 0);
			map = emu_io16(s, 0x00) == DBZ2_MAP_DISP;
		}
	}
	if (map) {
		int f = 0;
		while (f < 60 && emu_io16(s, 0x52) != 0x0010) emu_frame_blind(s, 0), ++f;
		if (emu_io16(s, 0x00) != DBZ2_MAP_DISP || emu_io16(s, 0x52) != 0x0010) return "the map did not settle";
		emu_hide_sprites(s, dbz2Arrows, 4);
		emu_frame(s, 0);
		emu_frame(s, 0);
		emu_hide_sprites(s, NULL, 0);
		if (emu_io16(s, 0x00) != DBZ2_MAP_DISP) return "the map went away";
	} else {
		/* no map: the Status page, from the live state again */
		if (!emu_state_load(s, state)) return "state load failed";
		emu_frame(s, 0);
		aw_run(s, K_START, 3);
		if (!aw_settle(s, dbz2_pause_up, 90)) return "neither the map nor the pause menu opened";
	}
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	/* without the prompts that don't apply here (DBZ2-8) */
	if (map) dbz2_map_prompts(out, w, h);
	else return dbz2_status_prompts(s, out, w, h);
	return NULL;
}

/* ---------------------------------------------------------- Dragon Ball Z: Buu's Fury
 *
 * The Legacy of Goku II's engine. The second screen (BF-2): the Scouter's
 * map of the area (SELECT here), opened on the shadow core from the live
 * state at every capture, once it has faded in (BLDALPHA up to 16), without
 * its four scroll arrows (the same sprites as The Legacy of Goku II's) and
 * its L and R letters (BF-7). The Scouter works from the start, so there's
 * nothing to fall back on: where SELECT opens nothing (a conversation, a
 * scene), the last picture stays (BF-4). An attack under way takes no
 * SELECT, so it's tried a few times.
 */
#define BF_FIELD_DISP 0x1F40
#define BF_MAP_DISP 0x1D40
#define BF_ZONE 0x0300197D /* 0 on the title and file menu, 0x32 flying */
#define BF_AREA 0x03001980 /* the area's map data */
/* BF-7: the frame's top corners, dark green letters on the plates' green */
#define BF_LETTER 0x004A00 /* (0, 74, 0) as mGBA's XBGR */
#define BF_PLATE 0x00A500  /* (0, 165, 0) */
static void bf_map_prompts(uint32_t* out, int w, int h) {
	static const int box[2][4] = { { 4, 3, 11, 11 }, { 228, 3, 235, 12 } };
	for (int k = 0; k < 2; ++k)
		for (int y = box[k][1]; y <= box[k][3] && y < h; ++y)
			for (int x = box[k][0]; x <= box[k][2] && x < w; ++x) {
				uint32_t* c = &out[y * w + x];
				if ((*c & 0xF8F8F8) == (BF_LETTER & 0xF8F8F8)) *c = (*c & 0xFF000000) | BF_PLATE;
			}
}
static const char* bf_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	if (emu_io16(s, 0x00) != BF_FIELD_DISP) return "not walking about";
	/* the map: SELECT (three tries), then its fade-in */
	bool map = false;
	for (int t = 0; t < 3 && !map; ++t) {
		aw_run(s, K_SELECT, 3);
		for (int f = 0; f < 40 && !map; ++f) {
			emu_frame_blind(s, 0);
			map = emu_io16(s, 0x00) == BF_MAP_DISP;
		}
	}
	if (!map) return "the map did not open";
	int f = 0;
	while (f < 60 && emu_io16(s, 0x52) != 0x0010) emu_frame_blind(s, 0), ++f;
	if (emu_io16(s, 0x00) != BF_MAP_DISP || emu_io16(s, 0x52) != 0x0010) return "the map did not settle";
	emu_hide_sprites(s, dbz2Arrows, 4);
	emu_frame(s, 0);
	emu_frame(s, 0);
	emu_hide_sprites(s, NULL, 0);
	if (emu_io16(s, 0x00) != BF_MAP_DISP) return "the map went away";
	/* no map here (a shop: the frame alone, all greens, no area or dot):
	 * the last map dimmed (BF-8, dimWhenUnavailable) */
	bool any = false;
	for (int i = 0; i < GBA_W * GBA_H && !any; ++i) {
		uint32_t c = emu_fb(s)[i];
		any = (c & 0xFF) > 100 || ((c >> 16) & 0xFF) > 100;
	}
	if (!any) return "map button did nothing";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	bf_map_prompts(out, w, h);
	return NULL;
}

/* ---------------------------------------------------------- Mario & Luigi: Superstar Saga
 *
 * The second screen (ML-2): the Bros. Info screen, opened on the shadow core
 * from the live state at every capture (SELECT's menu, its third icon, A),
 * on the page of the brother in front (it opens on Mario's; R turns to
 * Luigi's).
 *   ML_STATE, ML_MODE and the pairs after them: the game's screen and the
 *     stack of scenes it's in, written only as they change (by the game's
 *     scene code, the same on every map: walking about is set by the one
 *     room setup, 0x08022FCC, with constants). ML_PAGE: the top scene.
 *     (Until v1.4.11's test builds 0x02000C99: a DMA queue entry's transfer
 *     count, which held 1 walking about on the first maps and flickered 0 /
 *     1 on others, after a battle: the capture took the field for the menu
 *     and failed there)
 *   ML_CURSOR the menu's icon (0 Items, 1 Equipment, 2 Bros. Info); in
 *     Japan 0x20 higher (0x030040C9: with the USA's address the capture
 *     never reached Bros. Info there, and the logo stayed)
 */
#define ML_STATE 0x02000008 /* 8 walking about (its menus too), 3 a battle, 2 the title */
#define ML_MODE 0x02000009 /* with state 8: 21 walking about, 10 SELECT's menu opening, 26 the menus */
#define ML_PAGE 0x0200000D /* in the menus: 9 SELECT's menu, 12 Bros. Info (Mario's page), 14 Luigi's */
#define ML_WALKING 0x1508 /* ML_STATE and ML_MODE as a halfword, walking about */
/* ML_STATE and ML_MODE as a halfword in a battle (USA, Europe, Japan: set
 * at once from walking about, kept to the battle's end, results and
 * level-ups too). The mine cart minigame (Mysterious Mine Carts, Hoohoo
 * Mountain) is state 3 too but mode 0x1C (0x1C03): no battle boxes there,
 * the whole minigame on the game screen (ML-7, issue #51) */
#define ML_BATTLE 0x5A03
#define ML_CURSOR(e) (0x030040A9 + ((e)->gameCode[3] == 'J' ? 0x20 : 0))
#define ML_LEAD 0x02004F4C /* the brother in front: 0 Mario, 1 Luigi (START swaps) */
/* BG3's tile map entry inside the results' red EXP panel (row 7, column 9):
 * empty through a battle, set from the results' first frame (no battle box
 * reaches it). (Until v1.4.11's test builds 0x02036EB0, a word that was 0
 * in the first battles and a pointer in their results, but holds other
 * things in later ones: their boxes stayed on the game screen) */
#define ML_RESULTS 0x0600F9D2
/* BG3's tile map entries at the top right box's right edge (row 1,
 * column 29) and the bottom box's (row 18): palette 8 while a box is there */
#define ML_BOX_TOP 0x0600F87A
#define ML_BOX_BOTTOM 0x0600FC7A
enum { ML_OTHER, ML_FIELD, ML_MENU, ML_BROS };
static int ml_screen(Emu* s) {
	if (emu_read16(s, ML_STATE) == ML_WALKING) return ML_FIELD;
	if (emu_read8(s, ML_STATE) != 8 || emu_read8(s, ML_MODE) != 26) return ML_OTHER;
	int page = emu_read8(s, ML_PAGE);
	return page == 9 ? ML_MENU : page == 12 || page == 14 ? ML_BROS : ML_OTHER;
}
static bool ml_wait(Emu* s, int v, int max) {
	for (int f = 0; f < max; ++f) {
		emu_frame(s, 0);
		if (ml_screen(s) == v) return true;
	}
	return false;
}
/* runs frames until the picture has held (nearly) still for 8: the page's
 * opening and the brothers' turn pause for 2 or 3 frames at a time, and a
 * sparkle blinks (66 pixels) every 4 */
static bool ml_settle(Emu* s, int max) {
	BIG(uint32_t, prev, GBA_W * GBA_H);
	if (!prev) return false; /* (no memory for it: issue #140) */
	int still = 0;
	for (int f = 0; f < max; ++f) {
		emu_frame(s, 0);
		int d = 0;
		for (int i = 0; i < GBA_W * GBA_H && d <= 200; ++i) d += prev[i] != emu_fb(s)[i];
		still = f && d <= 200 ? still + 1 : 0;
		if (still >= 8) return true;
		memcpy(prev, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	return false;
}

/* Bros. Info's frame, the same on both brothers' pages (its leather edges,
 * the ring's rim, the plaid, the boxes): not the field or the menu */
static const Probe mlBrosInfo[8] = { { 10, 150, 0x6B8C73 }, { 4, 80, 0x633921 }, { 235, 80, 0x7B736B }, { 120, 157, 0xBDC6B5 },
                                     { 60, 5, 0x7B7B73 }, { 200, 4, 0x633921 }, { 20, 100, 0xEFEFE7 }, { 5, 5, 0x7B4231 } };
static bool ml_bros_info(Emu* s) {
	return som_probes(s, mlBrosInfo, 8, 7, 8);
}
static void ml_page(const uint32_t* fb, uint32_t* out, int w, int h) {
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &fb[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
}
/* Bros. Info's L and R prompts (ML-2): each a pink tab with its letter,
 * drawn into BG2's magnifying glass (tiles 0x170-0x173 on map row 9 and
 * 0x190-0x193 on row 10, columns 2-3 for L and 6-7 for R; not sprites, so
 * they can't be hidden alone). Only the tabs' pixels (their letters, faces,
 * shading and outlines) are replaced, from the owner's own repaint of the
 * glass (Nov 10, 2026, on the Equipment page, which shows more of it),
 * tidied: the lens's rim and its lighter outline closed round at the widths
 * the game draws them on the lower arc, the glass's edge going
 * on round under L, its thin dark outline drawn on to the glass's bottom
 * outline, what's behind outside it, tapering into the handle under R and
 * between the tabs' feet. The table is rows 72-87 from x 14:
 * a-e the glass's colours, as the page has them on its left edge, '.' what
 * lies behind BG2 there, '-' the game's own pixel kept (the portrait's
 * sprites are clear outside the lens). Not this layout: left as it is */
static const char mlGlass[16][53] = {
	"----------------------------------------------------",
	"----------------------------------------------------",
	"----eddd--------------------------------aaabddd-----",
	"----eedd--------------------------------abddddee----",
	"----eeee--------------------------------bdddeeee----",
	"----eeee---------------------------------ddeeeee----",
	"----ddee---------------------------------eeeeeee----",
	"---bddeeeee------------------------------eeeeeee----",
	"...aaddddeeeeeee--------------------eeeeeeeeeeee----",
	".....aaaddddeeee--------------------eeeeeeeeeeeee---",
	"........aaddddee--------------------eeeeeeeeeeeeee--",
	"..........aaaddd--------------------eeeeeeeeeeeeee--",
	".............aaddd------------------eeeeeeeeeeeeee--",
	"................aaddddd-------------eeeeeeeeeeeee---",
	"..................abb---------------eeeeeeeeeeee----",
	"...................a---------------b----------------"
};
static void ml_no_prompts(Emu* s, uint32_t* out, int w, int h) {
	if (w < 66 || h < 88) return;
	uint32_t map = 0x06000000 + ((emu_read16(s, 0x0400000C) >> 8) & 0x1F) * 0x800;
	static const uint16_t want9[4] = { 0x172, 0x173, 0x170, 0x171 }, want10[4] = { 0x192, 0x193, 0x190, 0x191 };
	static const int cols[4] = { 2, 3, 6, 7 };
	for (int i = 0; i < 4; ++i)
		if ((emu_read16(s, map + (9 * 32 + cols[i]) * 2) & 0x3FF) != want9[i] ||
		    (emu_read16(s, map + (10 * 32 + cols[i]) * 2) & 0x3FF) != want10[i])
			return;
	/* the page without BG2, the same frame on: BG2's whole map blank for a
	 * frame (tile 0 is empty), then back (emu_layers doesn't reach the
	 * app's renderer) */
	BIG(uint32_t, bare, GBA_W * GBA_H);
	if (!bare) return; /* (no memory for it: issue #140) */
	static uint16_t saved[32 * 32];
	for (int i = 0; i < 32 * 32; ++i) saved[i] = emu_read16(s, map + i * 2), emu_write16(s, map + i * 2, 0);
	emu_frame(s, 0);
	memcpy(bare, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int i = 0; i < 32 * 32; ++i) emu_write16(s, map + i * 2, saved[i]);
	/* the glass's colours, from its left edge (dark, -, highlight, light,
	 * medium; b a step in from row 52's) */
	const uint32_t glass[5] = { out[60 * w + 2], out[52 * w + 8], out[60 * w + 3], out[60 * w + 4], out[60 * w + 5] };
	for (int y = 72; y < 88; ++y)
		for (int x = 14; x < 66; ++x) {
			char c = mlGlass[y - 72][x - 14];
			if (c == '-') continue;
			uint32_t* o = &out[y * w + x];
			int i = y * GBA_W + x;
			*o = c == '.' ? bare[i] : glass[c - 'a'];
		}
}
static const char* ml_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	*nOut = 1;
	*step = 300;
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	/* the brother in front's page; the toggle's other view (GEN-14) is the other brother's */
	const bool luigi = (emu_read8(s, ML_LEAD) == 1) != mapcap_alt_view();
	int at = ml_screen(s);
	if (at == ML_FIELD) {
		aw_tap(s, K_SELECT, 1);
		/* (the menu's scene some 50 frames on, as the suitcase opens) */
		if (!ml_wait(s, ML_MENU, 90)) return "map button did nothing";
		at = ML_MENU;
	}
	if (at == ML_MENU) {
		aw_run(s, 0, 20); /* (past its opening: DOWN is taken 10 to 15 frames on) */
		for (int i = 0; i < 8 && emu_read8(s, ML_CURSOR(s)) != 2; ++i) {
			aw_tap(s, emu_read8(s, ML_CURSOR(s)) < 2 ? K_DOWN : K_UP, 1);
			aw_run(s, 0, 4);
		}
		if (emu_read8(s, ML_CURSOR(s)) != 2) return "Bros. Info not reached in the menu";
		aw_tap(s, K_A, 1);
		if (!ml_wait(s, ML_BROS, 90)) return "Bros. Info didn't open";
	} else if (at != ML_BROS) {
		return "not walking about";
	}
	if (!ml_settle(s, 150)) return "Bros. Info didn't settle";
	if (!ml_bros_info(s)) return "not Bros. Info";
	if (!luigi) {
		ml_page(emu_fb(s), out[0], w, h);
		ml_no_prompts(s, out[0], w, h);
		return NULL;
	}
	/* Luigi in front: R (the portrait turns round), until the page changes */
	BIG(uint32_t, first, GBA_W * GBA_H);
	if (!first) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(first, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int tries = 0; tries < 3; ++tries) {
		aw_tap(s, K_R, 1);
		aw_run(s, 0, 20); /* (the turn: 12 frames) */
		if (!ml_settle(s, 150) || !ml_bros_info(s)) break;
		if (memcmp(first, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)))) {
			ml_page(emu_fb(s), out[0], w, h);
			ml_no_prompts(s, out[0], w, h);
			return NULL;
		}
	}
	return "Luigi's page didn't come up";
}

/* ---------------------------------------------------------- Kingdom Hearts: Chain of Memories
 *
 * The second screen (KHC-1): the World Map, opened on the shadow core from
 * the live state at every capture with SELECT (straight from walking
 * about), checked by its fixed pixels and taken once its rooms are in
 * (they appear over about 70 frames), without its cursor and A button
 * bubble. If it doesn't open, the last map stays (KHC-2). (START's menu
 * was the first way in: its top edge is see-through, so its pixels took
 * the room's colours and the check failed in some rooms.) The European
 * and Japanese releases: the same, their battle pointer elsewhere
 * (khc_eur, khc_jpn). */
#define KHC_BATTLE 0x02039DD4 /* the battle's pointer: 0 outside one */
/* the World Map: its banner (WORLD MAP on blue), the floor's badge at the
 * bottom left, the dark strip along the bottom */
static const Probe khcMap[8] = { { 4, 4, 0x00298C }, { 20, 6, 0xFFFFFF }, { 40, 5, 0xFFFFFF }, { 60, 8, 0x8C9CD6 },
                                 { 70, 3, 0x395AB5 }, { 4, 157, 0x087BA5 }, { 236, 157, 0x08184A }, { 120, 157, 0x08184A } };
/* the map's cursor, the pointing hand, and its A button bubble: the only
 * sprites in palette 0 at priority 0 there (their tiles move with what the
 * game has loaded: the bubble 454 in one room, 450 in another) */
static const SpriteRule khcHide[1] = { { -64, -16, 239, 159, 0, 1023, 0, 1u << 0 } };
static bool khc_map_up(Emu* s) {
	/* 7 of the 8, and always the floor's badge: the menu's World Cards screen has the banner and the bottom strip too */
	return som_probes(s, khcMap, 8, 7, 8) && som_probes(s, &khcMap[5], 1, 1, 8);
}
/* the title (KHC-4): the emblem and the art at its corner, as they stand
 * once it's up, the same in all three releases (not the emblem on black
 * before it) */
#define KHC_V_TITLE 0xF0000040
static const Probe khcTitle[8] = { { 128, 0, 0xF7EFE7 }, { 222, 12, 0xBDAD94 }, { 48, 14, 0xADADAD }, { 84, 18, 0xADADAD },
                                   { 106, 28, 0x7B7B7B }, { 64, 30, 0x7B7B7B }, { 16, 32, 0xB5B5B5 }, { 148, 38, 0xADADAD } };
static uint32_t khc_virt(Emu* e, uint32_t addr) {
	return addr == KHC_V_TITLE && som_probes(e, khcTitle, 8, 7, 8);
}
static bool khc_wait(Emu* s, bool (*up)(Emu*), int n) {
	for (int f = 0; f < n && !up(s); ++f) emu_frame(s, 0);
	return up(s);
}
static const char* khc_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	emu_hide_sprites(s, khcHide, 1);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	aw_run(s, K_SELECT, 4);
	if (!khc_wait(s, khc_map_up, 90)) return "the World Map didn't open";
	aw_run(s, 0, 90); /* (its rooms all in) */
	if (emu_cancelled(s)) return "called off";
	if (!khc_map_up(s)) return "the World Map closed";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}

/* ---------------------------------------------------------- The card games: shared
 *
 * The Yu-Gi-Oh! games, Duel Masters and 7 Trials to Glory below open a card's
 * own page on the hidden copy and take it once it has faded in. */

/* One frame of a wait for a screen to settle: true once it has been up (`up`)
 * and unchanged for `frames` frames. *still counts those frames: 0 at the
 * wait's start, so the last picture (one buffer for every game: captures run
 * one at a time) is compared only after this wait has written it. */
static bool held_still(Emu* s, bool up, int* still, int frames) {
	BIG(uint32_t, prev, GBA_W * GBA_H);
	if (!prev) return false; /* (no memory for it: issue #140) */
	if (!up) {
		*still = 0;
		return false;
	}
	*still = *still && !memcmp(prev, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H))) ? *still + 1 : 1;
	if (*still >= frames) return true;
	memcpy(prev, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	return false;
}
/* A card's page up and unchanged for 3 frames: its fade-in done. */
static bool card_held(Emu* s, bool up, int* still) {
	return held_still(s, up, still, 3);
}
/* Pixels not black among the picture's first n (a page up, not the black of
 * a fade: its probes are black panels) */
static int fb_lit(Emu* s, int n) {
	const uint32_t* fb = emu_fb(s);
	int lit = 0;
	for (int i = 0; i < n; ++i) lit += (fb[i] & 0xFFFFFF) != 0;
	return lit;
}
/* Runs frames until the card's page (`view`) is up and has held still for 3
 * (its fade-in done); false if the screen hasn't changed by frame `quiet`
 * (nothing opened) or the page isn't up within `max`. Duel Masters: Kaijudo
 * Showdown's and Shadow of the Code's Card Details. */
static bool card_wait_view(Emu* s, bool (*view)(Emu*), int quiet, int max) {
	BIG(uint32_t, first, GBA_W * GBA_H);
	if (!first) return false; /* (no memory for it: issue #140) */
	int still = 0;
	bool moved = false;
	emu_fb_copy(s, first);
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (!moved && f == quiet && emu_fb_same(s, first)) return false;
		bool up = view(s);
		moved |= up;
		if (card_held(s, up, &still)) return true;
	}
	return false;
}
/* The page taken without its prompts (`n` sprite rules): drawn twice with
 * them left out, then every sprite back for the next capture */
static const char* card_take(Emu* s, const SpriteRule* prompts, int n, uint32_t* out, int w, int h) {
	emu_hide_sprites(s, prompts, n);
	emu_frame(s, 0);
	emu_frame(s, 0);
	emu_hide_sprites(s, NULL, 0);
	if (emu_cancelled(s)) return "called off";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}
/* The duel field's info bar names a card: white pixels in its text (its bottom
 * rows, the left half). The Eternal Duelist Soul (USA), World Championship
 * Tournament 2004 and 7 Trials to Glory draw it alike. */
static bool ygo_bar_named(Emu* e) {
	int white = 0;
	for (int y = 151; y < 159; ++y)
		for (int x = 2; x < 120; ++x) white += (emu_fb(e)[y * GBA_W + x] & 0xFFFFFF) == 0xFFFFFF;
	return white >= 12;
}

/* ---------------------------------------------------------- Yu-Gi-Oh! The Eternal Duelist Soul
 *
 * The second screen (EDS-1 to EDS-4, EDS-10): the Card View of the card
 * under the player's cursor, the game's own full-screen page for a card
 * (its picture, name, type and text), opened on the shadow core from the
 * live state at every capture: on the duel field A (the card's commands,
 * Card View first and chosen) then A; in a card list A alone, or A then A
 * where A brings up a command bar (Deck Edit; Japan's Deck screen). With
 * Card View already open in the game, it's taken as it is. It's checked by
 * its fixed pixels and taken once it has faded in and held still.
 *
 * Both releases work alike but draw their screens differently (Duel
 * Monsters 5 Expert 1 is the original; The Eternal Duelist Soul its
 * English remake), so each has a table of its registers, pixels and
 * addresses (edsUS, edsJP; the variant AY5J picks the second).
 *
 * Which screen is up is told by BG0CNT and BG1CNT (each screen sets them
 * once and keeps them; DISPCNT where two share them):
 *              USA                       Japan
 *   field      0x0007 0x8106             0x0087 0x8186
 *   view       0x0044 0x0186             0x0005 0x0187     Card View
 *   list       0x0004 0x0104             0x0004 0x0185 +   a pile's list in a
 *                                        DISPCNT 0x1F40    duel (Japan: also
 *                                                          the Deck screen;
 *                                                          its conversations
 *                                                          have DISPCNT 0x1F04)
 *   deck       0x1800 0x1A01             -                 Deck Edit (Card
 *                                                          Trading's choice)
 *   won        0x0004 0x0105 + DISPCNT 0x1F40 (both)       the cards won
 *   (USA: Card Trading and Password share won's two, with other DISPCNTs)
 *
 * USA addresses: 0x0201D7E0 7 while a duel is set up, 6 while it's under
 * way, 4 after it, 0 before the first; the field cursor 0x0201D7D4 its side,
 * 0x0201D7D8 its zone (0 monsters, 5 Magic & Trap, 0x0B the hand; 0x0A,
 * 0x0C to 0x0F the piles round the field), 0x0201D7DC its column;
 * 0x0201D7B8 bit 3 while the player moves it freely; a list's cursor
 * 0x02015274; Deck Edit's 0x0201E140, its list 0x0201F73C.
 * Japan: the opponent's life points 0x02007908 (0 out of a duel: cleared
 * when one ends); the field cursor's place on the screen 0x02008490 (x),
 * 0x02008492 (y) and its spot 0x02008482, 0x02008483 bit 7 while the
 * player moves it freely; the Deck screen's and a pile list's cursor
 * 0x02005F36 (its row) and 0x02005F3A; the cards won's 0x02009D02.
 *
 * The field's info bar (its bottom rows) names the card under the cursor
 * in white. USA: a pile's count is cyan, an empty zone and the opponent's
 * face-down cards leave it empty. Japan: a pile's name starts in pure green
 * (自分の, 相手の); a monster's LV. is green too, but on the line above. */
#define EDS_V_LIVE 0xF0000040 /* a card's under a cursor (or in Card View): taken */
#define EDS_V_IDLE 0xF0000041 /* out of the duels and the card screens: the logo */
#define EDS_V_ROOM 0xF0000042 /* the screen and where its cursor is */
enum { EDS_NONE, EDS_FIELD, EDS_LIST, EDS_VIEW, EDS_DECK, EDS_WON };
typedef struct {
	uint16_t field[2], view[2], list[2], listDisp, deck[2];
	Probe viewProbes[8];
	bool jp;
	/* the card's commands on the field: the magnifier's tile (Card View, the
	 * first), the chosen command's name's tile, and how far right of its
	 * icon the name is (eds_wait_commands) */
	uint16_t cmdGlass, cmdName;
	int cmdDx;
} EdsRelease;
static const EdsRelease edsUS = {
	{ 0x0007, 0x8106 }, { 0x0044, 0x0186 }, { 0x0004, 0x0104 }, 0, { 0x1800, 0x1A01 },
	/* the blue name bar's end (the name never reaches it), the darker bar
	 * under it, the black left of and under the card and between the card
	 * and its text */
	{ { 239, 0, 0x0000FF }, { 239, 12, 0x0000FF }, { 239, 22, 0x000084 }, { 1, 20, 0x000000 },
	  { 102, 60, 0x000000 }, { 102, 140, 0x000000 }, { 1, 159, 0x000000 }, { 60, 159, 0x000000 } },
	false, 548, 612, 0
};
static const EdsRelease edsJP = {
	{ 0x0087, 0x8186 }, { 0x0005, 0x0187 }, { 0x0004, 0x0185 }, 0x1F40, { 0xFFFF, 0xFFFF },
	/* the card's dark grey edge (left, bottom), its pale silver right edge,
	 * the black at the left and between the card and its text panel: the
	 * same for every kind of card */
	{ { 0, 80, 0x000000 }, { 2, 40, 0x212121 }, { 2, 120, 0x212121 }, { 50, 159, 0x212121 },
	  { 108, 60, 0x94A5AD }, { 108, 130, 0xCEDEE7 }, { 110, 40, 0x000000 }, { 110, 140, 0x000000 } },
	true, 436, 468, 2
};
static int eds_screen(const EdsRelease* r, Emu* e) {
	uint16_t bg0 = emu_io16(e, 0x08), bg1 = emu_io16(e, 0x0A), disp = emu_io16(e, 0x00);
	if (bg0 == r->field[0] && bg1 == r->field[1]) return EDS_FIELD;
	if (bg0 == r->view[0] && bg1 == r->view[1]) return EDS_VIEW;
	if (bg0 == r->list[0] && bg1 == r->list[1] && (!r->listDisp || disp == r->listDisp)) return EDS_LIST;
	if (bg0 == r->deck[0] && bg1 == r->deck[1]) return EDS_DECK;
	if (bg0 == 0x0004 && bg1 == 0x0105 && disp == 0x1F40) return EDS_WON;
	return EDS_NONE;
}
static bool eds_view(const EdsRelease* r, Emu* s) {
	return eds_screen(r, s) == EDS_VIEW && som_probes(s, r->viewProbes, 8, 8, 8);
}
/* the field's info bar names a card (see above) */
static bool eds_named(const EdsRelease* r, Emu* e) {
	if (!r->jp) return ygo_bar_named(e);
	int white = 0, green = 0;
	for (int y = 152; y < 160; ++y)
		for (int x = 0; x < GBA_W; ++x) {
			uint32_t c = emu_pixel(e, x, y) & 0xFFFFFF;
			white += c == 0xFFFFFF;
			green += c == 0x00FF00;
		}
	return white >= 30 && !green;
}
/* in a duel. USA: 0x0201ADAC is 0 from a duel's set-up until it's won or
 * lost (0x10 after), and before the first since power-on, where
 * 0x0201D7E0 is 0 too. (0x0201D7E0 alone isn't the duel's state: 4 from a
 * battle's Quick-play question to the end of the turn, still 6 after a
 * lost duel: issue #26.) */
static bool eds_in_duel(const EdsRelease* r, Emu* e) {
	/* Japan: both players' life points (the opponent's 0 after a duel won,
	 * the player's after one lost, both before the first) */
	if (r->jp) return emu_read16(e, 0x02007908) && emu_read16(e, 0x020078F0);
	return emu_read8(e, 0x0201ADAC) == 0 && emu_read8(e, 0x0201D7E0) != 0;
}
/* in a duel, the player's turn over (EDS-11). USA: the duel's step
 * 0x02015EE8 6 from Complete your turn, 7 handing over, 8 the opponent's
 * turn; or 0x0201ADF2 (the turn count) bit 1, the opponent's turn. Japan:
 * 0x0200831A bit 0, the opponent's turn (from its Draw Phase) */
static bool eds_turn_over(const EdsRelease* r, Emu* e) {
	if (!eds_in_duel(r, e)) return false;
	if (r->jp) return emu_read8(e, 0x0200831A) & 1;
	uint8_t step = emu_read8(e, 0x02015EE8);
	return (step >= 6 && step <= 8) || (emu_read8(e, 0x0201ADF2) & 2);
}
/* the player moves the field cursor freely, in a duel (any phase of their
 * turn) */
static bool eds_free(const EdsRelease* r, Emu* e) {
	if (r->jp) return eds_in_duel(r, e) && (emu_read8(e, 0x02008483) & 0x80);
	return eds_in_duel(r, e) && (emu_read8(e, 0x0201D7B8) & 0x08);
}
static uint32_t eds_virt_for(const EdsRelease* r, Emu* e, uint32_t addr) {
	int sc = eds_screen(r, e);
	if (addr == EDS_V_LIVE) {
		if (sc != EDS_FIELD) return sc != EDS_NONE;
		if (!eds_free(r, e) || !eds_named(r, e)) return 0;
		if (r->jp) return 1;
		/* USA: a monster, a Magic or Trap card or a card in the hand (not
		 * the opponent's hand); not a pile (A opens its list, or draws, or
		 * offers to give up) */
		uint8_t side = emu_read8(e, 0x0201D7D4), zone = emu_read8(e, 0x0201D7D8);
		return zone == 0 || zone == 5 || (zone == 0x0B && side == 0);
	}
	/* (the field too, once its duel is decided: the winner's last line,
	 * over the field: EDS-6); and from the end of the player's turn on
	 * anything but a Card View opened in it (EDS-11) */
	if (addr == EDS_V_IDLE)
		return ((sc == EDS_NONE || sc == EDS_FIELD) && !eds_in_duel(r, e)) || (sc != EDS_VIEW && eds_turn_over(r, e));
	if (addr == EDS_V_ROOM) {
		uint32_t k = (uint32_t) sc << 28;
		if (r->jp) {
			if (sc == EDS_FIELD)
				k |= (uint32_t) emu_read8(e, 0x02008490) << 16 | emu_read8(e, 0x02008492) << 8 | emu_read8(e, 0x02008482);
			else if (sc == EDS_LIST) k |= emu_read8(e, 0x02005F36) << 8 | emu_read8(e, 0x02005F3A);
			else if (sc == EDS_WON) k |= emu_read8(e, 0x02009D02);
			return k;
		}
		if (sc == EDS_FIELD)
			k |= (uint32_t) emu_read8(e, 0x0201D7D4) << 16 | emu_read8(e, 0x0201D7D8) << 8 | emu_read8(e, 0x0201D7DC);
		else if (sc == EDS_LIST || sc == EDS_WON) k |= emu_read8(e, 0x02015274);
		else if (sc == EDS_DECK) k |= emu_read8(e, 0x0201F73C) << 16 | emu_read16(e, 0x0201E140);
		return k;
	}
	return 0;
}
static uint32_t eds_virt(Emu* e, uint32_t addr) {
	return eds_virt_for(&edsUS, e, addr);
}
static uint32_t eds_virt_jp(Emu* e, uint32_t addr) {
	return eds_virt_for(&edsJP, e, addr);
}
/* On the field: runs frames until the card's commands are up with Card View
 * chosen (its magnifier with the chosen command's name under it: USA tiles
 * 548 and 612, Japan 436 and 468, 2 pixels right of the icon); false if
 * they don't come (A chose a target: an attack's, Snatch Steal's; Japan's
 * Battle Phase: A on the player's monster chooses it to attack) */
static bool eds_wait_commands(const EdsRelease* r, Emu* s, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		int glass = -1, name = -2;
		for (int i = 0; i < 128; ++i) {
			uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000002 + i * 8),
			         a2 = emu_read16(s, 0x07000004 + i * 8);
			if ((a0 & 0x0300) == 0x0200) continue; /* hidden */
			if ((a2 & 0x3FF) == r->cmdGlass) glass = a1 & 0x1FF;
			else if ((a2 & 0x3FF) == r->cmdName) name = a1 & 0x1FF;
		}
		if (glass >= 0 && name - glass == r->cmdDx) return true;
	}
	return false;
}
/* runs frames until Card View is up and has held still for 3 (its fade-in
 * done) */
static bool eds_wait_view(const EdsRelease* r, Emu* s, int max) {
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (card_held(s, eds_view(r, s), &still)) return true;
	}
	return false;
}
/* a list after A: runs frames until its screen gives way to another it
 * knows; true if to Card View (false: elsewhere, A chose the card or the
 * list's Exit; or still the list after max frames, an empty one). The
 * frames between, blanked for the fade (Japan's cards won: DISPCNT
 * 0x0140), aren't a screen yet. */
static bool eds_wait_leave(const EdsRelease* r, Emu* s, int sc, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame_blind(s, 0);
		int now = eds_screen(r, s);
		if (now != sc && now != EDS_NONE) return now == EDS_VIEW;
	}
	return false;
}
/* USA, the field cursor (0x0201D7D4 its side, 0x0201D7D8 its zone,
 * 0x0201D7DC its column) after a press: runs frames until it has glided to
 * its place */
static void eds_settle(Emu* s) {
	aw_run(s, 0, 12);
}
/* USA: the field's cursor choosing the monster to attack (A brought up no
 * commands there): from the state again, B backs out of the choice to the
 * attacking monster, the cursor free (EDS-1); UP takes it to the
 * opponent's monster above (the opponent's columns run the other way:
 * 4 - col), LEFT and RIGHT to the one that was chosen (the same name in
 * the info bar, or nothing: the choice's cursor stops only on monsters it
 * can attack, the free one on every place); then A, its commands. True with
 * them up, Card View chosen. Anything else (a card effect's choice: B doesn't
 * back out to a monster of the player's): false */
static bool eds_target_commands(const EdsRelease* r, Emu* s, const void* state) {
	if (r->jp || !emu_state_load(s, state)) return false;
	emu_frame(s, 0);
	eds_settle(s);
	uint8_t side = emu_read8(s, 0x0201D7D4), zone = emu_read8(s, 0x0201D7D8), col = emu_read8(s, 0x0201D7DC);
	if (side != 1 || zone != 0 || col > 4) return false;
	/* the name in the info bar, to check the same card's reached */
	static uint32_t bar[8 * 118];
	for (int y = 0; y < 8; ++y) memcpy(&bar[y * 118], &emu_fb(s)[(151 + y) * GBA_W + 2], 118 * sizeof(uint32_t));
	aw_tap(s, K_B, 1);
	eds_settle(s);
	if (!(emu_read8(s, 0x0201D7B8) & 0x08) || emu_read8(s, 0x0201D7D4) != 0 || emu_read8(s, 0x0201D7D8) != 0) return false;
	aw_tap(s, K_UP, 1);
	eds_settle(s);
	for (int i = 0; i < 5 && !emu_cancelled(s); ++i) {
		if (emu_read8(s, 0x0201D7D4) != 1 || emu_read8(s, 0x0201D7D8) != 0) return false;
		int at = emu_read8(s, 0x0201D7DC);
		if (at == col) break;
		aw_tap(s, at > col ? K_RIGHT : K_LEFT, 1);
		eds_settle(s);
	}
	if (emu_read8(s, 0x0201D7DC) != col || emu_read8(s, 0x0201D7D4) != 1 || !eds_named(r, s)) return false;
	for (int y = 0; y < 8; ++y)
		if (memcmp(&bar[y * 118], &emu_fb(s)[(151 + y) * GBA_W + 2], 118 * sizeof(uint32_t))) return false;
	aw_tap(s, K_A, 1);
	return eds_wait_commands(r, s, 20);
}
static const char* eds_compose_for(const EdsRelease* r, Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int sc = eds_screen(r, s);
	if (sc == EDS_NONE) return "not a card screen";
	if (sc != EDS_VIEW) {
		/* (after a moment: the cursor glides to its place, and A on the
		 * way does nothing) */
		aw_run(s, 0, 12);
		if (sc == EDS_FIELD) {
			/* the info bar names the cursor's card once it's there: none, an
			 * empty zone, a pile or a face-down card of the opponent's;
			 * nothing taken, and no slowing down of the next tries */
			if (!eds_named(r, s)) return "map button did nothing";
			/* A: the card's commands, Card View first and chosen, told by
			 * their sprites. Where none come, A chose a target (the cursor
			 * counts as free there): an attack's, its monster's Card View
			 * all the same (USA, EDS-1); a card effect's, or Japan's (in
			 * its Battle Phase A on the player's monster chooses it to
			 * attack): nothing taken, cheaply (EDS-5, EDS-10). Or it isn't
			 * a card (Japan: a pile's list): the same. */
			aw_tap(s, K_A, 1);
			if (!eds_wait_commands(r, s, 20) && !eds_target_commands(r, s, state)) return "map button did nothing";
			aw_tap(s, K_A, 1);
		} else if (sc == EDS_DECK) {
			aw_tap(s, K_A, 1);
			aw_run(s, 0, 8);
			if (eds_screen(r, s) != sc) return "A did something else";
			aw_tap(s, K_A, 1);
		} else if (r->jp && sc == EDS_LIST) {
			/* Japan's Deck screen and pile lists: A opens Card View, or (the
			 * Deck screen) a command bar, 詳細 (details) chosen, then A */
			aw_tap(s, K_A, 1);
			if (!eds_wait_view(r, s, 40)) {
				if (eds_screen(r, s) != EDS_LIST) return "A did something else";
				aw_tap(s, K_A, 1);
			}
		} else {
			/* a list: A opens Card View; where it doesn't (the list's Exit
			 * chosen, an empty list, a Designation list: A chose the
			 * card), nothing taken, cheaply (EDS-5) */
			aw_tap(s, K_A, 1);
			if (!eds_wait_leave(r, s, sc, 48)) return "map button did nothing";
		}
	}
	if (!eds_view(r, s) && !eds_wait_view(r, s, 60)) return "Card View didn't open";
	if (emu_cancelled(s)) return "called off";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}
static const char* eds_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	return eds_compose_for(&edsUS, s, state, out, w, h);
}
static const char* eds_compose_jp(Emu* s, const void* state, uint32_t* out, int w, int h) {
	return eds_compose_for(&edsJP, s, state, out, w, h);
}

/* ---------------------------------------------------------- Yu-Gi-Oh! World Championship Tournament 2004
 *
 * The second screen (WCT-1 to WCT-5, WCT-9): the Card View of the card
 * under the player's cursor, the game's own full-screen page for a card,
 * opened on the shadow core from the live state at every capture, as in
 * The Eternal Duelist Soul (the same engine; its code above is the model,
 * with this game's own registers, pixels and addresses, all three releases
 * alike): on the duel field A (the card's commands, Card View first and
 * chosen) then A; in a list A (a bar of commands, Detail first) then A; in
 * the cards won A alone. With Card View already open in the game, it's
 * taken as it is. It's checked by its fixed pixels and taken once it has
 * faded in and held still.
 *
 * Which screen is up is told by BG0CNT and BG1CNT (each screen sets them
 * once and keeps them; DISPCNT where two share them):
 *   field  0x0007 0x8106     list  0x1F09 0x1E80 (Deck Edit, Card Trade's
 *   view   0x0087 0x0104           choice, a duel's piles), won 0x0004
 *                                  0x1E0D with DISPCNT 0x1B40
 * Addresses: the life points 0x0201BFB4 (the player's) and 0x0201D378
 * (the opponent's: 0 out of a duel when it's the loser's), the duel's step
 * 0x020154F0 (3 to 5 in the player's turn, 6 from the end of turn, 7, 8
 * the opponent's), the field cursor 0x03006594 its side, 0x03006598 its
 * zone (0 monsters, 5 Magic & Trap, 0x0B the hand), 0x0300659C its column,
 * 0x03006578 bit 3 while the player moves it freely; Deck Edit's row
 * 0x0203123A; the cards won's 0x0202463A. */
#define WCT_V_LIVE 0xF00000E0 /* a card's under a cursor (or in Card View): taken */
#define WCT_V_IDLE 0xF00000E1 /* out of the duels and the card screens, or the opponent's turn: the logo */
#define WCT_V_ROOM 0xF00000E2 /* the screen and where its cursor is */
enum { WCT_NONE, WCT_FIELD, WCT_LIST, WCT_VIEW, WCT_WON };
/* the name bar along the bottom (the name never reaches its right end),
 * the darker text panel, and the black between the card and its text and
 * at the card's left: the same for every kind of card */
static const Probe wctView[8] = {
	{ 239, 159, 0x0000FF }, { 239, 150, 0x0000FF }, { 200, 159, 0x0000FF }, { 239, 100, 0x000084 },
	{ 239, 60, 0x000084 }, { 102, 60, 0x000000 }, { 103, 100, 0x000000 }, { 1, 20, 0x000000 }
};
static int wct_screen(Emu* e) {
	uint16_t bg0 = emu_io16(e, 0x08), bg1 = emu_io16(e, 0x0A), disp = emu_io16(e, 0x00);
	if (bg0 == 0x0007 && bg1 == 0x8106) return WCT_FIELD;
	if (bg0 == 0x0087 && bg1 == 0x0104 && disp == 0x0F00) return WCT_VIEW;
	if (bg0 == 0x1F09 && bg1 == 0x1E80) return WCT_LIST;
	if (bg0 == 0x0004 && bg1 == 0x1E0D && disp == 0x1B40) return WCT_WON;
	return WCT_NONE;
}
static bool wct_view(Emu* s) {
	return wct_screen(s) == WCT_VIEW && som_probes(s, wctView, 8, 8, 8);
}
/* in a duel: both players' life points (0 out of a duel for the one that
 * lost, and for both before the first duel) */
static bool wct_in_duel(Emu* e) {
	return emu_read16(e, 0x0201BFB4) && emu_read16(e, 0x0201D378);
}
/* in a duel, the player's turn over (WCT-9): the step 6 from the end of
 * turn, 7 handing over, 8 the opponent's turn */
static bool wct_turn_over(Emu* e) {
	if (!wct_in_duel(e)) return false;
	uint8_t step = emu_read8(e, 0x020154F0);
	return step >= 6 && step <= 8;
}
static uint32_t wct_virt(Emu* e, uint32_t addr) {
	int sc = wct_screen(e);
	if (addr == WCT_V_LIVE) {
		if (sc != WCT_FIELD) return sc != WCT_NONE;
		if (!wct_in_duel(e) || !(emu_read8(e, 0x03006578) & 0x08) || !ygo_bar_named(e)) return 0;
		/* a monster, a Magic or Trap card or a card in the hand (not the
		 * opponent's hand); not a pile (A opens its list, or draws) */
		uint8_t side = emu_read8(e, 0x03006594), zone = emu_read8(e, 0x03006598);
		return zone == 0 || zone == 5 || (zone == 0x0B && side == 0);
	}
	/* (the field too, once its duel is decided: WCT-6); and from the end of
	 * the player's turn on anything but a Card View opened in it (WCT-9) */
	if (addr == WCT_V_IDLE)
		return ((sc == WCT_NONE || sc == WCT_FIELD) && !wct_in_duel(e)) || (sc != WCT_VIEW && wct_turn_over(e));
	if (addr == WCT_V_ROOM) {
		uint32_t k = (uint32_t) sc << 28;
		if (sc == WCT_FIELD)
			k |= (uint32_t) emu_read8(e, 0x03006594) << 16 | emu_read8(e, 0x03006598) << 8 | emu_read8(e, 0x0300659C);
		else if (sc == WCT_LIST) k |= emu_read16(e, 0x0203123A);
		else if (sc == WCT_WON) k |= emu_read8(e, 0x0202463A);
		return k;
	}
	return 0;
}
/* On the field: runs frames until the card's commands are up with Card View
 * chosen (its magnifier, a 16x16 sprite of tile 324, with the chosen
 * command's name under it, a 64x32 sprite of tile 376, 16 pixels left of
 * the icon); false if they don't come (A chose a target: an attack's) */
static bool wct_wait_commands(Emu* s, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		int glass = -1, name = -99;
		for (int i = 0; i < 128; ++i) {
			uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000002 + i * 8),
			         a2 = emu_read16(s, 0x07000004 + i * 8);
			if ((a0 & 0x0300) == 0x0200) continue; /* hidden */
			if ((a2 & 0x3FF) == 324) glass = a1 & 0x1FF;
			else if ((a2 & 0x3FF) == 376) name = a1 & 0x1FF;
		}
		if (glass >= 0 && name - glass == -16) return true;
	}
	return false;
}
/* runs frames until Card View is up and has held still for 3 (its fade-in
 * done) */
static bool wct_wait_view(Emu* s, int max) {
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (card_held(s, wct_view(s), &still)) return true;
	}
	return false;
}
/* a list after A: runs frames until its screen gives way to another it
 * knows; true if to Card View (false: elsewhere, A chose the card; or
 * still the list after max frames). The frames between, blanked for the
 * fade, aren't a screen yet. */
static bool wct_wait_leave(Emu* s, int sc, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame_blind(s, 0);
		int now = wct_screen(s);
		if (now != sc && now != WCT_NONE) return now == WCT_VIEW;
	}
	return false;
}
static const char* wct_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int sc = wct_screen(s);
	if (sc == WCT_NONE) return "not a card screen";
	if (sc != WCT_VIEW) {
		/* (after a moment: the cursor glides to its place, and A on the
		 * way does nothing) */
		aw_run(s, 0, 12);
		if (sc == WCT_FIELD) {
			/* the info bar names the cursor's card once it's there: none, an
			 * empty zone, a pile or a face-down card of the opponent's;
			 * nothing taken, and no slowing down of the next tries */
			if (!ygo_bar_named(s)) return "map button did nothing";
			/* A: the card's commands, Card View first and chosen, told by
			 * their sprites. Where none come, A chose a target (an attack's,
			 * a card effect's) or it isn't a card (a pile's list): nothing
			 * taken, cheaply (WCT-5). */
			aw_tap(s, K_A, 1);
			if (!wct_wait_commands(s, 20)) return "map button did nothing";
			/* the commands take a press only a little after they are drawn */
			aw_run(s, 0, 12);
			aw_tap(s, K_A, 1);
		} else if (sc == WCT_LIST) {
			/* a bar of commands, Detail chosen, then A (where there's none,
			 * A chose the card: a Designation list; nothing taken, WCT-5) */
			aw_tap(s, K_A, 1);
			aw_run(s, 0, 8);
			if (wct_screen(s) != sc) return "A did something else";
			aw_tap(s, K_A, 1);
		} else {
			/* the cards won: A opens Card View */
			aw_tap(s, K_A, 1);
			if (!wct_wait_leave(s, sc, 48)) return "map button did nothing";
		}
	}
	if (!wct_view(s) && !wct_wait_view(s, 60)) return "Card View didn't open";
	if (emu_cancelled(s)) return "called off";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}

/* ------------------------------ Yu-Gi-Oh! Ultimate Masters: World Championship Tournament 2006
 *
 * The second screen (UM6-1 to UM6-5): the Card View of the card under the
 * player's cursor, as for The Eternal Duelist Soul (eds_compose above): the
 * game's own full-screen page for a card, opened on the shadow core from the
 * live state at every capture. On the duel field A (the card's commands, Card
 * View first and chosen) then A; in Deck Edit A (its command bar, Detail
 * first) then A. With Card View already open in the game it's taken as it is.
 * It's checked by its fixed pixels and taken once it has faded in and held
 * still.
 *
 * Which screen is up: BG0CNT and BG1CNT (the duel field 0x1F08 0x1E09; Deck
 * Edit's grid, list, command bar and Card View 0x1C0A 0x1D09), Card View by
 * its pixels (the dark olive text panel and the black round the card:
 * um6View), wherever it's opened. In a duel: the life points 0x0201C4E0
 * (the player's) and 0x0201CD48 (the opponent's) are both non-zero; the
 * opponent's turn 0x0201BCC1 bit 7; the field cursor 0x02023340 (zone, bit 7
 * the opponent's side) and 0x02023341 (column); the field's info bar names
 * the card under the cursor in blue (the player's) or red (the opponent's).
 * Deck Edit's cursor is a sprite (palette 10, tile 924): at y 44 and below on
 * a card, above it on the tabs. */
#define UM6_V_LIVE 0xF0000050 /* a card's under a cursor (or in Card View): taken */
#define UM6_V_IDLE 0xF0000051 /* out of the duels and Deck Edit, or the opponent's turn: the logo */
#define UM6_V_ROOM 0xF0000052 /* the screen and where its cursor is */
enum { UM6_NONE, UM6_FIELD, UM6_DECK, UM6_VIEW };
static const Probe um6View[8] = {
	/* the text panel's dark olive (the same for every kind of card), the black
	 * left of the card's frame and between the card and its text */
	{ 239, 60, 0x423918 }, { 239, 80, 0x423918 }, { 239, 100, 0x423918 }, { 239, 120, 0x423918 },
	{ 0, 143, 0x000000 }, { 110, 24, 0x000000 }, { 0, 30, 0x000000 }, { 2, 45, 0x000000 }
};
static int um6_screen(Emu* e) {
	if (som_probes(e, um6View, 8, 8, 8)) return UM6_VIEW;
	uint16_t bg0 = emu_io16(e, 0x08), bg1 = emu_io16(e, 0x0A);
	if (bg0 == 0x1F08 && bg1 == 0x1E09) return UM6_FIELD;
	if (bg0 == 0x1C0A && bg1 == 0x1D09) return UM6_DECK;
	return UM6_NONE;
}
static bool um6_in_duel(Emu* e) {
	return emu_read16(e, 0x0201C4E0) && emu_read16(e, 0x0201CD48);
}
static bool um6_opp_turn(Emu* e) {
	return um6_in_duel(e) && (emu_read8(e, 0x0201BCC1) & 0x80);
}
/* the field's info bar names a card (not a pile: its count is cyan; not an
 * empty zone or a face-down card of the opponent's: nothing) */
static bool um6_named(Emu* e) {
	int n = 0;
	for (int y = 146; y < 160; ++y)
		for (int x = 0; x < GBA_W; ++x) {
			uint32_t c = emu_pixel(e, x, y) & 0xFFFFFF;
			n += c == 0xFF0000 || c == 0x0000FF; /* (the fb is ABGR: red and blue swap, both are counted) */
		}
	return n >= 20;
}
/* Deck Edit's cursor: its y (0 when none is up); a sprite of palette 10 and
 * tile 924, 32x32 over a card, 16x16 on the tabs. Its place goes with its x. */
static int um6_deck_cursor(Emu* e, int* x) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a1 = emu_read16(e, 0x07000002 + i * 8),
		         a2 = emu_read16(e, 0x07000004 + i * 8);
		if ((a0 & 0x0300) == 0x0200) continue; /* hidden */
		if ((a2 & 0x3FF) == 924 && (a2 >> 12) == 10) {
			if (x) *x = a1 & 0x1FF;
			return (a0 & 0xFF) ? (a0 & 0xFF) : 1;
		}
	}
	return 0;
}
static uint32_t um6_virt(Emu* e, uint32_t addr) {
	int sc = um6_screen(e);
	if (addr == UM6_V_LIVE) {
		if (sc == UM6_VIEW) return 1;
		if (sc == UM6_DECK) return um6_deck_cursor(e, NULL) >= 40;
		if (sc != UM6_FIELD || !um6_in_duel(e) || um6_opp_turn(e) || !um6_named(e)) return 0;
		/* a monster, a Magic or Trap card or a card in the hand (not the
		 * opponent's hand); not a pile (A opens its list, or draws) */
		uint8_t at = emu_read8(e, 0x02023340), zone = at & 0x7F;
		return zone == 0 || zone == 5 || (zone == 0x0B && !(at & 0x80));
	}
	/* out of the duels and Deck Edit (the field too, once its duel is decided),
	 * and through the opponent's turn: anything but a Card View opened in it
	 * (UM6-4, UM6-5) */
	if (addr == UM6_V_IDLE)
		return ((sc == UM6_NONE || sc == UM6_FIELD) && !um6_in_duel(e)) || (sc != UM6_VIEW && um6_opp_turn(e));
	if (addr == UM6_V_ROOM) {
		uint32_t k = (uint32_t) sc << 28;
		if (sc == UM6_FIELD) k |= (uint32_t) emu_read8(e, 0x02023340) << 8 | emu_read8(e, 0x02023341);
		else if (sc == UM6_DECK) {
			int x = 0, y = um6_deck_cursor(e, &x);
			k |= (uint32_t) y << 12 | (x & 0xFFF);
		}
		return k;
	}
	return 0;
}
/* On the field: runs frames until the card's commands are up (the magnifier,
 * tile 448, with the chosen command's name's two sprites, tiles 520 and 524);
 * false if they don't come (A chose a target, or the cursor isn't free) */
static bool um6_wait_commands(Emu* s, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		bool glass = false, name = false;
		for (int i = 0; i < 128; ++i) {
			uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a2 = emu_read16(s, 0x07000004 + i * 8);
			if ((a0 & 0x0300) == 0x0200) continue; /* hidden */
			glass |= (a2 & 0x3FF) == 448;
			name |= (a2 & 0x3FF) == 520;
		}
		if (glass && name) return true;
	}
	return false;
}
/* runs frames until Card View is up and has held still for 3 (its fade-in
 * done) */
static bool um6_wait_view(Emu* s, int max) {
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (card_held(s, um6_screen(s) == UM6_VIEW, &still)) return true;
	}
	return false;
}
static const char* um6_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int sc = um6_screen(s);
	if (sc == UM6_NONE) return "not a card screen";
	if (sc != UM6_VIEW) {
		/* (after a moment: the cursor glides to its place, and A on the way
		 * does nothing) */
		aw_run(s, 0, 12);
		if (sc == UM6_FIELD) {
			/* the info bar names the cursor's card once it's there; none,
			 * nothing taken, and no slowing down of the next tries */
			if (!um6_named(s)) return "map button did nothing";
			/* A: the card's commands, Card View first and chosen, told by their
			 * sprites. Where none come, A chose a target or the cursor wasn't
			 * free (a banner, a question): nothing taken (UM6-3). */
			aw_tap(s, K_A, 1);
			if (!um6_wait_commands(s, 20)) return "map button did nothing";
			aw_run(s, 0, 16); /* (the bar takes a few frames to take A) */
			aw_tap(s, K_A, 1);
		} else {
			/* Deck Edit: on a card A brings up the command bar, Detail chosen;
			 * on a tab or a menu it brings up something else, and no Card View
			 * follows */
			if (um6_deck_cursor(s, NULL) < 40) return "map button did nothing";
			aw_tap(s, K_A, 1);
			aw_run(s, 0, 8);
			if (um6_screen(s) == UM6_VIEW) return "A did something else";
			aw_tap(s, K_A, 1);
		}
	}
	if (um6_screen(s) != UM6_VIEW && !um6_wait_view(s, 120)) return "Card View didn't open";
	if (emu_cancelled(s)) return "called off";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}

/* ---------------------------------------------------- Duel Masters: Kaijudo Showdown
 *
 * The second screen (DMK-1 to DMK-4): the game's own Card Details page for
 * the card under the player's cursor, opened on the shadow core from the
 * live state at every capture: SELECT in a duel (the zone views, the field
 * while a creature is chosen), A in Deck Management's card list. It's
 * checked by its fixed pixels (the black name, description and statistics
 * panels) and taken once it has faded in and held still, with its "B Exit"
 * prompt (a sprite) left out.
 *
 * Which screen is up is told by BG0CNT to BG3CNT (each screen sets them once):
 *   duel   0x1F02 0x1E02 0x1D03 0x1C0B   zones, the field, Summon/Cast
 *   view   0x1F03 0x1E02 0x1D01 0x1C02   Card Details, wherever it's opened
 *   list   0x1F08 0x1E81 0x1D0A 0x1C0B   Deck Management (its deck choice too)
 * Nothing else a duel can be in shares the duel's (the overworld has
 * 0x1F00 0x1E01 0x1D0A 0x1C03, the coin flip 0x1F03 0x1E01 0x1D0A 0x1C03).
 * The hand's cursor is 0x0300145A (the slot), which with the bar naming the
 * card (the rows above the bottom line) is the room key. */
#define DMK_V_LIVE 0xF0000050 /* a card may be under a cursor: taken */
#define DMK_V_IDLE 0xF0000051 /* out of the duels and the card lists: the logo */
#define DMK_V_ROOM 0xF0000052 /* the screen and where its cursor is */
enum { DMK_NONE, DMK_DUEL, DMK_VIEW, DMK_LIST };
static const Probe dmkView[8] = {
	/* the black panels: the name box, the description box (right of its
	 * text), the power and cost box, and the corner under the card */
	{ 230, 17, 0x000000 }, { 80, 17, 0x000000 }, { 230, 45, 0x000000 }, { 230, 100, 0x000000 },
	{ 230, 140, 0x000000 }, { 8, 90, 0x000000 }, { 100, 90, 0x000000 }, { 100, 136, 0x000000 },
};
static int dmk_screen(Emu* e) {
	uint16_t b0 = emu_io16(e, 0x08), b1 = emu_io16(e, 0x0A), b2 = emu_io16(e, 0x0C), b3 = emu_io16(e, 0x0E);
	if (b0 == 0x1F02 && b1 == 0x1E02 && b2 == 0x1D03 && b3 == 0x1C0B) return DMK_DUEL;
	if (b0 == 0x1F03 && b1 == 0x1E02 && b2 == 0x1D01 && b3 == 0x1C02) return DMK_VIEW;
	if (b0 == 0x1F08 && b1 == 0x1E81 && b2 == 0x1D0A && b3 == 0x1C0B) return DMK_LIST;
	return DMK_NONE;
}
static bool dmk_view(Emu* s) {
	/* (not the black of a fade: the page's background and card fill much of
	 * the rest) */
	return dmk_screen(s) == DMK_VIEW && som_probes(s, dmkView, 8, 8, 8) && fb_lit(s, GBA_W * GBA_H) >= 5000;
}
static uint32_t dmk_virt(Emu* e, uint32_t addr) {
	int sc = dmk_screen(e);
	/* a card may be under the cursor: a duel's views and the card list; the
	 * page itself open in the game isn't taken again (DMK-3) */
	if (addr == DMK_V_LIVE) return sc == DMK_DUEL || sc == DMK_LIST;
	if (addr == DMK_V_IDLE) return sc == DMK_NONE;
	if (addr == DMK_V_ROOM) {
		uint32_t k = (uint32_t) sc << 28;
		if (sc == DMK_DUEL) {
			/* the cursor's slot and the name bar's pixels (the card under it) */
			uint32_t h = 2166136261u;
			for (int y = 128; y < 140; ++y)
				for (int x = 8; x < 232; x += 2) h = (h ^ (emu_pixel(e, x, y) & 0xFFFFFF)) * 16777619u;
			k |= (emu_read8(e, 0x0300145A) << 16) | (h & 0xFFFF);
		}
		return k;
	}
	return 0;
}
static const char* dmk_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int sc = dmk_screen(s);
	if (sc != DMK_DUEL && sc != DMK_LIST) return "not a card screen";
	/* (the cursor glides to its place, and a press on the way does nothing) */
	aw_run(s, 0, 12);
	aw_run(s, sc == DMK_DUEL ? K_SELECT : K_A, 3);
	/* (nothing changed 24 frames on: SELECT opened nothing) */
	if (!card_wait_view(s, dmk_view, 24, 180)) return "no Card Details";
	/* the "B Exit" prompt: a 32x8 sprite at the bottom left */
	static const SpriteRule exitPrompt = { 0, 142, 48, 156, 0, 1023, 0, 0, 0, 0 };
	return card_take(s, &exitPrompt, 1, out, w, h);
}

/* ---------------------------------------------------- Duel Masters: Sempai Legends
 *
 * The second screen (DMSL-1 to DMSL-3, DMSL-7, DMSL-8): the game's own Card
 * Detail page for the card under the cursor in Deck Management's card list
 * and on a duel's board (told by the duel byte), and Map & Objective in
 * the overworld (dsl_map); Card Detail opened on the
 * shadow core from the live state at every capture (SELECT, the list's own
 * "Card Detail"), taken once it has faded in and held still, with its
 * "B Exit" prompt (a sprite) left out, and a long text's "Scroll Text"
 * prompt and arrow.
 *
 * Mistic Software's engine sets BG0CNT to BG3CNT alike on every menu
 * screen, so the game's own state tells them apart: a screen byte and a
 * mode byte (the mode byte found in both releases by tools/romxref.py; the
 * screen byte, reached through a pointer, by the same values in both):
 *   list   screen 1,    mode 5      Deck Management's card list
 *   detail screen 0x0A, mode 0x11   Card Detail (the list's, a present's);
 *          screen 0x0C               the same for a card whose text scrolls
 * The list is drawn on black bands at its top and bottom (DECK / TRUNK and
 * the button line), whichever side the cursor is on. */
#define DSL_V_LIVE 0xF0000050 /* a card may be under the cursor: taken */
#define DSL_V_IDLE 0xF0000051 /* out of the card list and Card Detail: the logo */
#define DSL_V_ROOM 0xF0000052 /* the card under the cursor (the list's picture) */
enum { DSL_NONE, DSL_LIST, DSL_DETAIL, DSL_DUEL, DSL_DUEL_OTHER, DSL_WALK, DSL_MENU, DSL_KEEP };
typedef struct {
	uint32_t screen; /* the screen byte */
	uint32_t mode;   /* the mode byte */
	uint32_t field;  /* 0 from a duel board's first frame to its last, 1 elsewhere */
	uint32_t turn;   /* in a duel: 0 your turn, 1 the opponent's (the .cht's "Your Turn") */
	uint32_t cursor; /* the START menu's cursor: 0 on Map & Objective */
} DslRelease;
static const DslRelease dslUS = { 0x030035A8, 0x03002090, 0x03000D31, 0x03001810, 0x03001084 };
static const DslRelease dslEU = { 0x030034F8, 0x030020C8, 0x03000D59, 0x03001838, 0x030010AC };
/* the list's black bands: its header's corners and middle, the button line's ends */
static const Probe dslList[5] = { { 2, 2, 0x000000 }, { 120, 4, 0x000000 }, { 236, 4, 0x000000 }, { 2, 155, 0x000000 }, { 236, 157, 0x000000 } };
static int dsl_screen(Emu* e, const DslRelease* r) {
	uint8_t sc = emu_read8(e, r->screen), mo = emu_read8(e, r->mode);
	/* a duel (DMSL-7): the board in its phases (screens 3, 4, 5, whatever
	 * the mode); anything else there (the START menu, the surrender
	 * question, the arena view, Card Detail, the fades) keeps the last
	 * card (DMSL-2), Card Detail being told by its page */
	if (emu_read8(e, r->field) == 0) {
		/* the opponent's turn: elsewhere, the logo (DMSL-3) */
		if (emu_read8(e, r->turn) != 0) return DSL_NONE;
		if (sc == 3 || sc == 4 || sc == 5) return DSL_DUEL;
		if ((sc == 0x0A || sc == 0x0C) && mo == 0x11) return DSL_DETAIL;
		return DSL_DUEL_OTHER;
	}
	/* (the coin flip before a duel is screen 1 or 4 with mode 5 too: the
	 * list's bands and DSL_V_LIVE's fade check tell it apart) */
	if (sc == 1 && mo == 5) return DSL_LIST;
	/* the overworld (DMSL-8): free to walk, or the START menu open; a
	 * conversation, or Map & Objective open in the game: the last picture */
	if (sc == 0 && mo == 4) return DSL_WALK;
	if (sc == 12 && mo == 5) return DSL_MENU;
	if ((sc == 2 && mo == 4) || (sc == 4 && mo == 0x21)) return DSL_KEEP;
	/* (0x0C: a card whose text scrolls) */
	if ((sc == 0x0A || sc == 0x0C) && mo == 0x11) return DSL_DETAIL;
	return DSL_NONE;
}
/* most of the picture black or nearly: a fade (every 4th row and column) */
static bool dsl_dark(Emu* e) {
	const uint32_t* fb = emu_fb(e);
	int lit = 0;
	for (int y = 0; y < GBA_H; y += 4)
		for (int x = 0; x < GBA_W; x += 4) {
			uint32_t p = fb[y * GBA_W + x];
			lit += ((p >> 16) & 0xFF) + ((p >> 8) & 0xFF) + (p & 0xFF) > 96;
		}
	return lit < 300; /* of 2400 */
}
static uint32_t dsl_virt(Emu* e, uint32_t addr, const DslRelease* r) {
	int sc = dsl_screen(e, r);
	/* the list with its bands (not a fade); Card Detail open in the game
	 * isn't taken again (DMSL-2) */
	if (addr == DSL_V_LIVE) {
		if (dsl_dark(e)) return 0;
		if (sc == DSL_DUEL || sc == DSL_WALK || sc == DSL_MENU) return 1;
		return sc == DSL_LIST && som_probes(e, dslList, 5, 5, 8);
	}
	/* elsewhere: not the list or Card Detail, and not on their way: the
	 * game's own fades between them pass through other values of both
	 * bytes (the overworld's among them, for a frame), on black or on the
	 * list's black bands */
	if (addr == DSL_V_IDLE) {
		static const Probe bands[3] = { { 2, 155, 0x000000 }, { 236, 157, 0x000000 }, { 120, 4, 0x000000 } };
		if (sc != DSL_NONE) return 0;
		/* the opponent's turn: at once, its fades and banner included */
		if (emu_read8(e, r->field) == 0) return 1;
		if (dsl_dark(e)) return 0;
		/* (the coin flip reads as the list by its bytes: elsewhere too) */
		if (emu_read8(e, r->screen) == 1 && emu_read8(e, r->mode) == 5 && !som_probes(e, dslList, 5, 4, 8)) return 1;
		return !som_probes(e, bands, 3, 3, 8);
	}
	if (addr == DSL_V_ROOM) {
		if (sc == DSL_DUEL) {
			/* the board's name bar: the card under the cursor (the
			 * cursor's own frame blinks, the bar holds still) */
			uint32_t h = 2166136261u;
			for (int y = 132; y < 143; ++y)
				for (int x = 8; x < 232; x += 2) h = (h ^ (emu_pixel(e, x, y) & 0xFFFFFF)) * 16777619u;
			return ((uint32_t) DSL_DUEL << 28) | (h & 0x0FFFFFFF);
		}
		/* the overworld and its menu: one subject, refreshed on the timer */
		if (sc == DSL_WALK || sc == DSL_MENU) return (uint32_t) DSL_WALK << 28;
		if (sc != DSL_LIST) return (uint32_t) sc << 28;
		/* the list's picture: the cursor's bar and the card shown beside it
		 * (the list holds still between presses) */
		uint32_t h = 2166136261u;
		for (int y = 14; y < 148; y += 2)
			for (int x = 0; x < GBA_W; x += 3) h = (h ^ (emu_pixel(e, x, y) & 0xFFFFFF)) * 16777619u;
		return ((uint32_t) DSL_LIST << 28) | (h & 0x0FFFFFFF);
	}
	return 0;
}
static uint32_t dsl_virt_us(Emu* e, uint32_t addr) { return dsl_virt(e, addr, &dslUS); }
static uint32_t dsl_virt_eu(Emu* e, uint32_t addr) { return dsl_virt(e, addr, &dslEU); }
/* Card Detail up: its state, the black band of its button line, and not
 * the black of a fade (its background and the card fill the rest) */
static bool dsl_detail(Emu* s, const DslRelease* r) {
	if (dsl_screen(s, r) != DSL_DETAIL) return false;
	static const Probe band[3] = { { 60, 155, 0x000000 }, { 100, 155, 0x000000 }, { 140, 157, 0x000000 } };
	return som_probes(s, band, 3, 3, 8) && fb_lit(s, GBA_W * 140) >= 20000;
}
/* Map & Objective (DMSL-8): START (from the overworld), the menu's cursor up
 * to its first item, A; taken once the page has been up a while */
static const char* dsl_map(Emu* s, uint32_t* out, int w, int h, const DslRelease* r, int from) {
	aw_run(s, 0, 12);
	if (from == DSL_WALK) {
		aw_run(s, K_START, 4);
		for (int f = 0; f < 60 && dsl_screen(s, r) != DSL_MENU && !emu_cancelled(s); ++f) emu_frame(s, 0);
		if (dsl_screen(s, r) != DSL_MENU) return "no START menu";
		aw_run(s, 0, 8);
	}
	for (int t = 0; t < 12 && emu_read8(s, r->cursor) != 0 && !emu_cancelled(s); ++t) {
		aw_run(s, K_UP, 4);
		aw_run(s, 0, 8);
	}
	if (emu_read8(s, r->cursor) != 0) return "menu cursor not on Map & Objective";
	aw_run(s, K_A, 4);
	/* up, and faded in: the left panel (the place's picture and name, no
	 * marker) no brighter for 8 frames (indoors the page fades in over
	 * more than a second, outdoors in a few frames) */
	int up = 0, same = 0;
	uint32_t last = 0;
	for (int f = 0; f < 300 && !(up >= 20 && same >= 8) && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (emu_read8(s, r->screen) != 4 || emu_read8(s, r->mode) != 0x21) {
			up = same = 0;
			continue;
		}
		const uint32_t* fb = emu_fb(s);
		uint32_t sum = 0;
		for (int y = 40; y < 120; y += 2)
			for (int x = 4; x < 36; x += 2) {
				uint32_t p = fb[y * GBA_W + x];
				sum += ((p >> 16) & 0xFF) + ((p >> 8) & 0xFF) + (p & 0xFF);
			}
		same = up && sum == last ? same + 1 : 0;
		last = sum;
		++up;
	}
	if (!(up >= 20 && same >= 8) || dsl_dark(s)) return "no Map & Objective";
	/* "B Exit" (a 32x8 sprite at the left) and the marker's flashing red
	 * outline (a sprite of palette 3 over the marker) */
	static const SpriteRule hide[2] = { { 0, 124, 40, 140, 0, 1023, -1, 0, 0, 0 }, { 40, 16, 240, 144, 0, 1023, -1, 0x0008, 0, 0 } };
	return card_take(s, hide, 2, out, w, h);
}
static const char* dsl_compose(Emu* s, const void* state, uint32_t* out, int w, int h, const DslRelease* r) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int from = dsl_screen(s, r);
	if (from == DSL_WALK || from == DSL_MENU) return dsl_map(s, out, w, h, r, from);
	if (from != DSL_LIST && from != DSL_DUEL) return "not the card list or a duel";
	/* (the list takes no press for its first frames after a load) */
	aw_run(s, 0, 12);
	/* SELECT, again if it wasn't taken (just after a cursor move): it
	 * opens nothing else in the list or on the board */
	for (int t = 0; t < 4 && dsl_screen(s, r) == from && !emu_cancelled(s); ++t) {
		aw_run(s, K_SELECT, 4);
		aw_run(s, 0, 16);
	}
	/* SELECT did nothing (a message over the list, no card under the
	 * cursor in a duel): nothing new (DMSL-2) */
	if (dsl_screen(s, r) == from) return "no Card Detail";
	int still = 0;
	bool up = false;
	for (int f = 0; f < 240 && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if ((up = card_held(s, dsl_detail(s, r), &still))) break;
	}
	if (!up) return "no Card Detail";
	/* the button line's prompts ("B Exit", and "Scroll Text" for a long
	 * text: sprites along the bottom band) and the long text's arrow
	 * (an 8x8 sprite at the text box's lower right) */
	static const SpriteRule prompts[2] = { { 0, 144, 240, 160, 0, 1023, -1, 0, 0, 0 }, { 228, 104, 240, 118, 0, 1023, -1, 0, 0, 0 } };
	return card_take(s, prompts, 2, out, w, h);
}
static const char* dsl_compose_us(Emu* s, const void* state, uint32_t* out, int w, int h) { return dsl_compose(s, state, out, w, h, &dslUS); }
static const char* dsl_compose_eu(Emu* s, const void* state, uint32_t* out, int w, int h) { return dsl_compose(s, state, out, w, h, &dslEU); }

/* ---------------------------------------------- Duel Masters: Shadow of the Code
 *
 * The second screen (DMS-1 to DMS-4), as Kaijudo Showdown's above: the game's
 * own Card Details page for the card under the player's cursor, opened on the
 * hidden copy from the live state at every capture with SELECT (in a duel: the
 * hand, the mana zone, Summon/Cast; in a card list: a booster pack's, Deck
 * Management's), checked by its fixed pixels (the black panels: the name box,
 * the description box, the power and cost box) and taken once it has faded in
 * and held still, with its prompts (sprites: "< L" and "R >" at the top,
 * "B Back" at the bottom left) left out.
 *
 * The screens are told by their display registers, masked to the bits that
 * say which screen it is (BGxCNT's screen and character bases and priority;
 * DISPCNT's mode and layers), the same in both releases:
 *   duel   DISPCNT mode 0, BG0 BG1 on, BG2 BG3 off; BG0CNT 0x1F82, BG1CNT
 *          0x1E83 (every phase, both turns, the hand, Summon/Cast, the
 *          battle zone, from the first shield to the last)
 *   list   DISPCNT mode 0, BG3 off; 0x1F01 0x1E02 0x1D03 (a booster pack's,
 *          the prize pack's, Deck Management's)
 *   view   0x1F04 0x1E05 0x1D02   Card Details, wherever it's opened
 * (0x0200FAF4, read for this until Dec 9, 2026, is the music playing: a
 * duel's changes at its last shield, and the second screen went to the
 * logo there; found on the device.)
 * The hand's cursor is 0x03004768 (the slot, from 1; both releases), which with
 * the name bar under the zone (the card under the cursor) and, in the battle
 * zone, the camera's scroll and the evolve list's index 0x030013EC is the room
 * key. */
#define DMS_V_LIVE 0xF0000060 /* a card may be under a cursor: taken */
#define DMS_V_IDLE 0xF0000061 /* out of the duels and the card lists: the logo */
#define DMS_V_ROOM 0xF0000062 /* the screen and where its cursor is */
/* whose turn it is in a duel: 0 the player's, 1 the opponent's (the cheat
 * list's "Your Turn" writes 0 here; read in both releases) */
#define DMS_TURN 0x03001660
enum { DMS_NONE, DMS_DUEL, DMS_VIEW, DMS_LIST, DMS_THEIRS, DMS_BLANK };
static const Probe dmsView[8] = {
	/* the black panels, where no sprite of the page's text goes: the name
	 * box, the description box under its text, the stats box and the
	 * card's frame (three cards' pages compared) */
	{ 74, 18, 0x000000 }, { 210, 28, 0x000000 }, { 112, 34, 0x000000 }, { 220, 120, 0x000000 },
	{ 232, 136, 0x000000 }, { 70, 84, 0x000000 }, { 12, 120, 0x000000 }, { 10, 134, 0x000000 },
};
/* a BGxCNT's screen base, character base and priority (bits 0-3, 8-12) */
static bool dms_bg(uint16_t v, uint16_t want) {
	return (v & 0x1F0F) == (want & 0x1F0F);
}
static int dms_screen(Emu* e) {
	uint16_t b0 = emu_io16(e, 0x08), b1 = emu_io16(e, 0x0A), b2 = emu_io16(e, 0x0C), dc = emu_io16(e, 0x00);
	/* between two screens the game turns every layer off (DISPCNT 0x0000,
	 * about 30 frames each way): neither a duel nor anywhere else, so what
	 * the second screen shows stays (DMS-3: the game's own Card Details
	 * opened from the hand) */
	if ((dc & 0x1F00) == 0 || (dc & 0x0080)) return DMS_BLANK;
	/* Card Details, opened from a duel or a list */
	if (dms_bg(b0, 0x1F04) && dms_bg(b1, 0x1E05) && dms_bg(b2, 0x1D02)) return DMS_VIEW;
	/* the opponent's turn: nothing of the player's to show (DMS-4; found
	 * on the device, Dec 8, 2026) */
	if ((dc & 0x0F07) == 0x0300 && dms_bg(b0, 0x1F82) && dms_bg(b1, 0x1E83))
		return emu_read8(e, DMS_TURN) ? DMS_THEIRS : DMS_DUEL;
	/* a card list: its BG bases, in tile mode 0 with BG3 off; the scene
	 * after a duel's prize pack keeps the list's BG bases but draws its
	 * portraits in bitmap mode 4 with BG3 on (DISPCNT 0x1F44 against the
	 * lists' 0x1740; found on the device, Dec 8, 2026) */
	if ((dc & 0x0807) == 0 && dms_bg(b0, 0x1F01) && dms_bg(b1, 0x1E02) && dms_bg(b2, 0x1D03)) return DMS_LIST;
	return DMS_NONE;
}
static bool dms_view(Emu* s) {
	/* (not the black of a fade: the page's frame and card fill much of the
	 * rest) */
	return dms_screen(s) == DMS_VIEW && som_probes(s, dmsView, 8, 8, 8) && fb_lit(s, GBA_W * GBA_H) >= 5000;
}
static uint32_t dms_virt(Emu* e, uint32_t addr) {
	int sc = dms_screen(e);
	/* a card may be under the cursor: a duel and the card lists; the page
	 * itself open in the game isn't taken again (DMS-3) */
	if (addr == DMS_V_LIVE) return sc == DMS_DUEL || sc == DMS_LIST;
	if (addr == DMS_V_IDLE) return sc == DMS_NONE || sc == DMS_THEIRS;
	if (addr == DMS_V_ROOM) {
		uint32_t k = (uint32_t) sc << 28, h = 2166136261u;
		if (sc == DMS_DUEL) {
			/* the cursor's slot and the name bar's pixels (the card under it);
			 * in the battle zone, its camera (which turns to follow the
			 * cursor, still otherwise) and the evolve list's index (DMS-1;
			 * after a report from the device, Dec 9, 2026). The name bar is
			 * up only while BG1 shows its lower half (BG1VOFS 0x100: the
			 * hand, Summon/Cast; the battle zone's camera pans sideways, at
			 * 0): there, those rows hold creatures and the cursor's bracket,
			 * which move every few frames, and captures kept starting over,
			 * each called off on the device before it was done (DMS-1;
			 * found on the device, Dec 10, 2026) */
			if (emu_io16(e, 0x16) & 0x100)
				for (int y = 132; y < 142; ++y)
					for (int x = 8; x < 232; x += 2) h = (h ^ (emu_pixel(e, x, y) & 0xFFFFFF)) * 16777619u;
			h = (h ^ emu_io16(e, 0x12)) * 16777619u;
			h = (h ^ emu_io16(e, 0x14)) * 16777619u;
			h = (h ^ emu_io16(e, 0x16)) * 16777619u;
			h = (h ^ emu_read8(e, 0x030013EC)) * 16777619u;
			k |= (emu_read8(e, 0x03004768) << 16) | (h & 0xFFFF);
		} else if (sc == DMS_LIST) {
			/* the card's picture and statistics at the left */
			for (int y = 24; y < 148; y += 3)
				for (int x = 4; x < 100; x += 3) h = (h ^ (emu_pixel(e, x, y) & 0xFFFFFF)) * 16777619u;
			k |= h & 0xFFFFFF;
		}
		return k;
	}
	return 0;
}
static const char* dms_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int sc = dms_screen(s);
	if (sc != DMS_DUEL && sc != DMS_LIST) return "not a card screen";
	/* (the cursor glides to its place, and a press on the way does nothing) */
	aw_run(s, 0, 12);
	aw_run(s, K_SELECT, 3);
	/* (nothing changed 30 frames on: SELECT opened nothing) */
	if (!card_wait_view(s, dms_view, 30, 180)) return "no Card Details";
	/* its prompts, all sprites: "< L" (x 0 and 16) and "R >" (x 216 and
	 * 232) on the top row, "B Back" (x 3 and 35) at the bottom left */
	static const SpriteRule prompts[2] = {
		{ -8, -8, 240, 8, 0, 1023, -1, 0, 0, 0 },
		{ -8, 140, 48, 152, 0, 1023, -1, 0, 0, 0 },
	};
	return card_take(s, prompts, 2, out, w, h);
}

/* ---------------------------------------------------------- Yu-Gi-Oh! 7 Trials to Glory
 *
 * The second screen (YWC-1 to YWC-3; the logo YWC-4, YWC-8): the Card View (Detail) of the card
 * under the player's cursor, opened on the hidden copy as Eternal Duelist
 * Soul's is (eds_compose_for), from BG0CNT / BG1CNT alone: the duel
 * field 0x4007 0x4206, Card View 0x0087 0x4104, the lists (Deck select,
 * Deck mode, the banlist) 0x0004 0x0105. 0x03000330's high byte is 0x35
 * while the field is up (free, or a card's commands open) and 0x20 with
 * "End your turn?"; the info bar (its bottom rows) names the card in
 * white. Where the hidden copy's A does something else, nothing is taken. */
#define YW_V_LIVE 0xF0000050 /* a card's under a cursor (or in Card View): taken */
#define YW_V_IDLE 0xF0000051 /* out of the duels and the lists, or the opponent's turn: the logo */
#define YW_V_ROOM 0xF0000052 /* the screen and where its cursor is */
enum { YW_NONE, YW_FIELD, YW_VIEW, YW_LIST };
/* the two releases' addresses (the same engine, 0x10 apart: tools/romxref.py) */
typedef struct {
	uint32_t state; /* the duel's state byte */
	uint32_t list;  /* the list's cursor row */
} YwRelease;
static const YwRelease ywUS = { 0x0201A460, 0x02026AB0 };
static const YwRelease ywJP = { 0x0201A450, 0x02026AA0 };
static int yw_screen(Emu* e) {
	uint16_t bg0 = emu_io16(e, 0x08), bg1 = emu_io16(e, 0x0A);
	if (bg0 == 0x4007 && bg1 == 0x4206) return YW_FIELD;
	if (bg0 == 0x0087 && (bg1 == 0x4104 || bg1 == 0x0104)) return YW_VIEW; /* Japan's 0x0104 */
	if (bg0 == 0x0004 && bg1 == 0x0105) return YW_LIST;
	return YW_NONE;
}
static const Probe ywView[8] = {
	{ 239, 30, 0x424242 }, { 239, 50, 0x424242 }, { 239, 70, 0x424242 }, { 239, 100, 0x424242 },
	{ 239, 130, 0x424242 }, { 1, 20, 0x000000 }, { 1, 100, 0x000000 }, { 5, 159, 0xA5A5A5 },
};
static bool yw_view(Emu* s) {
	return yw_screen(s) == YW_VIEW && som_probes(s, ywView, 8, 8, 8);
}
/* the duel's state byte: 8 through the opponent's whole turn (YWC-8) */
static bool yw_opp_turn(const YwRelease* r, Emu* e) {
	return emu_read8(e, r->state) == 8;
}
/* not the player's free cursor: the turn being ended (6), the opponent's
 * turn (8). The Draw Phase (2, 3) is free: the cursor can go to the hand */
static bool yw_busy(const YwRelease* r, Emu* e) {
	int v = emu_read8(e, r->state);
	return v == 6 || v == 8;
}
static bool yw_field_up(Emu* e) {
	return (emu_read16(e, 0x03000330) & 0xFF00) == 0x3500;
}
static uint32_t yw_virt_for(const YwRelease* r, Emu* e, uint32_t addr) {
	int sc = yw_screen(e);
	if (addr == YW_V_LIVE) {
		if (sc == YW_FIELD) return !yw_busy(r, e) && yw_field_up(e) && ygo_bar_named(e);
		return sc != YW_NONE;
	}
	if (addr == YW_V_IDLE) return sc == YW_NONE || (sc == YW_FIELD && yw_opp_turn(r, e));
	if (addr == YW_V_ROOM) {
		uint32_t k = (uint32_t) sc << 28;
		if (sc == YW_FIELD) {
			uint32_t h = 2166136261u;
			for (int y = 151; y < 159; ++y)
				for (int x = 2; x < 120; ++x) h = (h ^ (emu_pixel(e, x, y) & 0xFFFFFF)) * 16777619u;
			h = (h ^ emu_read8(e, r->state)) * 16777619u; /* a capture again once the state settles */
			k |= (h & 0x0FFFFFFF);
		} else if (sc == YW_LIST) k |= emu_read8(e, r->list);
		return k;
	}
	return 0;
}
static bool yw_wait_view(Emu* s, int max) {
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (card_held(s, yw_view(s), &still)) return true;
	}
	return false;
}
static const char* yw_compose_for(const YwRelease* r, Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int sc = yw_screen(s);
	if (sc == YW_NONE) return "not a card screen";
	if (sc != YW_VIEW) {
		aw_run(s, 0, sc == YW_LIST ? 30 : 12); /* the cursor glides to its place (a list scrolls) */
		if (sc == YW_FIELD && (yw_busy(r, s) || !yw_field_up(s) || !ygo_bar_named(s))) return "map button did nothing";
		/* A: the card's commands (Card View chosen), or the list's command
		 * bar (Detail chosen); with them already up, A opens the page. The
		 * field's first A can be lost to a banner (the turn's "Main Phase"),
		 * so up to four; a list's are exactly two (a third would go into
		 * Deck mode's first card from Deck select). A press that leaves the
		 * screen starts the page fading in, or is something else, which
		 * yw_wait_view gives up on. */
		for (int n = 0; n < (sc == YW_FIELD ? 4 : 2); ++n) {
			aw_tap(s, K_A, 1);
			aw_run(s, 0, sc == YW_LIST ? 30 : 12);
			if (yw_screen(s) != sc) break;
		}
	}
	if (!yw_view(s) && !yw_wait_view(s, 60)) return "Card View didn't open";
	if (emu_cancelled(s)) return "called off";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}
static uint32_t yw_virt_us(Emu* e, uint32_t addr) {
	return yw_virt_for(&ywUS, e, addr);
}
static uint32_t yw_virt_jp(Emu* e, uint32_t addr) {
	return yw_virt_for(&ywJP, e, addr);
}
static const char* yw_compose_us(Emu* s, const void* state, uint32_t* out, int w, int h) {
	return yw_compose_for(&ywUS, s, state, out, w, h);
}
static const char* yw_compose_jp(Emu* s, const void* state, uint32_t* out, int w, int h) {
	return yw_compose_for(&ywJP, s, state, out, w, h);
}

/* ---------------------------------------------------------- Zoids: Legacy
 *
 * The second screen, from zl_compose on the hidden copy:
 *  - walking about (ZL-1): the map screen (SELECT), whole, its marker's
 *    spin a loop of 16 frames, without the line in the box under it (the
 *    game's prompt) or the town list's cursor (captureHide);
 *  - in the past (ZL-7), where SELECT says the map can't be seen: that
 *    message's text box alone (BG3), once it's written out, in the middle
 *    on dark grey;
 *  - a Zoid choosing in a battle (ZL-8): its Status (R), whole.
 * While a battle plays out (ZL-3) the logo (combat), and what was shown
 * before is forgotten (menu). What the game is doing comes from zl_virt:
 * a mode byte (2 in the story's battles, 1 its scenes) and the place byte
 * 3 after it (0 on the title), a word that's the battle's task list in
 * every battle, the menu window up (0x03005E00) and the map Zeru is on;
 * the map screen is told by its pixels. (The routine in front, a word in
 * one of the game's task slots, isn't used: after RESUME A GAME that slot
 * keeps the title's.) Each release's addresses: ZlRegion. */
typedef struct {
	char region;
	uint32_t mode;   /* the mode byte; the place 3 after it */
	uint32_t battle; /* holds ZL_BATTLE_ON through every battle */
	uint32_t mapNo;  /* the map Zeru is on (a halfword) */
	uint8_t zoidW;   /* a Zoid's menu's width (its window at 00 11) */
} ZlRegion;
#define ZL_WINDOW 0x03005E00 /* the menu window up: x, y, 00 06, width, height (16 bits) */
#define ZL_BATTLE_ON 0x03005B74
static const ZlRegion zlRegions[] = {
	{ 'E', 0x02030664, 0x02032E8C, 0x0202ECF4, 10 },
	/* (the mode byte and the map number by romxref; the battle's word near
	 * the USA's, checked in its battles) */
	{ 'J', 0x0202FDB0, 0x02032584, 0x0202E4C0, 8 },
};
static const ZlRegion* zl_r(Emu* e) {
	return &zlRegions[e->gameCode[3] == 'J' ? 1 : 0];
}
#define ZL_V_LIVE 0xF0000060   /* 1 where a picture is taken: walking about (zl_free) or a Zoid choosing */
#define ZL_V_MAP 0xF0000061    /* 1 with the map screen up */
#define ZL_V_FORGET 0xF0000062 /* 1 on the title, or a battle playing out: what was shown goes (ZL-3, ZL-4) */
#define ZL_V_PLAYOUT 0xF0000063 /* 1 in a battle, no Zoid choosing: the logo (ZL-3) */
#define ZL_V_PLACE 0xF0000064  /* the byte 3 after the mode: changes with the place (ZL-1's early capture) */
#define ZL_V_MAPNO 0xF0000065  /* the map Zeru is on (ZL-7's early capture) */
#define ZL_V_CHOOSE 0xF0000066 /* 1 with a Zoid choosing (ZL-8) */
/* the past (ZL-7), where the game has no map: the Past Overworld (map 64)
 * and the Empire Capital there (58 to 62: its streets and buildings; the
 * same numbers in both releases) */
static bool zl_past(Emu* e) {
	uint16_t m = emu_read16(e, zl_r(e)->mapNo);
	return m == 64 || (m >= 58 && m <= 62);
}
static bool zl_battle(Emu* e) {
	const ZlRegion* r = zl_r(e);
	return emu_read32(e, r->battle) == ZL_BATTLE_ON || emu_read8(e, r->mode) == 2;
}
/* the window up is one of choosing a Zoid's move (ZL-8): its menu, or the
 * turn's own in random battles (both at 00 11; so is the story's battles'
 * opening menu, in Japan as wide as a Zoid's: a byte, 1 at every opening
 * menu, 0 at the others, tells it apart), the turn's menu in the story's,
 * the weapons, Decide/Cancel, the Status */
#define ZL_OPENING 0x0300567E
static bool zl_choose_window(Emu* e) {
	uint8_t x = emu_read8(e, ZL_WINDOW), y = emu_read8(e, ZL_WINDOW + 1);
	return (x == 0x00 && y == 0x11 && emu_read8(e, ZL_OPENING) == 0) || (x == 0x40 && y == 0x11) || (x == 0x42 && y == 0x1A) ||
	       (x == 0x42 && y == 0x18) || (x == 0x16 && y == 0x19) || (x == 0x1E && y == 0x13);
}
static bool zl_choosing(Emu* e) {
	return zl_battle(e) && zl_choose_window(e);
}
/* the title and its menu: no battle, the mode and the place 0 (walking
 * about the place is set; name entry and the opening are scenes, mode 1) */
static bool zl_title(Emu* e) {
	const ZlRegion* r = zl_r(e);
	return !zl_battle(e) && emu_read8(e, r->mode) == 0 && emu_read8(e, r->mode + 3) == 0;
}
/* walking about: no battle, no story scene, not the title */
static bool zl_free(Emu* e) {
	return !zl_battle(e) && emu_read8(e, zl_r(e)->mode) == 0 && !zl_title(e);
}
static bool zl_map_up(Emu* s);
static uint32_t zl_virt(Emu* e, uint32_t addr) {
	const ZlRegion* r = zl_r(e);
	switch (addr) {
	case ZL_V_LIVE: return zl_free(e) || zl_choosing(e);
	case ZL_V_MAP: return zl_map_up(e);
	case ZL_V_FORGET: return zl_title(e) || (zl_battle(e) && !zl_choosing(e));
	case ZL_V_PLAYOUT: return zl_battle(e) && !zl_choosing(e);
	case ZL_V_PLACE: return emu_read8(e, r->mode + 3);
	case ZL_V_MAPNO: return emu_read16(e, r->mapNo);
	case ZL_V_CHOOSE: return zl_choosing(e);
	}
	return 0;
}

/* the map screen's fixed pixels (ZL-1): the panels' dark edges, the list's
 * and the box's light green at their right ends (clear of any town's
 * name), the sea at the map's top corners: the same in both releases */
static const Probe zlMap[8] = { { 239, 0, 0x424242 }, { 129, 0, 0x424242 }, { 128, 128, 0x424242 }, { 238, 60, 0xE7F7D6 },
                                { 238, 120, 0xE7F7D6 }, { 235, 140, 0xE7F7D6 }, { 2, 2, 0x004AFF }, { 126, 2, 0x004AFF } };
#define ZL_BOX_FILL 0xE7F7D6 /* the boxes' light green */
static bool zl_map_up(Emu* s) {
	return som_probes(s, zlMap, 8, 7, 8);
}
static void zl_copy(Emu* s, uint32_t* out, int w, int h) {
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
}
/* (0xRRGGBB to the frame buffer's bytes R, G, B) */
static uint32_t zl_px(uint32_t rgb) {
	return 0xFF000000u | (rgb >> 16 & 0xFF) | (rgb & 0xFF00) | (rgb & 0xFF) << 16;
}

/* ZL-1: the map, 16 frames 3 apart (the marker's spin), the box under the
 * list emptied: inside its edges (x 2-237, rows 131-158) the light green */
static const char* zl_map(Emu* s, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	if (zl_map_up(s)) return "screen already looks like the map"; /* (open in the game: ZL-2) */
	aw_run(s, K_SELECT, 4);
	int f = 0;
	while (f < 60 && !zl_map_up(s)) emu_frame(s, 0), ++f;
	if (!zl_map_up(s)) return "map screen did not appear";
	aw_run(s, 0, 6); /* (drawn at once; a few frames for the sprites) */
	if (emu_cancelled(s)) return "called off";
	int n = *nOut < 16 ? *nOut : 16;
	for (int i = 0; i < n; ++i) {
		if (i) aw_run(s, 0, 3);
		if (!zl_map_up(s)) return "the map closed";
		zl_copy(s, out[i], w, h);
		for (int y = 131; y <= 158 && y < h; ++y)
			for (int x = 2; x <= 237 && x < w; ++x) out[i][y * w + x] = zl_px(ZL_BOX_FILL);
	}
	*nOut = n;
	*step = 3;
	return NULL;
}

/* the arrow at the end of a written-out message: a sprite, tile 1001 */
static bool zl_arrow(Emu* s) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a2 = emu_read16(s, 0x07000004 + i * 8);
		if ((a0 & 0x0300) != 0x0200 && (a0 & 0xFF) < 160 && (a2 & 0x3FF) == 1001) return true;
	}
	return false;
}
/* ZL-7: SELECT in the past brings up the game's message; once it's written
 * out (its arrow up), its box (BG3, rows 96-159, the whole width; the
 * arrow a sprite) alone, in the middle on dark grey */
#define ZL_MSG_Y 96
#define ZL_MSG_H 64
static const char* zl_message(Emu* s, uint32_t* out, int w, int h) {
	aw_run(s, K_SELECT, 4);
	int f = 0;
	while (f < 300 && !zl_arrow(s)) emu_frame_blind(s, 0), ++f;
	if (!zl_arrow(s)) return "the message didn't come up";
	if (emu_cancelled(s)) return "called off";
	/* (its frame's edges: dark grey at the top rows, then grey, then the
	 * light green) */
	void* st = malloc(emu_state_size(s));
	if (!st) return "out of memory";
	if (!emu_state_save(s, st)) {
		free(st);
		return "state save failed";
	}
	emu_layers(s, 0x08);
	emu_state_load(s, st);
	emu_frame(s, 0);
	static const Probe box[4] = { { 120, ZL_MSG_Y, 0x424242 }, { 120, ZL_MSG_Y + 2, 0x8C8C84 }, { 120, ZL_MSG_Y + 3, 0xE7F7D6 },
	                              { 238, ZL_MSG_Y + 40, 0xE7F7D6 } };
	bool ok = som_probes(s, box, 4, 4, 8);
	for (int i = 0; i < w * h; ++i) out[i] = SCREEN_GREY;
	int y0 = (h - ZL_MSG_H) / 2, x0 = (w - GBA_W) / 2;
	for (int y = 0; ok && y < ZL_MSG_H; ++y) {
		if (y0 + y < 0 || y0 + y >= h) continue;
		for (int x = 0; x < GBA_W; ++x)
			if (x0 + x >= 0 && x0 + x < w) out[(y0 + y) * w + x0 + x] = emu_fb(s)[(ZL_MSG_Y + y) * GBA_W + x] | 0xFF000000;
	}
	emu_layers(s, 0x1F);
	emu_state_load(s, st);
	free(st);
	return ok ? NULL : "not the message box";
}

/* ZL-8: the Status (R) of the Zoid choosing. The window at ZL_WINDOW is the
 * last one opened, not the one up: B from the Status back to the Zoid's menu
 * leaves it 1E 13 (and B from Decide leaves 16 19). The Status is up when
 * that's 1E 13 and BG0 is scrolled to its rows (BG0VOFS 0x181; 0x68 at the
 * menus). So: R; if no Status comes up (in the weapons or Decide), B and R
 * again, a few times; B at a Zoid's menu does nothing */
#define ZL_STATUS_VOFS 0x181
static bool zl_status_up(Emu* s) {
	return emu_read8(s, ZL_WINDOW) == 0x1E && emu_read8(s, ZL_WINDOW + 1) == 0x13 &&
	       (emu_io16(s, 0x12) & 0x1FF) == ZL_STATUS_VOFS;
}
static const char* zl_status(Emu* s, uint32_t* out, int w, int h) {
	for (int i = 0; i < 5 && !zl_status_up(s); ++i) {
		if (i) {
			aw_tap(s, K_B, 1);
			aw_run(s, 0, 12);
		}
		aw_run(s, K_R, 4);
		int f = 0;
		while (f < 14 && !zl_status_up(s)) emu_frame_blind(s, 0), ++f;
		if (emu_cancelled(s)) return "called off";
	}
	if (!zl_status_up(s)) return "R didn't bring up a Status";
	aw_run(s, 0, 16); /* (its numbers and the Zoid drawn) */
	if (emu_cancelled(s)) return "called off";
	if (!zl_status_up(s)) return "the Status closed";
	zl_copy(s, out, w, h);
	return NULL;
}

static const char* zl_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	int max = *nOut;
	*nOut = 1;
	*step = 1;
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (zl_battle(s)) return zl_choosing(s) ? zl_status(s, out[0], w, h) : "the battle playing out";
	if (!zl_free(s)) return "not walking about";
	if (zl_past(s)) return zl_message(s, out[0], w, h);
	*nOut = max;
	return zl_map(s, out, nOut, step, w, h);
}

/* ---------------------------------------------------------- Harvest Moon: Friends of Mineral Town
 *
 * The second screen (HM-1, HM-2): the town map (L+START), opened on the
 * shadow core from the live state at every capture, its pointing glove
 * moved onto the player's head (so the text box under the map says which
 * part of the valley that is) and then left out of the picture. Where L+START
 * opens nothing (a conversation, an event, a menu), the capture fails and the
 * last map stays (HM-3).
 *
 * HM_MODE is the game's mode (0x78 from the opening through the title and
 * the naming screens, 0 at power-on; walking about 0x37, other values in
 * scenes). The game's own data (the clock, money, the area number) sits
 * 0x2834 higher once a battery save has been loaded, so nothing here reads
 * it. The map's sprites: the glove tile 200 in palette 5, the player's head
 * tile 204 in palette 6 (16x16 both; every release). */
#define HM_MODE 0x02000012
#define HM_MODE_TITLE 0x78
#define HM_V_TITLE 0xF0000001 /* 1 on the title, its opening, the naming screens (mode 0x78; not 0,
                                 * which an area change passes through for a frame) */
#define HM_GLOVE_TILE 200
#define HM_GLOVE_PAL 5
#define HM_HEAD_TILE 204
#define HM_HEAD_PAL 6
#define HM_DRAWN 3 /* the frames drawn at the end of a capture */
static uint32_t hm_virt(Emu* e, uint32_t addr) {
	if (addr != HM_V_TITLE) return 0;
	return emu_read8(e, HM_MODE) == HM_MODE_TITLE;
}

/* the town map is up: its display (window 1 on) and BG3, the map picture */
static bool hm_map_up(Emu* s) {
	return emu_io16(s, 0x00) == 0x7F40 && emu_io16(s, 0x0E) == 0x1E40;
}

/* the first shown sprite with this tile and palette: its x, y */
static bool hm_find(Emu* s, int tile, int pal, int* x, int* y) {
	static uint16_t oam[512];
	emu_oam_read(s, oam);
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = oam[i * 4], a1 = oam[i * 4 + 1], a2 = oam[i * 4 + 2];
		if ((a0 & 0x0300) == 0x0200 || (a2 & 0x3FF) != tile || (a2 >> 12) != pal) continue;
		*x = a1 & 0x1FF, *y = a0 & 0xFF;
		if (*x >= 256) *x -= 512;
		if (*y >= 160) *y -= 256;
		return true;
	}
	return false;
}

/* the glove's fingertip, 24.8 x then y, is kept in a word pair whose place
 * isn't fixed (0x02005B68 in a new game, 0x02002620 in one continued from
 * a save): found by its value, the fingertip under the glove sprite */
static uint32_t hm_glove_var(Emu* s, int gx, int gy) {
	size_t n = 0;
	const uint8_t* ram = emu_memory(s, 2, &n);
	if (!ram) return 0;
	uint32_t want_x = (uint32_t)(gx + 15) << 8, want_y = (uint32_t)(gy + 5) << 8;
	for (size_t i = 0; i + 8 <= n; i += 4) {
		uint32_t x, y;
		memcpy(&x, ram + i, 4);
		if (x != want_x) continue;
		memcpy(&y, ram + i + 4, 4);
		if (y == want_y) return 0x02000000u + (uint32_t)i;
	}
	return 0;
}

/* the Farm Map is up: BG1 to 3 only, their controls as it sets them (walking about has BG0 and others) */
static bool hm_farm_up(Emu* s) {
	return emu_io16(s, 0x00) == 0x1E40 && emu_io16(s, 0x0A) == 0xD440 && emu_io16(s, 0x4C) == 0;
}

/* the toggle's other view (HM-7): START, the icon bar's fourth icon, the Farm Map. It scrolls over a field the
 * screen is a window onto (BG1's scroll, 4 pixels a frame, as far as 240 across and 192 down): the screens are
 * taken along its left edge top to bottom, then back up its right, each put where its scroll says, and the
 * whole shrunk (area average) into the 240x160 box with black round it. No sprites (its arrows, the heads). */
#define HM_FARM_MAX 1024
static const char* hm_farm(Emu* s, uint32_t* out, int w, int h) {
	BIG(uint32_t, canvas, HM_FARM_MAX * HM_FARM_MAX);
	if (!canvas) return "out of memory"; /* (no memory for it: issue #140) */
	if (emu_io16(s, 0x4C) != 0 || !(emu_io16(s, 0x00) & 0x0F00) || hm_map_up(s) || hm_farm_up(s)) return "map button did nothing";
	const SpriteRule all[1] = { { -512, -256, 511, 255, 0, 1023, -1, 0, 0, 0 } };
	emu_hide_sprites(s, all, 1);
	/* the icon bar, its fourth icon (the cursor starts on the first: the bar's up check is the map itself) */
	emu_frame_blind(s, K_START);
	emu_frame_blind(s, K_START);
	for (int i = 0; i < 40; ++i) emu_frame_blind(s, 0);
	for (int n = 0; n < 3; ++n) {
		emu_frame_blind(s, K_RIGHT);
		emu_frame_blind(s, K_RIGHT);
		for (int i = 0; i < 12; ++i) emu_frame_blind(s, 0);
	}
	emu_frame_blind(s, K_A);
	emu_frame_blind(s, K_A);
	int f = 0;
	while (f < 200 && !hm_farm_up(s)) emu_frame_blind(s, 0), ++f;
	if (f >= 200) {
		emu_hide_sprites(s, NULL, 0);
		return "map screen did not appear";
	}
	for (int i = 0; i < 20; ++i) emu_frame_blind(s, 0);
	/* to the top left corner, then the extent: how far it goes right and down */
	for (int i = 0; i < 80; ++i) emu_frame_blind(s, K_LEFT | K_UP);
	for (int i = 0; i < 90; ++i) emu_frame_blind(s, K_RIGHT);
	int maxX = emu_io16(s, 0x14) & 0x1FF;
	for (int i = 0; i < 90; ++i) emu_frame_blind(s, K_DOWN);
	int maxY = emu_io16(s, 0x16) & 0x1FF;
	int cw = maxX + GBA_W, ch = maxY + GBA_H;
	if (emu_cancelled(s)) {
		emu_hide_sprites(s, NULL, 0);
		return "called off";
	}
	if (cw > HM_FARM_MAX || ch > HM_FARM_MAX || cw < GBA_W || ch < GBA_H) {
		emu_hide_sprites(s, NULL, 0);
		return "the Farm Map's size isn't one we know";
	}
	memset(canvas, 0, (size_t) cw * (size_t) ch * sizeof canvas[0]);
	for (int i = 0; i < 120; ++i) emu_frame_blind(s, K_LEFT | K_UP); /* (back at the top left) */
	/* columns no more than 200 pixels apart from the left to the right edge, each swept up or down in stops no more than 100 pixels
	 * apart (the screen is 240 by 160: they overlap); the scroll is read back each time, so nothing here relies on its speed */
	int cols = (maxX + 199) / 200 + 1;
	for (int ci = 0; ci < cols && !emu_cancelled(s); ++ci) {
		int wantX = cols > 1 ? maxX * ci / (cols - 1) : 0, g = 0;
		while (g < 120 && (int) (emu_io16(s, 0x14) & 0x1FF) != wantX) {
			int cur = (int) (emu_io16(s, 0x14) & 0x1FF);
			emu_frame_blind(s, cur < wantX ? K_RIGHT : K_LEFT), ++g;
			if (g > 3 && ((int) (emu_io16(s, 0x14) & 0x1FF) - cur) * (cur < wantX ? 1 : -1) <= 0) break; /* (can't go further) */
		}
		bool down = (ci % 2) == 0; /* (the first column is swept down from the top, the next up from the bottom) */
		for (int stop = 0; stop < 40; ++stop) {
			for (int i = 0; i < 2; ++i) emu_frame(s, 0);
			int x = emu_io16(s, 0x14) & 0x1FF, y = emu_io16(s, 0x16) & 0x1FF;
			for (int r = 0; r < GBA_H && y + r < ch; ++r)
				for (int c = 0; c < GBA_W && x + c < cw; ++c) canvas[(size_t) (y + r) * cw + x + c] = emu_fb(s)[r * GBA_W + c];
			if (emu_cancelled(s) || (down ? y >= maxY : y <= 0)) break;
			int want = down ? (y + 100 < maxY ? y + 100 : maxY) : (y > 100 ? y - 100 : 0);
			g = 0;
			while (g < 60 && (int) (emu_io16(s, 0x16) & 0x1FF) != want) {
				int cy = (int) (emu_io16(s, 0x16) & 0x1FF);
				if (down ? cy >= want : cy <= want) break;
				emu_frame_blind(s, down ? K_DOWN : K_UP), ++g;
			}
		}
	}
	emu_hide_sprites(s, NULL, 0);
	if (emu_cancelled(s)) return "called off";
	if (!hm_farm_up(s)) return "the Farm Map went away";
	/* the whole into the box: area average, centred */
	int bw = w < GBA_W ? w : GBA_W, bh = h < GBA_H ? h : GBA_H;
	double sc = (double) bw / cw < (double) bh / ch ? (double) bw / cw : (double) bh / ch;
	int ow = (int) (cw * sc), oh = (int) (ch * sc);
	if (ow < 1) ow = 1;
	if (oh < 1) oh = 1;
	for (int i = 0; i < w * h; ++i) out[i] = 0xFF000000;
	int ox = (bw - ow) / 2, oy = (bh - oh) / 2;
	for (int dy = 0; dy < oh; ++dy) {
		int sy0 = dy * ch / oh, sy1 = (dy + 1) * ch / oh;
		if (sy1 <= sy0) sy1 = sy0 + 1;
		for (int dx = 0; dx < ow; ++dx) {
			int sx0 = dx * cw / ow, sx1 = (dx + 1) * cw / ow;
			if (sx1 <= sx0) sx1 = sx0 + 1;
			unsigned a = 0, b = 0, c = 0, n = 0;
			for (int sy = sy0; sy < sy1; ++sy)
				for (int sx = sx0; sx < sx1; ++sx) {
					uint32_t p = canvas[(size_t) sy * cw + sx];
					a += p & 0xFF, b += (p >> 8) & 0xFF, c += (p >> 16) & 0xFF, ++n;
				}
			out[(oy + dy) * w + ox + dx] = 0xFF000000u | (c / n) << 16 | (b / n) << 8 | (a / n);
		}
	}
	return NULL;
}

static bool hm_alt_here(Emu* live) {
	return emu_read8(live, HM_MODE) != HM_MODE_TITLE;
}

static const char* hm_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (mapcap_alt_view()) return hm_farm(s, out, w, h);
	/* (open in the game already: as it is, the glove moved back) */
	if (!hm_map_up(s)) {
		/* going from one area to the next (a mosaic out, the backgrounds
		 * off while the next loads, a mosaic in: nearly 2 seconds walking)
		 * the map won't open: a quick failure, which game.c retries at the
		 * usual interval rather than backing off (HM-1) */
		if (emu_io16(s, 0x4C) != 0 || !(emu_io16(s, 0x00) & 0x0F00)) return "map button did nothing";
		emu_frame_blind(s, K_L);
		emu_frame_blind(s, K_L);
		emu_frame_blind(s, K_L | K_START);
		emu_frame_blind(s, K_L | K_START);
		/* the map's mosaic starts 2 frames after L+START; nothing by 6 is
		 * a conversation, an event, a menu: quick, as above (HM-3) */
		for (int i = 0; i < 6 && emu_io16(s, 0x4C) == 0 && !hm_map_up(s); ++i) emu_frame_blind(s, 0);
		if (emu_io16(s, 0x4C) == 0 && !hm_map_up(s)) return "map button did nothing";
	}
	/* a mosaic out, the map built, a mosaic in (about 70 frames), undrawn:
	 * the glove takes no input before the mosaic's end */
	int f = 0;
	while (f < 150 && !(hm_map_up(s) && emu_io16(s, 0x4C) == 0)) emu_frame_blind(s, 0), ++f;
	if (f >= 150) return "map screen did not appear";
	emu_frame_blind(s, 0);
	/* the glove's fingertip (its right end, 5 rows down) onto the middle
	 * of the head: put there, 2 pixels short, then RIGHT for a frame (the
	 * text box follows the glove only when it's moved); if its place in
	 * RAM isn't found, steered there (2 pixels a frame) */
	int gx, gy, hx, hy;
	if (!hm_find(s, HM_HEAD_TILE, HM_HEAD_PAL, &hx, &hy)) return "no head on the map";
	if (!hm_find(s, HM_GLOVE_TILE, HM_GLOVE_PAL, &gx, &gy)) return "no glove on the map";
	uint32_t var = hm_glove_var(s, gx, gy);
	if (var) {
		emu_write32(s, var, (uint32_t)(hx + 5) << 8);
		emu_write32(s, var + 4, (uint32_t)(hy + 7) << 8);
		emu_frame_blind(s, K_RIGHT);
	} else {
		for (f = 0; f < 200; ++f) {
			if (!hm_find(s, HM_GLOVE_TILE, HM_GLOVE_PAL, &gx, &gy)) return "no glove on the map";
			int dx = hx - 8 - gx, dy = hy + 2 - gy;
			if (dx >= -1 && dx <= 1 && dy >= -1 && dy <= 1) break;
			uint32_t k = (dx < -1 ? K_LEFT : dx > 1 ? K_RIGHT : 0) | (dy < -1 ? K_UP : dy > 1 ? K_DOWN : 0);
			emu_frame_blind(s, k);
		}
	}
	/* the text box redrawn for the new place (2 frames); the glove left out */
	const SpriteRule glove[1] = { { -512, -256, 511, 255, HM_GLOVE_TILE, HM_GLOVE_TILE + 3, -1, 1u << HM_GLOVE_PAL, 0 } };
	emu_hide_sprites(s, glove, 1);
	for (int i = 0; i < HM_DRAWN; ++i) emu_frame(s, 0);
	bool up = hm_map_up(s);
	emu_hide_sprites(s, NULL, 0);
	if (!up) return "the map went away";
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	return NULL;
}

/* ---------------------------------------------------------- Golden Sun
 *
 * The second screen: the Status screen (SELECT's menu, its last icon, A),
 * opened on the shadow core from the live state at every capture, one
 * page per party member (RIGHT turns to the next, round to the first),
 * shown in turn 5 seconds each (GS-1, GS-2). The window colour is the
 * player's choice (the game's settings), so the screens are told apart by
 * memory, not pixels:
 *   GS_FMENU  1 while SELECT's menu or one of its screens is up, else 0
 *             (walking about, in a battle, on the title)
 *   GS_SCREEN 1 while one of the menu's screens (Psynergy, Item, Status)
 *             is up, else 0
 * The menu always opens on its first icon, and its last is Status (LEFT
 * from the first wraps to it), so reaching it by LEFT needs no count of
 * the icons (Djinn come later). Nothing in memory tells the Status from
 * the Psynergy and Item screens (0x03001B62, read before, is a slot of the
 * windows' table and reads one window behind after some battles), so a
 * screen already open is backed out of and the Status opened afresh.
 *
 * In a battle (GS-7), while the player chooses what to do, the battle's
 * own Status (the party menu: Fight, Flee, Status) of the one choosing:
 * B back to the party menu, LEFT to Status, A, R to that character.
 *   GS_INPUT  5 while the player chooses (the menus, the Status), else 0
 *   GS_BSCENE 0x5F walking about and on the title (0xFF for a moment going
 *             through a doorway); in a battle 3 while
 *             it plays out, 6 on its Status, 255 in its menus
 *   GS_BMENU  0 in the party menu, 2 in a character's menu, 3 on the Status
 *             (GS_BSCENE reads 6 or 7 there: not used for it)
 *   GS_WHO    the character choosing (0 the first)
 * The title: its emblem (GS_V_TITLE). */
#define GS_FMENU 0x02030172
#define GS_SCREEN 0x02030E64
#define GS_INPUT 0x0300037A
#define GS_BSCENE 0x03001812
#define GS_BMENU 0x030017C3
/* (Germany: those two 0x10 higher, the others where they are) */
#define GS_GER(e) ((e)->gameCode[3] == 'D' ? 0x10u : 0u)
#define GS_WHO 0x02030343
#define GS_PAGES 8
#define GS_V_TITLE 0xF0000040
#define GS_V_FORGET 0xF0000041 /* the title, or a battle not at the player's choice:
                                * the pictures from before go (GS-4, GS-8) */
static const Probe gsTitle[8] = { { 150, 50, 0x844A29 }, { 165, 53, 0x945A29 }, { 134, 57, 0x734A29 }, { 149, 57, 0xBD734A },
                                  { 164, 60, 0xB5734A }, { 64, 63, 0x8C6B4A }, { 79, 63, 0x9C6339 }, { 94, 63, 0x9C6B4A } };
static uint32_t gs_virt(Emu* e, uint32_t addr) {
	bool title = som_probes(e, gsTitle, 8, 7, 8);
	if (addr == GS_V_TITLE) return title;
	if (addr == GS_V_FORGET) return title || (emu_read8(e, GS_BSCENE + GS_GER(e)) < 0x5F && emu_read8(e, GS_INPUT) != 5); /* (0xFF going through a doorway too: not a battle) */
	return 0;
}

static bool gs_walking(Emu* s) {
	return emu_read8(s, GS_FMENU) == 0 && emu_read8(s, GS_SCREEN) == 0;
}
static bool gs_menu(Emu* s) {
	return emu_read8(s, GS_FMENU) == 1 && emu_read8(s, GS_SCREEN) == 0;
}
/* one of the menu's screens: the Status, when reached by its icon */
static bool gs_status(Emu* s) {
	return emu_read8(s, GS_FMENU) == 1 && emu_read8(s, GS_SCREEN) == 1;
}
/* a battle's party menu, settled (a character's menu passes through 0
 * on the way back to the one before) */
static bool gs_party_menu(Emu* s) {
	int still = 0;
	for (int f = 0; f < 60 && still < 16; ++f) {
		emu_frame_blind(s, 0);
		still = emu_read8(s, GS_BMENU + GS_GER(s)) == 0 ? still + 1 : 0;
	}
	return still >= 16;
}

/* runs up to n frames (not drawn) until up(s) */
static bool gs_wait(Emu* s, bool (*up)(Emu*), int n) {
	for (int f = 0; f < n && !up(s); ++f) emu_frame_blind(s, 0);
	return up(s);
}

/* The battle's Status without its help line (GS-7): "Use the L & R
 * buttons to switch between characters." at 120-152 in the window under
 * the stats (the character's figure ends above it); its letters (white,
 * with black shadows) take the window's colour on their row (x 231,
 * inside its right edge). */
static void gs_no_help(uint32_t* px, int w) {
	if (w < GBA_W) return;
	for (int y = 120; y <= 152; ++y) {
		uint32_t* row = &px[y * w];
		uint32_t bg = row[231];
		if ((bg & 0xFFFFFF) == 0 || (bg & 0xFFFFFF) == 0xFFFFFF) continue;
		for (int x = 4; x < 231; ++x) {
			uint32_t c = row[x] & 0xFFFFFF;
			if (c == 0 || c == 0xFFFFFF) row[x] = bg;
		}
	}
}

/* The Status from walking about without its top-right box (GS-1: the L-R:
 * Rearrange / A: Details prompt): black, as between the game's windows.
 * The box is found by its frame (a black column, then dark grey and white)
 * on line 20 and its bottom (black, then the next box's dark grey) below;
 * left as it is if not found. */
static void gs_no_prompt_box(uint32_t* px, int w) {
	if (w < GBA_W) return;
	int x0 = -1, y1 = -1;
	for (int x = 80; x < 160 && x0 < 0; ++x) {
		uint32_t a = px[20 * w + x - 1] & 0xFFFFFF, b = px[20 * w + x] & 0xFFFFFF, c = px[20 * w + x + 1] & 0xFFFFFF;
		if (a == 0 && b == 0x525252 && c == 0xFFFFFF) x0 = x;
	}
	if (x0 < 0) return;
	for (int y = 24; y < 60 && y1 < 0; ++y) {
		uint32_t a = px[y * w + x0 + 20] & 0xFFFFFF, b = px[(y + 1) * w + x0 + 20] & 0xFFFFFF;
		if (a == 0 && b == 0x525252) y1 = y;
	}
	if (y1 < 0) return;
	for (int y = 0; y <= y1; ++y) {
		for (int x = x0; x < GBA_W; ++x) px[y * w + x] = 0xFF000000;
	}
}

/* The hand cursor, left out of the Status pictures (GS-1, GS-7, GS2-1):
 * a 16x16 sprite by the walking Status's party row (at the member picked)
 * or by the battle Status's name; told by its size and place, not its
 * tile (the menus' tiles are handed out as they open) */
#define GS_HAND_SHAPE (1u << 1) /* (shape 0, size 1: 16x16) */
static const SpriteRule gsHandWalk = { -16, -16, 104, 40, 0, 1023, -1, 0, 0, GS_HAND_SHAPE };
static const SpriteRule gsHandBattle = { -16, -16, 100, 40, 0, 1023, -1, 0, 0, GS_HAND_SHAPE };

/* the Status pages, the walking Status's and the battle's (one capture at a time) */
BIG_FILE2(uint32_t, gsPage, GS_PAGES, GBA_W * GBA_H)
/* pages a to b - 1 in the opposite order */
static void gs_pages_reverse(uint32_t (*pg)[GBA_W * GBA_H], int a, int b) {
	for (--b; a < b; ++a, --b)
		for (int i = 0; i < GBA_W * GBA_H; ++i) {
			uint32_t t = pg[a][i];
			pg[a][i] = pg[b][i], pg[b][i] = t;
		}
}
/* The battle's Status, open on the hidden copy at the party's first: a page
 * per fighter (R) into gsPage, until the first comes round again (the left
 * of the window, the figure at its right moving, as on the first page but
 * for a few pixels), then turned so the one choosing (`first`, their place)
 * is the first page (GS-7, GS2-7). `open`: whether the Status is still up. */
static const char* gs_battle_pages(Emu* s, bool (*open)(Emu*), int first, int max, int* nOut) {
	uint32_t (*const gsPage)[GBA_W * GBA_H] = gsPageGet();
	if (!gsPage) return "out of memory"; /* (issue #140) */
	int n = 0;
	for (; n < max; ++n) {
		if (n) {
			aw_run(s, K_R, 6);
			aw_run(s, 0, 16);
			if (!open(s)) return "the battle's Status closed";
			const uint32_t* fb = emu_fb(s);
			int diff = 0;
			for (int y = 0; y < GBA_H; ++y) {
				for (int x = 0; x < 160; ++x) diff += (fb[y * GBA_W + x] & 0xFFFFFF) != (gsPage[0][y * GBA_W + x] & 0xFFFFFF);
			}
			if (diff < 100) break;
		} else {
			aw_run(s, 0, 10);
		}
		if (emu_cancelled(s)) return "called off";
		emu_fb_copy(s, gsPage[n]);
	}
	/* the one choosing first: the pages turned round in place (each run of
	 * them reversed, then the whole), word by word, with no second set */
	if (first < 0 || first >= n) first = 0;
	gs_pages_reverse(gsPage, 0, first);
	gs_pages_reverse(gsPage, first, n);
	gs_pages_reverse(gsPage, 0, n);
	*nOut = n;
	return NULL;
}

/* Walking about (GS-1, GS2-1): back to it first (from the menu or one of its
 * screens, the Status too), then SELECT, LEFT to Status (the last icon), A,
 * and a page per party member into gsPage (RIGHT), until the first comes round
 * again: the stats panel (below the party row, whose walking figures move) as
 * on the first page, but for a few pixels (once it didn't quite match, and the
 * pages ran on to the most there can be; another member's differs by
 * thousands). Golden Sun's and The Lost Age's, by their own tests; `hide`:
 * the nHide sprite rules left out once the Status is up (or NULL). */
static const char* gs_status_pages(Emu* s, bool (*walking)(Emu*), bool (*menu)(Emu*), bool (*status)(Emu*),
                                   const SpriteRule* hide, int nHide, int max, int* nOut) {
	uint32_t (*const gsPage)[GBA_W * GBA_H] = gsPageGet();
	if (!gsPage) return "out of memory"; /* (issue #140) */
	for (int i = 0; i < 4 && !walking(s); ++i) {
		aw_run(s, K_B, 8);
		gs_wait(s, walking, 60);
	}
	if (!walking(s)) return "not walking about";
	aw_run(s, K_SELECT, 8);
	if (!gs_wait(s, menu, 60)) return "the menu didn't open";
	aw_run(s, 0, 12);
	aw_run(s, K_LEFT, 6); /* (to the last icon: Status) */
	aw_run(s, 0, 16);
	aw_run(s, K_A, 6);
	if (!gs_wait(s, status, 60)) return "the Status didn't open";
	if (hide) emu_hide_sprites(s, hide, nHide);
	aw_run(s, 0, 20);
	int n = 0;
	for (; n < max; ++n) {
		if (n) {
			aw_run(s, K_RIGHT, 6);
			aw_run(s, 0, 16);
			if (!status(s)) return "the Status closed";
			int diff = 0;
			for (int i = 40 * GBA_W; i < GBA_W * GBA_H; ++i) diff += (emu_pixel_n(s, i) & 0xFFFFFF) != (gsPage[0][i] & 0xFFFFFF);
			if (diff < 100) break;
		}
		if (emu_cancelled(s)) return "called off";
		emu_fb_copy(s, gsPage[n]);
	}
	*nOut = n;
	return NULL;
}

static bool gs_battle_status(Emu* s) {
	return emu_read8(s, GS_BMENU + GS_GER(s)) == 3;
}

static const char* gs_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	int max = *nOut < GS_PAGES ? *nOut : GS_PAGES;
	*nOut = 1;
	*step = 300; /* 5 seconds a party member */
	emu_hide_sprites(s, NULL, 0); /* (what the last picture left out) */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (emu_read8(s, GS_INPUT) == 5) {
		/* a battle, the player choosing: the battle's Status of the one choosing (GS-7) */
		int who = emu_read8(s, GS_WHO);
		bool wasStatus = emu_read8(s, GS_BMENU + GS_GER(s)) == 3; /* (back in the menu, its cursor stays on Status) */
		for (int i = 0; i < 6 && !gs_party_menu(s); ++i) aw_run(s, K_B, 6);
		if (!gs_party_menu(s)) return "not in the party menu";
		if (!wasStatus) {
			aw_run(s, K_LEFT, 6); /* (to its last icon: Status) */
			aw_run(s, 0, 12);
		}
		aw_run(s, K_A, 6);
		for (int f = 0; f < 60 && emu_read8(s, GS_BMENU + GS_GER(s)) != 3; ++f) emu_frame_blind(s, 0);
		if (emu_read8(s, GS_BMENU + GS_GER(s)) != 3) return "the battle's Status didn't open";
		emu_hide_sprites(s, &gsHandBattle, 1); /* (GS-7) */
		aw_run(s, 0, 16);
		/* a page per fighter, the one choosing first (GS-7) */
		const char* err = gs_battle_pages(s, gs_battle_status, who < 8 ? who : 0, max, nOut);
		if (err) return err;
		uint32_t (*const gsPage)[GBA_W * GBA_H] = gsPageGet(); /* (made by gs_battle_pages) */
		for (int k = 0; k < *nOut; ++k) {
			for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[k][y * w], &gsPage[k][y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
			gs_no_help(out[k], w);
		}
		return NULL;
	}
	if (emu_read8(s, GS_BSCENE + GS_GER(s)) != 0x5F) return "a battle playing out"; /* (the logo: GS-8) */
	const char* err = gs_status_pages(s, gs_walking, gs_menu, gs_status, &gsHandWalk, 1, max, nOut); /* (GS-1) */
	if (err) return err;
	uint32_t (*const gsPage)[GBA_W * GBA_H] = gsPageGet(); /* (made by gs_status_pages) */
	for (int k = 0; k < *nOut; ++k) {
		for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[k][y * w], &gsPage[k][y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
		gs_no_prompt_box(out[k], w);
	}
	return NULL;
}

/* ---------------------------------------- Golden Sun: The Lost Age
 *
 * Golden Sun's second screen (docs/games/golden-sun-2.md): walking about,
 * the Status screen, a page per party member (up to eight); in a battle,
 * while the player chooses, the battle's Status of the one choosing; the
 * logo while a battle plays out and on the title. The menus work as in
 * Golden Sun, the addresses are the game's own (gs2Addr, per release):
 *   map    (half) the map: 0 on the title, the naming screens, the
 *          opening's text and the credits; 510 (GS2_BATTLE) in a battle
 *   fmenu  1 while SELECT's menu or one of its screens is up
 *   screen 1 while one of its screens (Psynergy, Djinn, Item, Status)
 *   input  5 while the player chooses in a battle
 *   who    the character choosing (a character number; 0xFF in the
 *          party menu and on its Status)
 *   hilite x of the party menu's highlight (the first sprite in the
 *          game's copy of the sprite table; Fight, Switch, Flee, Status
 *          a row of icons ending at GS2_PSTATUS, Switch left out with
 *          one in the party): the menu's cursor moves round a window
 *          whose memory isn't at a fixed place
 *   bstat  1 while the battle's Status is up
 *   order  the party's order (8 character numbers; four fight) */
typedef struct {
	char region;
	uint32_t map, fmenu, screen, input, who, hilite, bstat, order;
} Gs2Addr;
static const Gs2Addr gs2Addr[] = {
	{ 'E', 0x02000420, 0x0203015A, 0x020036E0, 0x02030012, 0x02035EFC, 0x03001382, 0x02035E64, 0x02000458 },
	/* (Germany, France, Italy, Spain: the USA / Europe release's) */
	{ 'J', 0x02000420, 0x0203015A, 0x020036E0, 0x02030012, 0x02035CFC, 0x03001382, 0x02035C64, 0x02000458 },
};
#define GS2_PSTATUS 121
#define GS2_BATTLE 510
#define GS2_V_TITLE 0xF0000050
#define GS2_V_FORGET 0xF0000051 /* the title, or a battle not at the player's choice:
                                 * the pictures from before go (GS2-4, GS2-8) */
/* Sprites left out of the pictures: the walking Status's scroll arrows (the
 * party row's right edge, up 264, down 268, bobbing) and the hand (GS2-1),
 * the battle Status's hand (tile 20, by the name) */
static const SpriteRule gs2Walk[2] = { { 80, -16, 120, 40, 264, 271, -1 }, gsHandWalk };
static const SpriteRule gs2Hand = { 0, -16, 100, 40, 20, 23, -1 };
/* The windows' corner pixels, see-through in the game (the map or battle
 * behind shows there), black (GS2-1, GS2-7): the walking Status's three
 * windows (the party row, the prompt box, the stats) and the battle
 * Status's one; the same places in every release */
static void gs2_black_corners(uint32_t* px, int w, bool walking) {
	static const uint8_t walk[][2] = { { 0, 0 }, { 103, 0 }, { 104, 0 }, { 239, 0 }, { 0, 39 }, { 103, 39 },
	                                   { 104, 39 }, { 239, 39 }, { 0, 40 }, { 239, 40 }, { 0, 159 }, { 239, 159 } };
	static const uint8_t battle[][2] = { { 0, 0 }, { 239, 0 }, { 0, 159 }, { 239, 159 } };
	if (w < GBA_W) return;
	int n = walking ? 12 : 4;
	for (int i = 0; i < n; ++i) {
		const uint8_t* c = walking ? walk[i] : battle[i];
		px[c[1] * w + c[0]] = 0xFF000000;
	}
}

/* the logo's copy: the save check's veneer (ldr r4, [pc]; bx r4) made
 * to answer one save (GS2-5) */
static const uint8_t gs2SaveCheck[4] = { 0x00, 0x4C, 0x20, 0x47 };
static const uint8_t gs2SaveOne[4] = { 0x01, 0x20, 0x70, 0x47 };
static const Gs2Addr* gs2_addr(Emu* e) {
	for (size_t i = 0; i < COUNT(gs2Addr); ++i) {
		if (gs2Addr[i].region == e->gameCode[3]) return &gs2Addr[i];
	}
	return &gs2Addr[0];
}
static uint32_t gs2_virt(Emu* e, uint32_t addr) {
	const Gs2Addr* a = gs2_addr(e);
	uint16_t map = emu_read16(e, a->map);
	if (addr == GS2_V_TITLE) return map == 0;
	if (addr == GS2_V_FORGET) return map == 0 || (map == GS2_BATTLE && emu_read8(e, a->input) != 5);
	return 0;
}

static bool gs2_walking(Emu* s) {
	const Gs2Addr* a = gs2_addr(s);
	return emu_read8(s, a->fmenu) == 0 && emu_read8(s, a->screen) == 0;
}
static bool gs2_menu(Emu* s) {
	const Gs2Addr* a = gs2_addr(s);
	return emu_read8(s, a->fmenu) == 1 && emu_read8(s, a->screen) == 0;
}
static bool gs2_status(Emu* s) {
	const Gs2Addr* a = gs2_addr(s);
	return emu_read8(s, a->fmenu) == 1 && emu_read8(s, a->screen) == 1;
}
static bool gs2_battle_status(Emu* s) {
	return emu_read8(s, gs2_addr(s)->bstat) == 1;
}
/* a battle's party menu, settled (a character's menu passes through it
 * on the way back to the one before) */
static bool gs2_party_menu(Emu* s) {
	const Gs2Addr* a = gs2_addr(s);
	int still = 0;
	for (int f = 0; f < 60 && still < 16; ++f) {
		emu_frame_blind(s, 0);
		bool up = emu_read8(s, a->input) == 5 && emu_read8(s, a->who) == 0xFF && emu_read8(s, a->bstat) == 0;
		still = up ? still + 1 : 0;
	}
	return still >= 16;
}

static const char* gs2_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	const Gs2Addr* a = gs2_addr(s);
	int max = *nOut < GS_PAGES ? *nOut : GS_PAGES;
	*nOut = 1;
	*step = 300; /* 5 seconds a party member */
	emu_hide_sprites(s, NULL, 0); /* (what the last picture left out) */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	uint16_t map = emu_read16(s, a->map);
	if (map == 0) return "the title";
	if (map == GS2_BATTLE) {
		if (emu_read8(s, a->input) != 5) return "a battle playing out"; /* (the logo: GS2-8) */
		/* the player choosing: the battle's Status of the one choosing (GS2-7),
		 * R as many times as their place in the party */
		int who = emu_read8(s, a->who), slot = 0;
		for (int i = 0; i < 8; ++i) {
			if (emu_read8(s, a->order + i) == who) slot = i;
		}
		if (who == 0xFF || slot > 3) slot = 0;
		for (int i = 0; i < 6 && !gs2_party_menu(s); ++i) aw_run(s, K_B, 6);
		if (!gs2_party_menu(s)) return "not in the party menu";
		for (int i = 0; i < 4 && (emu_read16(s, a->hilite) & 0x1FF) != GS2_PSTATUS; ++i) {
			aw_run(s, K_LEFT, 6); /* (round to its last icon: Status) */
			aw_run(s, 0, 12);
		}
		if ((emu_read16(s, a->hilite) & 0x1FF) != GS2_PSTATUS) return "the party menu's cursor isn't on Status";
		aw_run(s, K_A, 6);
		for (int f = 0; f < 60 && emu_read8(s, a->bstat) != 1; ++f) emu_frame_blind(s, 0);
		if (emu_read8(s, a->bstat) != 1) return "the battle's Status didn't open";
		emu_hide_sprites(s, &gs2Hand, 1); /* (GS2-7) */
		aw_run(s, 0, 16);
		/* a page per fighter, the one choosing first (GS2-7) */
		const char* err = gs_battle_pages(s, gs2_battle_status, slot, max, nOut);
		if (err) return err;
		uint32_t (*const gsPage)[GBA_W * GBA_H] = gsPageGet(); /* (made by gs_battle_pages) */
		for (int k = 0; k < *nOut; ++k) {
			for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[k][y * w], &gsPage[k][y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
			gs_no_help(out[k], w);
			gs2_black_corners(out[k], w, false);
		}
		return NULL;
	}
	const char* err = gs_status_pages(s, gs2_walking, gs2_menu, gs2_status, gs2Walk, 2, max, nOut); /* (GS2-1) */
	if (err) return err;
	uint32_t (*const gsPage)[GBA_W * GBA_H] = gsPageGet(); /* (made by gs_status_pages) */
	for (int k = 0; k < *nOut; ++k) {
		for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[k][y * w], &gsPage[k][y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
		gs_no_prompt_box(out[k], w);
		gs2_black_corners(out[k], w, true);
	}
	return NULL;
}

/* ---------------------------------------------------------- Tactics Ogre
 *
 * The second screen (docs/games/tactics-ogre.md). In a battle, on a unit:
 * its details (B on it), three pages, 2.5 seconds each (TO-8); on an
 * empty square, the battle's conditions on black (TO-9). Out of battle
 * (USA): the world map's HELP (TO-10), Organize's details (TO-11). */
/* the unit list (R's menu, View List; Organize's roster): the cursor, its
 * first row in view (it scrolls over 12 units): room keys, so Organize's
 * details follow its roster's cursor */
#define TO_LIST_IDX_ 0x0200A08A
#define TO_LIST_TOP_ 0x0200A09A
#define TO_PAGES 8
/* left out (the buttons don't work there): the details' START:DATA label,
 * two sprites (tiles 1005 and 1009) at the top right, and the arrows that
 * blink in their bottom corners, tile 762 at 0 and 232 x 152 */
static const SpriteRule toHide[2] = { { -64, -16, 239, 159, 1005, 1012, -1 }, { -8, 144, 239, 159, 762, 762, -1 } };

/* the list's background and frames, where no unit, box or START:DATA
 * label is ever drawn (the box and the label move about; a full list,
 * Training's 13 units, fills a third row and starts a fourth from y 152:
 * the two lowest are in the gap between them) */
static const Probe toList[7] = { { 103, 0, 0x6F7346 }, { 137, 16, 0x6F7346 }, { 60, 53, 0x807F46 }, { 100, 100, 0x807F46 },
                                 { 140, 147, 0x807F46 }, { 30, 150, 0x312921 }, { 160, 150, 0x6F7346 } };
static bool to_list_up(Emu* s) {
	return som_probes(s, toList, 7, 6, 8);
}

/* the Winning (or Losing) Condition: its box at the top and the place's
 * at the bottom left, over the field (both pages, both releases, wherever
 * the camera is) */
static const Probe toAims[8] = { { 12, 24, 0xFFFF8C }, { 228, 24, 0xFFFF8C }, { 120, 10, 0x525231 }, { 60, 34, 0xDEE78C },
                                 { 200, 34, 0xDEE78C }, { 14, 140, 0xDEE78C }, { 103, 128, 0x394252 }, { 60, 147, 0x525231 } };
static bool to_aims_up(Emu* s) {
	return som_probes(s, toAims, 8, 7, 8);
}
/* the supply list (Expendables): its box's edges */
static const Probe toSupply[8] = { { 56, 26, 0x101818 }, { 160, 26, 0x525231 }, { 56, 134, 0x101818 }, { 160, 134, 0xA5AD63 },
                                   { 56, 80, 0x101818 }, { 162, 80, 0xFFFF8C }, { 100, 26, 0x525231 }, { 100, 134, 0xA5AD63 } };
static bool to_supply_up(Emu* s) {
	return som_probes(s, toSupply, 8, 7, 8);
}
/* the conditions' prompt (LOSING CONDITION or WINNING CONDITION, BG2,
 * beside the R or L button), at the bottom right: the place's box ends at
 * x 100 */
#define TO_AIM_X0 104
#define TO_AIM_Y0 126
#define TO_AIM_Y1 147

/* the field cursor's square (x, y), and after it (+4) the unit on it: a
 * pointer, 0 on an empty square (both releases). Not the unit's box on
 * the screen: the game moves that about to keep clear of the cursor
 * (bottom right, middle left, top left...). */
#define TO_FIELD_CURSOR(s) ((s)->gameCode[3] == 'J' ? 0x0202B5C0u : 0x0202AB90u)
static bool to_on_unit(Emu* s) {
	return emu_read32(s, TO_FIELD_CURSOR(s) + 4) != 0;
}

/* the title's lettering (TACTICS OGRE; the Japanese release's too) */
#define TO_V_TITLE 0xF0000030
/* 1: Training's empty square, as its last capture found it (the logo, TO-9).
 * Training has no conditions: the capture that finds that notes the field
 * cursor's square (toNoAimsAt, 0x10000 | x | y << 8), and this reads 1 while
 * the cursor stays there on no unit. */
#define TO_V_NOAIMS 0xF0000031
static volatile uint32_t toNoAimsAt;
/* 1: the logo: out of battle with nothing to take any more (until a
 * picture is taken again, TO-12: a capture failed after the last picture
 * came from the world map or Organize), or the enemy's phase (TO-13) */
#define TO_V_STALE 0xF0000032
/* the battle won: 3 from as the last blow's EXP box clears (Japan: as
 * the stage-clear NAVI message comes up), through Congratulations! and
 * the scene after (0 in a battle, its scenes, out of battle). Japan's
 * 0x9D0 higher, as R's menu's (TO_MENU_UP), found in a victory made on
 * jp-field.ss: Stan set to 1 HP beside Kybard, who hit him */
#define TO_WON(s) ((s)->gameCode[3] == 'J' ? 0x0202B1DDu : 0x0202A80Du)
/* the battle's phase: bit 7 set on the enemy's (129; the player's: 1;
 * 0 out of battle) */
#define TO_PHASE(s) ((s)->gameCode[3] == 'J' ? 0x020018ACu : 0x020011CCu)
static volatile int toStale, toLastWorld, toWasWorld;
/* the enemy's phase seen: the logo until the player's phase's first
 * picture (not the last turn's for a moment) */
static volatile int toAfterEnemy;
/* a room key: Organize's roster cursor and scroll (USA), and the phase,
 * so its turn back to the player's takes a picture at once */
#define TO_V_KEY 0xF0000033
static const Probe toTitle[8] = { { 169, 13, 0xF7C600 }, { 140, 19, 0xDEAD00 }, { 25, 20, 0xBD7300 }, { 169, 20, 0xFFEF00 },
                                  { 62, 22, 0xCE8C00 }, { 91, 26, 0xEFBD00 }, { 132, 26, 0xFFFF5A }, { 13, 27, 0xC68400 } };
static bool to_world(Emu* s);
static uint32_t to_virt(Emu* e, uint32_t addr) {
	if (addr == TO_V_STALE) {
		/* the enemy's phase, or the battle over (the logo, TO-14; the next
		 * battle's first picture ends it, as after the enemy's phase): TO_WON
		 * 3 won; 1 lost, from the leader's fall through Game Over; 4
		 * Training's end, one team out, from as the last blow's EXP box
		 * clears through Team A (B) Wins! */
		if (!to_world(e)) {
			int over = emu_read8(e, TO_WON(e));
			if ((emu_read8(e, TO_PHASE(e)) & 0x80) || over == 3 || over == 1 || over == 4) toAfterEnemy = 1;
		}
		return toStale || toAfterEnemy;
	}
	if (addr == TO_V_KEY) {
		uint32_t j = e->gameCode[3] == 'J' ? 0x4D4u : 0u; /* (Japan's list 0x4D4 lower) */
		/* (and Organize's roster on screen, so it's taken again at once
		 * when it's back from Organize's own menu, TO-11) */
		return emu_read8(e, TO_LIST_IDX_ - j) | emu_read8(e, TO_LIST_TOP_ - j) << 8 | (emu_read8(e, TO_PHASE(e)) & 0x80) << 9 |
		       (uint32_t)(to_world(e) && to_list_up(e)) << 18;
	}
	if (addr == TO_V_NOAIMS)
		return toNoAimsAt == (0x10000u | emu_read16(e, TO_FIELD_CURSOR(e))) && !to_world(e) && !to_on_unit(e);
	return addr == TO_V_TITLE && som_probes(e, toTitle, 8, 7, 8);
}

static bool to_wait_list(Emu* s, int n) {
	for (int f = 0; f < n && !to_list_up(s); ++f) emu_frame(s, 0);
	return to_list_up(s);
}

/* the unit's details (B on it, TO-8): its frame, a line all one colour
 * along rows 0, 79, 80 and 159 and down columns 119-120 between its
 * lower boxes (the player's yellow, the enemy's green: the colours differ,
 * not the lines), the boxes inside another colour. Nothing else the game
 * shows comes near (the field, the list, R's menu, a black screen: at
 * most half the lines, or the insides the same). */
static bool to_details_up(const uint32_t* fb) {
	uint32_t c = fb[79 * GBA_W + 4] & 0xFFFFFF;
	int same = 0, all = 0;
	for (int x = 0; x < GBA_W; ++x) {
		static const int rows[4] = { 0, 79, 80, GBA_H - 1 };
		for (int k = 0; k < 4; ++k) same += (fb[rows[k] * GBA_W + x] & 0xFFFFFF) == c, ++all;
	}
	for (int y = 81; y < GBA_H - 1; ++y) {
		same += (fb[y * GBA_W + 119] & 0xFFFFFF) == c, ++all;
		same += (fb[y * GBA_W + 120] & 0xFFFFFF) == c, ++all;
	}
	return same * 10 >= all * 8 && (fb[40 * GBA_W + 60] & 0xFFFFFF) != c && (fb[120 * GBA_W + 60] & 0xFFFFFF) != c &&
	       (fb[120 * GBA_W + 180] & 0xFFFFFF) != c;
}

/* R's menu open on the field: 2 (0 with R pressed anywhere else: a unit
 * picked or acting, the details or the list open, the enemy's turn);
 * Japan's by the same RAM, the 5 after it too */
#define TO_MENU_UP(s) ((s)->gameCode[3] == 'J' ? 0x0202A733u : 0x02029D63u)

/* R's menu, its icon k (from the first), A; false if R's menu didn't
 * open (only from the free field: TO-5) */
static bool to_menu_pick(Emu* s, int k) {
	aw_run(s, K_R, 6);
	aw_run(s, 0, 34);
	if (emu_read8(s, TO_MENU_UP(s)) != 2) return false;
	for (int i = 0; i < k; ++i) aw_run(s, K_RIGHT, 6), aw_run(s, 0, 14);
	aw_run(s, K_A, 6);
	return true;
}

/* bounding box of the pixels of colour c in x0-x1 x y0-y1 of fb */
static bool to_bbox(const uint32_t* fb, uint32_t c, int x0, int y0, int x1, int y1, int r[4]) {
	r[0] = GBA_W, r[1] = GBA_H, r[2] = -1, r[3] = -1;
	for (int y = y0; y <= y1; ++y) {
		for (int x = x0; x <= x1; ++x) {
			if ((fb[y * GBA_W + x] & 0xFFFFFF) != c) continue;
			if (x < r[0]) r[0] = x;
			if (x > r[2]) r[2] = x;
			if (y < r[1]) r[1] = y;
			if (y > r[3]) r[3] = y;
		}
	}
	return r[2] >= 0;
}

/* The conditions' boxes alone (TO-9): BG3 draws the boxes, outlined in
 * 101818, and BG2 their text and labels, inside them, over the field (BG0,
 * BG1, sprites; windows darken it, so its backdrop isn't one colour). From
 * the frame after with BG3 alone, the outlines' extent: the condition's
 * box at the top (8-231 x 8-39), the place's at the bottom left (x 0-119:
 * the prompt at the bottom right has no box); then BG2 and BG3 drawn,
 * into out. */
static bool to_cut_boxes(Emu* s, uint32_t* out, int r[2][4]) {
	uint8_t* tmp = scratch_state(s, SCRATCH_TO);
	if (!tmp || !emu_state_save(s, tmp)) return false;
	emu_layers(s, 0x08);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	bool ok = to_bbox(emu_fb(s), 0x181810, 0, 0, GBA_W - 1, 79, r[0]) && to_bbox(emu_fb(s), 0x181810, 0, 100, 119, GBA_H - 1, r[1]); /* (XBGR) */
	emu_layers(s, 0x0C);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	if (ok) memcpy(out, emu_fb(s), GBA_W * GBA_H * 4);
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	return ok;
}

/* The hidden copy back at the live game's moment and `extra` frames on,
 * where R's menu opens on the field (TO-5): 0, or (just after the enemy's
 * phase, the player's has its banner up for ~4 seconds and moves the
 * cursor to the leader, R doing nothing meanwhile) up to 4.5 seconds on,
 * so the turn's first picture comes with it (TO-13). -1: not there.
 * From the state's first frame, where to_compose_ leaves the copy; every
 * caller loads the state again after, so none of these frames is drawn. */
static int to_field_ready(Emu* s) {
	bool enemy = emu_read8(s, TO_PHASE(s)) & 0x80;
	aw_run_blind(s, K_R, 6);
	aw_run_blind(s, 0, 34);
	if (emu_read8(s, TO_MENU_UP(s)) == 2) return 0;
	if (enemy || !toAfterEnemy) return -1;
	/* (one run on, R every 40 frames, until its menu opens: the guests'
	 * phase, which reads as the player's, costs ~330 frames a try, not a
	 * restart for each) */
	for (int extra = 40; extra <= 280; extra += 40) {
		if (emu_cancelled(s) || (emu_read8(s, TO_PHASE(s)) & 0x80)) return -1;
		aw_run_blind(s, K_R, 6);
		aw_run_blind(s, 0, 34);
		if (emu_read8(s, TO_MENU_UP(s)) == 2) return extra;
	}
	return -1;
}
static bool to_field_back(Emu* s, const void* state, int extra) {
	if (!emu_state_load(s, state)) return false;
	emu_frame(s, 0);
	if (extra) aw_run(s, 0, extra);
	return true;
}

/* an empty square (TO-2, TO-9): one page, the Winning Condition's box at
 * the top, the Losing Condition's at the bottom, the place's in the
 * middle, on black. R's second icon is the Winning Condition (R on it:
 * the Losing Condition); in Training, which has none, it's the supply
 * list: the logo. */
static const char* to_aims(Emu* s, const void* state, int extra, uint32_t* page, int* nOut) {
	BIG(uint32_t, win, GBA_W * GBA_H);
	BIG(uint32_t, lose, GBA_W * GBA_H);
	if (!win || !lose) return "out of memory"; /* (no memory for it: issue #140) */
	int rw[2][4], rl[2][4];
	bool aims = false, supply = false;
	if (!to_field_back(s, state, extra)) return "state load failed";
	uint32_t at = emu_read16(s, TO_FIELD_CURSOR(s));
	if (!to_menu_pick(s, 1)) return "R's menu didn't open";
	for (int f = 0; f < 90 && !(aims = to_aims_up(s)) && !(supply = to_supply_up(s)); ++f) emu_frame(s, 0);
	if (emu_cancelled(s)) return "called off";
	if (supply) {
		toNoAimsAt = 0x10000u | at;
		return "no conditions here (Training): the logo";
	}
	if (!aims) return "the conditions didn't open";
	aw_run(s, 0, 30);
	if (!to_aims_up(s)) return "the conditions closed";
	if (!to_cut_boxes(s, win, rw)) return "the conditions' boxes weren't found";
	aw_run(s, K_R, 6);
	aw_run(s, 0, 40);
	if (!to_aims_up(s)) return "the losing condition didn't open";
	if (!to_cut_boxes(s, lose, rl)) return "the conditions' boxes weren't found";
	if (emu_cancelled(s)) return "called off";
	/* the page: the winning box where the game has it, the losing box as
	 * far from the bottom, the place centred */
	memset(page, 0, GBA_W * GBA_H * 4);
	int m = rw[0][1];
	for (int y = rw[0][1]; y <= rw[0][3]; ++y)
		memcpy(&page[y * GBA_W + rw[0][0]], &win[y * GBA_W + rw[0][0]], (rw[0][2] - rw[0][0] + 1) * 4);
	int dy = GBA_H - 1 - m - rl[0][3];
	for (int y = rl[0][1]; y <= rl[0][3]; ++y)
		memcpy(&page[(y + dy) * GBA_W + rl[0][0]], &lose[y * GBA_W + rl[0][0]], (rl[0][2] - rl[0][0] + 1) * 4);
	int pw = rw[1][2] - rw[1][0] + 1, ph = rw[1][3] - rw[1][1] + 1;
	int px = (GBA_W - pw) / 2, py = (GBA_H - ph) / 2;
	for (int y = 0; y < ph; ++y) memcpy(&page[(py + y) * GBA_W + px], &win[(rw[1][1] + y) * GBA_W + rw[1][0]], pw * 4);
	/* (round each box's corners: black outside its outline, on every row:
	 * the field's colour showed there) */
	int boxes[3][4] = { { rw[0][0], rw[0][1], rw[0][2], rw[0][3] },
	                    { rl[0][0], rl[0][1] + dy, rl[0][2], rl[0][3] + dy },
	                    { px, py, px + pw - 1, py + ph - 1 } };
	for (int b = 0; b < 3; ++b) {
		for (int y = boxes[b][1]; y <= boxes[b][3]; ++y) {
			uint32_t* row = &page[y * GBA_W];
			int x = boxes[b][0];
			for (; x <= boxes[b][2] && (row[x] & 0xFFFFFF) != 0x181810; ++x) row[x] = 0;
			for (int x1 = boxes[b][2]; x1 > x && (row[x1] & 0xFFFFFF) != 0x181810; --x1) row[x1] = 0;
		}
	}
	*nOut = 1;
	return NULL;
}

/* ------------------------------------------------- out of battle (TO-10, TO-11)
 * 0x02004453: 17 on the world map and in its menus (Organize...), 0 in a
 * battle (Training's too), whether or not a battle came before. Japan's
 * 0x80 lower, its world map's cursor and location 0x470 lower (found on a
 * Japanese world map reached by playing on from jp-victory-field.ss) */
#define TO_WORLD(s) ((s)->gameCode[3] == 'J' ? 0x020043D3u : 0x02004453u)
static bool to_world(Emu* s) {
	/* (Japan's Organize reads 0 there, not 17: there, out of battle is
	 * told by the battle's phase too, 0 out of battle, 1 or 129 in one) */
	return emu_read8(s, TO_WORLD(s)) == 17 || (s->gameCode[3] == 'J' && emu_read8(s, TO_PHASE(s)) == 0);
}
/* the world map's cursor (x, y: where it points), the location it's on
 * (0xFF: none) */
#define TO_WM_CURSOR_ 0x03000ECEu
#define TO_WM_HOVER_ 0x03000EC2u
#define TO_WM_CURSOR (TO_WM_CURSOR_ - ((s)->gameCode[3] == 'J' ? 0x470u : 0u))
#define TO_WM_HOVER (TO_WM_HOVER_ - ((s)->gameCode[3] == 'J' ? 0x470u : 0u))
/* the HELP box SELECT opens on a location: 8-231 x 16-63, its outline */
#define TO_HELP_X0 8
#define TO_HELP_Y0 16
#define TO_HELP_X1 231
#define TO_HELP_Y1 63
/* the world map itself: its lion and the location's box at the bottom
 * right (both releases; not a shop, whose own HELP SELECT would bring
 * up: TO-12) */
static const Probe toWorldMap[12] = { { 150, 120, 0x8770BD }, { 215, 122, 0xA1B742 }, { 185, 125, 0x211000 }, { 155, 128, 0xD3D94A },
                                      { 215, 130, 0xDE9C00 }, { 185, 133, 0x393900 }, { 155, 136, 0x393900 }, { 222, 139, 0xF7EF00 },
                                      { 237, 145, 0x393900 }, { 233, 151, 0x393900 }, { 203, 154, 0x393900 }, { 173, 157, 0x211000 } };
static bool to_help_up(const uint32_t* fb) {
	int n = 0, all = 0;
	for (int x = TO_HELP_X0; x <= TO_HELP_X1; ++x) {
		n += (fb[TO_HELP_Y0 * GBA_W + x] & 0xFFFFFF) == 0x181810; /* (XBGR: 101818) */
		n += (fb[TO_HELP_Y1 * GBA_W + x] & 0xFFFFFF) == 0x181810;
		all += 2;
	}
	for (int y = TO_HELP_Y0; y <= TO_HELP_Y1; ++y) {
		n += (fb[y * GBA_W + TO_HELP_X0] & 0xFFFFFF) == 0x181810;
		n += (fb[y * GBA_W + TO_HELP_X1] & 0xFFFFFF) == 0x181810;
		all += 2;
	}
	return n * 10 >= all * 9 && (fb[30 * GBA_W + 120] & 0xFFFFFF) != 0x181810;
}

/* the world map (TO-10): the HELP box of the location the cursor is on,
 * or (on none) of the player's own: the cursor put on the army's flag
 * (sprite tiles 528-536, palette 2), 9 right of it and 23 down, where the
 * map opens it; SELECT; the box alone, in the middle, on black */
static const char* to_world_map(Emu* s, uint32_t* page, int* nOut) {
	/* (the world map itself under the HELP box too: the opening's
	 * birthdate question, before the world map, has a box of its shape) */
	if (!som_probes(s, toWorldMap, 12, 10, 8)) return "not the world map";
	if (!to_help_up(emu_fb(s))) {
		if (emu_read8(s, TO_WM_HOVER) == 0xFF) {
			uint16_t oam[512];
			emu_oam_read(s, oam);
			int fx = -1, fy = -1;
			for (int i = 0; i < 128; ++i) {
				uint16_t a0 = oam[i * 4], a1 = oam[i * 4 + 1], a2 = oam[i * 4 + 2];
				if ((a0 & 0x300) == 0x200) continue; /* (hidden) */
				int tile = a2 & 0x3FF, pal = a2 >> 12;
				if (tile >= 528 && tile <= 536 && pal == 2) {
					fx = a1 & 0x1FF, fy = a0 & 0xFF;
					break;
				}
			}
			if (fx < 0 || fx > 239 - 9 || fy > 159 - 23) return "not on a location, and no flag";
			emu_write8(s, TO_WM_CURSOR, fx + 9);
			emu_write8(s, TO_WM_CURSOR + 1, fy + 23);
			aw_run(s, 0, 10);
			if (emu_read8(s, TO_WM_HOVER) == 0xFF) return "the flag's location wasn't found";
		}
		aw_run(s, K_SELECT, 6);
		for (int f = 0; f < 60 && !to_help_up(emu_fb(s)); ++f) emu_frame(s, 0);
		aw_run(s, 0, 10);
		if (!to_help_up(emu_fb(s))) return "no HELP box";
	}
	if (emu_cancelled(s)) return "called off";
	memset(page, 0, GBA_W * GBA_H * 4);
	int h = TO_HELP_Y1 - TO_HELP_Y0 + 1, y0 = (GBA_H - h) / 2;
	for (int y = 0; y < h; ++y)
		memcpy(&page[(y0 + y) * GBA_W + TO_HELP_X0], &emu_fb(s)[(TO_HELP_Y0 + y) * GBA_W + TO_HELP_X0], (TO_HELP_X1 - TO_HELP_X0 + 1) * 4);
	*nOut = 1;
	return NULL;
}

/* A unit's details, up (B on the field, A in Organize): their three
 * pages: as they open (equipment, talents and their POW), START (the
 * talents' MP costs), RIGHT (the Emblems, which slide in over ~40 frames;
 * from POW: back there with START first) (TO-8, TO-11) */
static const char* to_detail_pages(Emu* s, uint32_t (*page)[GBA_W * GBA_H], int max, int* nOut) {
	static const int keys[3] = { 0, K_START, K_RIGHT };
	int n = 0;
	for (; n < 3 && n < max; ++n) {
		if (keys[n]) {
			if (n == 2) aw_run(s, K_START, 4), aw_run(s, 0, 14);
			aw_run(s, keys[n], 4);
			aw_run(s, 0, n == 2 ? 50 : 20);
		}
		if (!to_details_up(emu_fb(s)) && n < 2) return "the details closed";
		if (emu_cancelled(s)) return "called off";
		memcpy(page[n], emu_fb(s), sizeof(page[n]));
	}
	*nOut = n;
	return NULL;
}

/* the details opening after the key that opens them: up after ~35 frames,
 * then a fade of 6 */
static bool to_wait_details(Emu* s) {
	bool up = false;
	for (int f = 0; f < 90 && !(up = to_details_up(emu_fb(s))); ++f) emu_frame(s, 0);
	if (!up) return false;
	aw_run(s, 0, 16);
	return to_details_up(emu_fb(s));
}

/* Organize (TO-11): the details of the unit the roster's cursor is on (A).
 * Opened in the game: back (B) to the roster and in again, so they start
 * on the first page. */
static const char* to_organize(Emu* s, uint32_t (*page)[GBA_W * GBA_H], int max, int* nOut) {
	if (to_details_up(emu_fb(s))) {
		aw_run(s, K_B, 6);
		if (!to_wait_list(s, 90)) return "the roster didn't come back";
		aw_run(s, 0, 10);
	}
	aw_run(s, K_A, 6);
	if (!to_wait_details(s)) {
		/* (the roster's cursor still moving, or its page turning: A not
		 * taken yet; once more when it's settled, rather than the logo for
		 * a moment at every move, TO-12) */
		if (!to_wait_list(s, 30)) return "the details didn't open";
		aw_run(s, 0, 20);
		aw_run(s, K_A, 6);
		if (!to_wait_details(s)) return "the details didn't open";
	}
	return to_detail_pages(s, page, max, nOut);
}

static const char* to_compose_(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h);
/* (a picture taken: Training's logo is over, TO_V_NOAIMS) */
static const char* to_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	toWasWorld = 0;
	const char* err = to_compose_(s, state, out, nOut, step, w, h);
	if (!err) toNoAimsAt = 0, toStale = 0, toAfterEnemy = 0, toLastWorld = toWasWorld;
	else if ((toWasWorld || toLastWorld) && !emu_cancelled(s)) toStale = 1;
	return err;
}
static const char* to_compose_(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	BIG2(uint32_t, page, TO_PAGES, GBA_W * GBA_H);
	if (!page) return "out of memory"; /* (no memory for it: issue #140) */
	int max = *nOut < TO_PAGES ? *nOut : TO_PAGES;
	*nOut = 1;
	*step = 150; /* 2.5 seconds a page */
	emu_hide_sprites(s, toHide, 2);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (to_world(s)) {
		toWasWorld = 1;
		/* out of battle: Organize (its roster, or a unit's details open),
		 * else the world map */
		int n = 0;
		/* (the roster between two of its pages, or a screen on its way:
		 * a moment for it, rather than the logo, TO-12) */
		for (int f = 0; f < 30 && !to_list_up(s) && !to_details_up(emu_fb(s)) && !som_probes(s, toWorldMap, 12, 10, 8); ++f)
			emu_frame(s, 0);
		const char* err = to_list_up(s) || to_details_up(emu_fb(s)) ? to_organize(s, page, max, &n) : to_world_map(s, page[0], &n);
		if (err) return err;
		*nOut = n;
		for (int k = 0; k < n; ++k) {
			for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[k][y * w], &page[k][y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
		}
		return NULL;
	}
	/* a battle: the list open in the game (or anything else where R's menu
	 * doesn't open on the field): the last pictures (TO-5) */
	if (to_list_up(s)) return "the list is open";
	/* the field fading in (after the details, the list or a scene close:
	 * BLDCNT darkening, 0x00FF): B there wouldn't open the details yet. The
	 * last pictures stay; the next refresh takes them (TO-5). */
	if ((emu_io16(s, 0x50) & 0xC0) >= 0x80) return "the field is fading in";
	int n = 0;
	const char* err;
	int extra = to_field_ready(s);
	if (extra < 0) return "R's menu didn't open";
	if (!to_field_back(s, state, extra)) return "state load failed";
	/* (the unit on the cursor's square: 0 while a screen closes, until the
	 * field is back; R's menu opened on it, so a few frames on it is) */
	int waited = 0;
	for (; waited < 40 && !to_on_unit(s); ++waited) emu_frame_blind(s, 0);
	bool onUnit = to_on_unit(s);
	/* (with no frame waited the copy is where loading again would put it; to_aims loads it itself) */
	if (onUnit && waited && !to_field_back(s, state, extra)) return "state load failed";
	if (!onUnit) {
		/* an empty square: the battle's conditions (TO-9) */
		err = to_aims(s, state, extra, page[0], &n);
	} else {
		/* a unit: B on it (TO-8) */
		aw_run(s, K_B, 6);
		if (!to_wait_details(s)) return "the details didn't open";
		err = to_detail_pages(s, page, max, &n);
	}
	if (err) return err;
	*nOut = n;
	for (int k = 0; k < n; ++k) {
		for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[k][y * w], &page[k][y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	}
	return NULL;
}

/* ---------------------------------------------------------- Lady Sia
 *
 * The level the game is in or loading, the byte at 0x03000B50
 * (tcrf.net/Lady_Sia: held before a stage loads, it picks the stage):
 * 0x10-0x33 the levels (0x2E and 0x33 unused), below the title, the
 * menus and story scenes, from 0x34 the maps between levels and the
 * ending's scenes */
#define LS_LEVEL 0x03000B50
#define LS_PAUSE 0x03001545 /* 5 with the pause screen up, 3 in a level or the menus */
#define LS_V_OFFLEVEL 0xF0000060 /* 1 outside the levels: the logo (LS-3) */
#define LS_V_PLAY 0xF0000061 /* 1 in play: in a level (or the jail's ID, which comes
                              * while a level's last life is still being lost,
                              * the lives up), not paused: the HUD hidden (LS-6) */
#define LS_JAIL 0x3B
/* a SpriteRule's shapes bit: GBA sprite shape (0 square, 1 wide, 2 tall) and size */
#define LS_SHAPE(shape, size) (1u << ((shape) * 4 + (size)))
static uint32_t ls_virt(Emu* e, uint32_t addr) {
	if (addr == LS_V_OFFLEVEL) {
		uint8_t l = emu_read8(e, LS_LEVEL);
		return l < 0x10 || l > 0x33;
	}
	if (addr == LS_V_PLAY) {
		uint8_t l = emu_read8(e, LS_LEVEL);
		return ((l >= 0x10 && l <= 0x33) || l == LS_JAIL) && emu_read8(e, LS_PAUSE) == 3;
	}
	return 0;
}

/* ------------------------------ Banjo-Kazooie: Grunty's Revenge
 *
 * Every release (USA and Europe, Europe's English, French and German, Italy,
 * Spain) has the same RAM. Found by comparing dumps (the owner's two 100%
 * saves, a new game, the title and the intro; then 65 moments of play,
 * jumps and the owner's state after Bozzeye's Pack Whack among them, 15
 * paused, 32 at the title and in the story):
 * - BK_OBJS, the word at 0x02000188: a pointer into EWRAM (0x02xxxxxx)
 *   wherever Banjo is about (a conversation too, mid-jump too, through an
 *   area change frame by frame), 0 at the title, the file screen and the
 *   opening story. (The first build's 0x0200030C is 0 mid-jump: the logo
 *   flashed up at each jump. Its 0x02000318, taken for "paused", isn't 0
 *   again after the Pack Whack scene: no more pictures.)
 * - BK_PAUSE, the byte at 0x0203F4D8 (0x0203F4DC in Europe's, Italy's
 *   and Spain's: BK_PAUSE_EU, by tools/romxref.py, checked in each): 1
 *   from the frame START is pressed while the pause screen (or a page of
 *   it: Totals, Options, Save) is up, else 0;
 * - BK_AREA, the byte at 0x02000004: the area (Spiral Mountain 0x0D, Spiral
 *   Rise 0x0E, Cliff Farm's first area 0x06...).
 * The pause screen (START) is all sprites over the level, which it darkens:
 * the health bar and the notes along the top, the eggs, feathers and Hollow
 * Honeycombs down the left, the Jiggies, Jinjos and the rest down the right,
 * and its menu in the middle (CONTINUE, TOTALS, OPTIONS, SAVE, each with a
 * Jiggy beside it: the Jiggies 16x16 at x 52, the words from x 72 (to 149
 * in English, further in French and Spanish), rows 36,
 * 60, 84 and 108, 16 high). Its counts come in one after another: the
 * screen is still ~90 frames after START, and takes the menu's buttons
 * from then. TOTALS opens the current world's page (its name on top, its
 * Hollow Honeycombs, notes, Jiggies, Jinjos, Mumbo Totems and the rest of
 * its own things), still ~115 frames later. The selected item is drawn
 * white, the others grey. */
#define BK_OBJS 0x02000188
#define BK_PAUSE 0x0203F4D8
#define BK_PAUSE_EU 0x0203F4DC
#define BK_AREA 0x02000004
/* the health bar (Banjo's head and his honeycombs) on the pause screen:
 * x 4 to ~123 with the 100% file's ten honeycombs, rows 12-27; the Totals
 * page's world name, rows 12-22 (its rows start at 36): BK_TOP_Y0 to
 * BK_TOP_Y1 are the rows that hold both */
#define BK_TOP_Y0 8
#define BK_TOP_Y1 31
#define BK_HEALTH_X1 150 /* (the notes start at x 184) */
/* the pause menu's block (its Jiggies at x 52, its words from x 72, to
 * ~170 in French and German) */
#define BK_MENU_X0 50
#define BK_MENU_X1 186
#define BK_MENU_Y0 34
#define BK_MENU_Y1 125

/* white pixels in a menu row (the selected item is white, the others grey) */
static int bk_white(const uint32_t* fb, int y0) {
	int n = 0;
	for (int y = y0; y < y0 + 16; ++y) {
		for (int x = 72; x < 150; ++x) {
			uint32_t c = fb[y * GBA_W + x];
			if ((c & 0xFF) > 0xE0 && ((c >> 8) & 0xFF) > 0xE0 && ((c >> 16) & 0xFF) > 0xE0) ++n;
		}
	}
	return n;
}

static bool bk_paused(Emu* s) {
	/* (the release's from its game code's last letter, in the ROM header) */
	return emu_read8(s, emu_read8(s, 0x080000AF) == 'E' ? BK_PAUSE : BK_PAUSE_EU) != 0;
}

/* frames (the level's layers off: only the pause screen's sprites, on
 * black) until the picture has held still for 13 with the pause screen up
 * (the counts come in with pauses of a few frames); false if the pause
 * screen goes or it doesn't settle within limit */
static bool bk_settle(Emu* s, int limit) {
	int still = 0;
	for (int f = 0; f < limit; ++f) {
		emu_write16(s, 0x05000000, 0);
		emu_frame(s, 0);
		if (!bk_paused(s)) return false;
		if (held_still(s, true, &still, 13)) return true;
	}
	return false;
}

static void bk_copy(Emu* s, uint32_t* out, int w, int h) {
	int cw = w < GBA_W ? w : GBA_W;
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (size_t) cw * 4);
}

/* Two pages, 5 seconds each (BK-2): the pause screen without its menu,
 * then the current world's Totals, its name left out and the pause
 * screen's health bar in its place, where the pause screen has it (held
 * still as the pages turn). Where START doesn't bring up the pause screen
 * (a conversation, a scene), the quick failure: the last pictures stay
 * (BK-4). The Totals page not as expected: the first page alone (GEN-3). */
static const char* bk_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	int max = *nOut;
	*nOut = 1;
	*step = 300;
	if (w < GBA_W || h < GBA_H) return "picture too small";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (bk_paused(s)) return "screen already looks like the map";
	aw_run(s, K_START, 4);
	int f = 0;
	while (f < 20 && !bk_paused(s)) emu_frame(s, 0), ++f;
	if (!bk_paused(s)) return "map button did nothing";
	if (!bk_settle(s, 200)) return "the pause screen didn't settle";
	/* (the menu's first row selected: the pause screen as it opens) */
	if (bk_white(emu_fb(s), 36) < 40 || bk_white(emu_fb(s), 60) > 0) return "not the pause screen";
	bk_copy(s, out[0], w, h);
	/* the menu taken out: its Jiggies and words, the backdrop's black */
	uint32_t black = emu_fb(s)[(GBA_H - 1) * GBA_W];
	for (int y = BK_MENU_Y0; y <= BK_MENU_Y1; ++y) {
		for (int x = BK_MENU_X0; x <= BK_MENU_X1; ++x) out[0][y * w + x] = black;
	}
	if (max < 2) return NULL;
	/* TOTALS: down a row, then A */
	for (int tries = 0; tries < 3 && bk_white(emu_fb(s), 60) < 40; ++tries) {
		aw_run(s, K_DOWN, 4);
		aw_run(s, 0, 8);
	}
	if (bk_white(emu_fb(s), 60) < 40) return NULL; /* (the first page alone) */
	aw_run(s, K_A, 4);
	for (f = 0; f < 60 && bk_paused(s) && (bk_white(emu_fb(s), 36) >= 40 || bk_white(emu_fb(s), 60) >= 40); ++f) {
		emu_write16(s, 0x05000000, 0);
		emu_frame(s, 0);
	}
	if (!bk_settle(s, 240)) return NULL;
	/* (not the pause screen again: its menu's first row, gone) */
	if (bk_white(emu_fb(s), 36) >= 40 || bk_white(emu_fb(s), 60) >= 40) return NULL;
	bk_copy(s, out[1], w, h);
	/* the world's name out, the health bar from the first page in its
	 * place, where it is there */
	for (int y = BK_TOP_Y0; y <= BK_TOP_Y1; ++y) {
		for (int x = 0; x < GBA_W; ++x) out[1][y * w + x] = black;
		for (int x = 0; x < BK_HEALTH_X1; ++x) out[1][y * w + x] = out[0][y * w + x];
	}
	*nOut = 2;
	return NULL;
}

/* ---------------------------------------------------------- Wario Land 4
 *
 * Both releases: the screen the game is on, 0x03000C3A
 * (0 scenes, 1 the hub, a passage's level select, the vortex and tally,
 * 2 in a level, 4 the pause screen up, 9 the file screen), what it's
 * doing there, 0x03000C3C (2 playing), and the level, 0x03000003 (0-3;
 * 4 a boss's corridor and fight, whose pause is a plain PAUSE) */
#define WL4_SCREEN 0x03000C3A
#define WL4_SUB 0x03000C3C
#define WL4_LEVEL 0x03000003
#define WL4_HEARTS 0x03001910
/* 1 outside the levels, or once Wario has lost his last heart: the logo
 * (WL4-7) */
#define WL4_V_OFFLEVEL 0xF0000067
/* 1 while the HUD is left off the game screen: in a level's play, Wario
 * alive (WL4-4) */
#define WL4_V_HUDOFF 0xF0000069
/* 1 while a boss fight's countdown is in its place: its figures, the
 * sprite with tile 128 in palette 4, at (96, 2). The fight opens with them
 * big in the middle of the room and the stopwatch bouncing about, then
 * slides them up to there (WL4-9). */
#define WL4_V_CLOCKSET 0xF0000068
static uint32_t wl4_virt(Emu* e, uint32_t addr) {
	if (addr == WL4_V_CLOCKSET) {
		for (int i = 0; i < 128; ++i) {
			uint16_t a0 = emu_read16(e, 0x07000000 + i * 8);
			uint16_t a1 = emu_read16(e, 0x07000000 + i * 8 + 2);
			uint16_t a2 = emu_read16(e, 0x07000000 + i * 8 + 4);
			if ((a0 & 0x0300) == 0x0200) continue; /* (not drawn) */
			if ((a2 & 0x3FF) == 128 && a2 >> 12 == 4 && (a0 & 0xFF) == 2 && (a1 & 0x1FF) == 96) return 1;
		}
		return 0;
	}
	if (addr == WL4_V_OFFLEVEL) {
		uint16_t s = emu_read16(e, WL4_SCREEN);
		if (s != 2 && s != 4) return 1;
		return emu_read8(e, WL4_LEVEL) > 3 || emu_read8(e, WL4_HEARTS) == 0;
	}
	if (addr == WL4_V_HUDOFF)
		return emu_read16(e, WL4_SCREEN) == 2 && emu_read8(e, WL4_LEVEL) <= 3 && emu_read8(e, WL4_HEARTS) != 0;
	return 0;
}

/* ---------------------------------------------------------- Mega Man Battle Network
 *
 * Walking about, the second screen is MegaMan's status and money in one
 * frame (MMBN-2): START's menu opened on the shadow core, its money counter
 * taken (inside its orange frame); then the MegaMan screen (MegaMan), its
 * panel (rows 0-95) taken with the cursor arrow left out. Put together:
 * the counter's top edge across the screen, the counter at its place across
 * (top right), the panel right below it, the counter's bottom edge, the
 * whole centred top to bottom on black. In a battle the status stays
 * (MMBN-4), but for the chip's description while chips are chosen
 * (MMBN-7: mmbn_desc_view). Addresses from the Silenthal/bn1 disassembly (USA;
 * Europe and Japan the same). */
#define MMBN_STATE 0x02006CB8   /* gManager.gameState: 4 walking about, 8 battle, 0x18 a PET menu */
#define MMBN_AREA 0x02000214    /* gWorld.currentArea (halfword) */
#define MMBN_HP 0x0200022C      /* gWorld.hpCurrent, then hpMax */
#define MMBN_ZENNY 0x02000284   /* gWorld.zenny (word) */
#define MMBN_SMENU 0x0200ACF0   /* gStartMenu: state (+0, 4 open), cursor (+6) */
#define MMBN_MENU 0x020062E0    /* gMenu: which (+0, 8 MegaMan), step (+1, 4 open) */
#define MMBN_FADING 0x02006CB3  /* gFadeSettings.isFadeActive */
#define MMBN_BATTLE 0x02003710  /* gBattle: its step (+1: 4 the custom screen, 8 fighting) */
#define MMBN_PANEL_ROWS 96      /* the MegaMan screen's panel; its message box below */
/* START's money counter: x 168-239, rows 0-31 (at the screen's right edge,
 * with no right end); its outline and orange frame rows 0-3 and 28-31 and
 * columns 170-175, inside it x 176-239, rows 4-27 */
#define MMBN_MONEY_X 176
#define MMBN_MONEY_Y 4
#define MMBN_MONEY_H 24
#define MMBN_EDGE 4             /* the frame's top (outline, orange) and bottom rows */
#define MMBN_GLOW_X 176         /* its edges' glow, x 176-239 (64 wide), with plain orange either side */
#define MMBN_PLAIN_X 172        /* a plain column of its edges */
/* the panel's frame and grid, the same with any stats (not the values,
 * the armor or the silhouette) */
static const Probe mmbnPanel[8] = { { 5, 5, 0x4A5A63 }, { 120, 3, 0x4A5A63 }, { 238, 10, 0x4A5A63 }, { 2, 50, 0x313939 },
                                    { 10, 30, 0x313939 }, { 160, 60, 0x313939 }, { 230, 90, 0x313939 }, { 120, 92, 0x7B8C84 } };
/* the money counter's outline, frame, glow and inside (not the amount) */
static const Probe mmbnMoney[8] = { { 170, 0, 0x313939 }, { 170, 31, 0x313939 }, { 172, 2, 0xCE5A39 }, { 172, 29, 0xCE5A39 },
                                    { 200, 1, 0xF78C00 }, { 200, 28, 0xF78C00 }, { 180, 5, 0x4A5A63 }, { 180, 25, 0x5A6B6B } };

static void mmbn_tap(Emu* s, uint32_t keys) {
	/* (a press held 2 frames or more: 1 is missed) */
	aw_run(s, keys, 3);
	aw_run(s, 0, 5);
}
static bool mmbn_megaman_up(Emu* s) {
	return emu_read8(s, MMBN_STATE) == 0x18 && emu_read8(s, MMBN_MENU) == 8 && emu_read8(s, MMBN_MENU + 1) == 4 &&
	       !emu_read8(s, MMBN_FADING);
}
/* ---- the net's area maps (MMBN-6, an exception: see the rules file)
 *
 * The game keeps the whole area's layout (gBgDataManager: its width and
 * height in tiles, bytes +0 / +1; on the net BG2 and BG3, centred on the
 * camera's 0,0) and draws the screen from it, the whole screen when the
 * camera jumps. A copy of the game (its own Emu, on its own thread; inline
 * in exact runs and where there are no threads) is given the live game's
 * state once MegaMan has been in a new area of the net for half a second
 * (a warp changes the area's number before its layout is in), gCamera's
 * bounds opened up, and MegaMan (so the camera: cameraX = x + y, cameraY =
 * (y - x) / 2) set down a screen at a time over the layout; each frame of
 * BG2 and BG3 (no sprites, no BG0 messages, no BG1 sky) goes into the
 * area's picture where the camera was. The backdrop colour (palette 0) is
 * magenta in the copy, so what's transparent stays black; a layer with
 * nothing transparent on 9 screens over the area is a backdrop, left out.
 * A screen where the game stops walking about (a warp pad under him, a
 * battle) is left out on the first pass, taken from a little way off on
 * the second. Each area in 0.1-0.3 s on one of this machine's cores
 * (tools/scout/mmbnlayout.c; mmbnprobe.c and mmbnmap.c, the walking ways
 * it replaced). The picture is drawn on the second screen at a third of
 * its size around the live camera. */
#define MMBN_CAM 0x02004950     /* gCamera: cameraX (+4), cameraY (+6), playerRealPos (+0x10), bounds (+0x14..0x23) */
#define MMBN_BGDM 0x02009A50    /* gBgDataManager: the layout's width (+0) and height (+1) in tiles */
/* Mega Man Battle Network 2 (docs/games/mega-man-battle-network-2.md) is
 * the same engine, its structures elsewhere: the maps' addresses by game */
typedef struct {
	uint32_t state, area, fading, cam, bgdm;
	const char* title;
} MmbnNet;
static const MmbnNet mmbnNet[3] = {
	{ MMBN_STATE, MMBN_AREA, MMBN_FADING, MMBN_CAM, MMBN_BGDM, "Mega Man Battle Network" },
	{ 0x02009078, 0x02000DC4, 0x02009073, 0x02006370, 0x0200C1F0, "Mega Man Battle Network 2" },
	/* (Mega Man Battle Network 3, docs/games/mega-man-battle-network-3.md) */
	{ 0x020097F8, 0x02001884, 0x020097F3, 0x02008F50, 0x0200C700, "Mega Man Battle Network 3" },
};
static const MmbnNet* mmbn_net(const Emu* e) {
	if (e->gameCode[1] == '3' || e->gameCode[1] == '6') return &mmbnNet[2]; /* (A3Xx Blue, A6Bx White) */
	return &mmbnNet[e->gameCode[2] == '2']; /* (AE2E, AM2P, AE2J; the first game AREx) */
}
/* A worker's result handed to the frame thread (issue #122). The worker writes
 * its result (a map's pixels and edges, its flags), then publishes how it
 * ended, last, with release ordering; the frame thread loads that with acquire
 * ordering and reads the result only once it isn't WORK_BUSY any more
 * (`volatile` orders nothing between threads: the frame thread could see the
 * flag before the pixels it guards). The stop request is relaxed: only a hint
 * to finish early, the state says when the worker has. Run inline
 * (emu_sync_work), it's the same calls in the same order. */
enum { WORK_IDLE, WORK_BUSY, WORK_READY, WORK_FAILED, WORK_CANCELLED };
typedef struct {
	int state, stop;
} WorkHandoff;
/* (frame thread) a job handed over: before the worker starts */
static void work_begin(WorkHandoff* w) {
	__atomic_store_n(&w->stop, 0, __ATOMIC_RELAXED);
	__atomic_store_n(&w->state, WORK_BUSY, __ATOMIC_RELEASE);
}
/* (worker) how it ended, its last write */
static void work_publish(WorkHandoff* w, int outcome) {
	__atomic_store_n(&w->state, outcome, __ATOMIC_RELEASE);
}
/* (frame thread) what the worker's result can be read as */
static int work_state(WorkHandoff* w) {
	return __atomic_load_n(&w->state, __ATOMIC_ACQUIRE);
}
static bool work_busy(WorkHandoff* w) {
	return work_state(w) == WORK_BUSY;
}
/* (frame thread) the result taken or dropped, the worker joined */
static void work_reset(WorkHandoff* w) {
	__atomic_store_n(&w->state, WORK_IDLE, __ATOMIC_RELAXED);
}
static void work_stop(WorkHandoff* w) {
	__atomic_store_n(&w->stop, 1, __ATOMIC_RELAXED);
}
static bool work_stopping(WorkHandoff* w) {
	return __atomic_load_n(&w->stop, __ATOMIC_RELAXED);
}

static const MmbnNet* mmbnN = &mmbnNet[0]; /* the live game's, set as a map is asked for (read by the worker) */
#define MMBN_SETTLE 4           /* frames from setting him down to the screen drawn */
#define MMBN_Z 3                /* the view's pixel: the mean of MMBN_Z x MMBN_Z of the map's */
#define MMBN_PAD (MMBN_Z - 1)   /* the map has this many blank pixels before its first row and column: where the first windows start */
/* the map's pixel (x, y), from -MMBN_PAD */
#define MMBN_PX(m, x, y) ((m)->px[(size_t) ((y) + MMBN_PAD) * ((m)->w + MMBN_PAD) + (x) + MMBN_PAD])
typedef struct {
	uint16_t area;
	bool done, failed, early; /* early: the camera wasn't following him yet */
	int w, h, x0, y0; /* the picture's size, and its top left's screen position */
	int ex0, ey0, ex1, ey1; /* what's drawn on it: its edges (in the picture, ex1 / ey1 past them) */
	uint32_t head[24 * 16]; /* MegaMan's head, facing the camera (0: transparent) */
	int headW, headH, headDown; /* its size; from its top to his feet */
	uint32_t* px;     /* 0: nothing there */
} MmbnMap;
static MmbnMap mmbnMap;
static pthread_t mmbnThread;
static WorkHandoff mmbnWork;
static uint8_t* mmbnJob; /* the state it starts from */
static size_t mmbnJobSize;
static char mmbnRom[1024];
static Emu mmbnEmu;
static bool mmbnEmuOpen;

/* on the net */
static bool mmbn_area_net(uint16_t area) {
	return (area & 0xFF) >= 0x80;
}

/* (the worker) the area's edges: its last paths and panels, seen; the whole
 * picture if nothing was. Battle Network 4's map (rows of w, no padding);
 * the first three games' are padded and averaged once (MMBN_PX, mmbn_means) */
static void mmbn_map_edges(MmbnMap* m) {
	m->ex0 = m->w, m->ey0 = m->h, m->ex1 = m->ey1 = 0;
	for (int y = 0; y < m->h; ++y)
		for (int x = 0; x < m->w; ++x)
			if (m->px[(size_t) y * m->w + x] >> 24 == 0xFF) {
				if (x < m->ex0) m->ex0 = x;
				if (x >= m->ex1) m->ex1 = x + 1;
				if (y < m->ey0) m->ey0 = y;
				if (y >= m->ey1) m->ey1 = y + 1;
			}
	if (m->ex1 <= m->ex0) m->ex0 = 0, m->ey0 = 0, m->ex1 = m->w, m->ey1 = m->h;
}

/* (the frame thread) Battle Network 4's and 6's finished map on the second screen
 * (MMBN4-6; the first three games' are drawn by mmbn_view from means worked
 * out once per area): at a third of its size, each pixel the mean of
 * 3x3 of the picture's, centred on MegaMan (his screen position: x + y,
 * (y - x) / 2 - z) but kept within the area's edges, an area smaller than
 * the screen in its middle; his head where he stands at the game's size.
 * `cam` is the game's camera (its player position pointer at +posAt: 0x10,
 * Battle Network 6's 0x14) */
static void mmbn_map_draw(Emu* live, uint32_t cam, int posAt, const MmbnMap* m, uint32_t* out) {
	enum { Z = 3 };
	int camx = (int16_t) emu_read16(live, cam + 4), camy = (int16_t) emu_read16(live, cam + 6);
	uint32_t pos = emu_read32(live, cam + posAt);
	if (pos >= 0x02000000 && pos < 0x02040000) {
		int x = (int32_t) emu_read32(live, pos) >> 16, y = (int32_t) emu_read32(live, pos + 4) >> 16;
		int z = (int32_t) emu_read32(live, pos + 8) >> 16; /* (his height: on a raised floor, higher up) */
		camx = x + y, camy = (y - x) / 2 - z;
	}
	int left = camx - GBA_W * Z / 2 - m->x0, top = camy - GBA_H * Z / 2 - m->y0;
	if (m->ex1 - m->ex0 <= GBA_W * Z) left = (m->ex0 + m->ex1) / 2 - GBA_W * Z / 2;
	else if (left < m->ex0) left = m->ex0;
	else if (left > m->ex1 - GBA_W * Z) left = m->ex1 - GBA_W * Z;
	if (m->ey1 - m->ey0 <= GBA_H * Z) top = (m->ey0 + m->ey1) / 2 - GBA_H * Z / 2;
	else if (top < m->ey0) top = m->ey0;
	else if (top > m->ey1 - GBA_H * Z) top = m->ey1 - GBA_H * Z;
	for (int oy = 0; oy < GBA_H; ++oy) {
		int py = top + oy * Z;
		for (int ox = 0; ox < GBA_W; ++ox) {
			int qx = left + ox * Z;
			unsigned r = 0, g = 0, b = 0;
			for (int dy = 0; dy < Z; ++dy) {
				if (py + dy < 0 || py + dy >= m->h) continue;
				for (int dx = 0; dx < Z; ++dx) {
					if (qx + dx < 0 || qx + dx >= m->w) continue;
					uint32_t c = m->px[(size_t) (py + dy) * m->w + qx + dx];
					r += c & 0xFF, g += (c >> 8) & 0xFF, b += (c >> 16) & 0xFF;
				}
			}
			out[oy * GBA_W + ox] = 0xFF000000 | (b / (Z * Z)) << 16 | (g / (Z * Z)) << 8 | r / (Z * Z);
		}
	}
	/* his head where he stands, at the game's size: centred on where his
	 * sprite, at a third, would be */
	if (m->headH) {
		int hx = (camx - m->x0 - left) / Z - m->headW / 2, hy = (camy - m->y0 - top - m->headDown / 2) / Z - m->headH / 2;
		for (int r = 0; r < m->headH; ++r) {
			if (hy + r < 0 || hy + r >= GBA_H) continue;
			for (int c = 0; c < m->headW; ++c)
				if (m->head[r * 24 + c] && hx + c >= 0 && hx + c < GBA_W) out[(hy + r) * GBA_W + hx + c] = m->head[r * 24 + c];
		}
	}
}

/* the copy's camera brought to (cx, cy), as near as the game takes it, and
 * a frame of `layers` drawn there; false if the game stopped walking about */
static bool mmbn_look(Emu* e, uint16_t area, uint32_t pos, int cx, int cy, unsigned layers, int* camx, int* camy) {
	const MmbnNet* N = mmbnN;
	/* (layers take effect as a state's registers load) */
	emu_layers(e, layers);
	emu_state_load(e, mmbnJob);
	emu_write32(e, N->cam + 0x14, (uint32_t) (-30000 * 65536));
	emu_write32(e, N->cam + 0x18, (uint32_t) (30000 * 65536));
	emu_write32(e, N->cam + 0x1C, (uint32_t) (30000 * 65536));
	emu_write32(e, N->cam + 0x20, (uint32_t) (-30000 * 65536));
	int x = (cx - 2 * cy) / 2, y = (cx + 2 * cy) / 2;
	emu_write32(e, pos, (uint32_t) (x * 65536));
	emu_write32(e, pos + 4, (uint32_t) (y * 65536));
	emu_write32(e, pos + 8, 0); /* (on the ground: the camera follows his height too) */
	for (int f = 0; f < MMBN_SETTLE; ++f) emu_frame_blind(e, 0);
	emu_write16(e, 0x05000000, 0x7C1F); /* (magenta) */
	emu_frame(e, 0);
	*camx = (int16_t) emu_read16(e, N->cam + 4), *camy = (int16_t) emu_read16(e, N->cam + 6);
	return emu_read8(e, N->state) == 4 && emu_read16(e, N->area) == area;
}

/* MegaMan's head, the marker on the map: in the copy, set down in a corner
 * of the layout (nothing else there), a tap of DOWN (facing the camera),
 * standing for 20 frames, sprites alone; his sprite above his feet, from
 * its top to its narrowest row below the face (his chin; 16 rows at most) */
static void mmbn_head(Emu* e, uint16_t area, uint32_t pos, MmbnMap* m, uint32_t magenta) {
	const MmbnNet* N = mmbnN;
	m->headW = m->headH = 0;
	emu_layers(e, 0x10);
	emu_state_load(e, mmbnJob);
	emu_write32(e, N->cam + 0x14, (uint32_t) (-30000 * 65536));
	emu_write32(e, N->cam + 0x18, (uint32_t) (30000 * 65536));
	emu_write32(e, N->cam + 0x1C, (uint32_t) (30000 * 65536));
	emu_write32(e, N->cam + 0x20, (uint32_t) (-30000 * 65536));
	int cx = m->x0 + 40, cy = m->y0 + 60, x = (cx - 2 * cy) / 2, y = (cx + 2 * cy) / 2;
	emu_write32(e, pos, (uint32_t) (x * 65536));
	emu_write32(e, pos + 4, (uint32_t) (y * 65536));
	emu_write32(e, pos + 8, 0);
	for (int f = 0; f < 2; ++f) emu_frame_blind(e, K_DOWN);
	for (int f = 0; f < 20; ++f) emu_frame_blind(e, 0);
	emu_write16(e, 0x05000000, 0x7C1F);
	emu_frame(e, 0);
	emu_layers(e, 0x1F);
	if (emu_read8(e, N->state) != 4 || emu_read16(e, N->area) != area) return;
	x = (int32_t) emu_read32(e, pos) >> 16, y = (int32_t) emu_read32(e, pos + 4) >> 16;
	int camx = (int16_t) emu_read16(e, N->cam + 4), camy = (int16_t) emu_read16(e, N->cam + 6);
	int fx = x + y - camx + GBA_W / 2, fy = (y - x) / 2 - camy + GBA_H / 2; /* his feet on the screen */
	if (fx < 12 || fx > GBA_W - 12 || fy < 48 || fy > GBA_H) return;
	int top = -1, wid[16] = { 0 };
	for (int r = fy - 48; r < fy && top < 0; ++r)
		for (int c = fx - 12; c < fx + 12; ++c)
			if ((emu_fb(e)[r * GBA_W + c] & 0xFFFFFF) != magenta) top = r;
	if (top < 0) return;
	int h = 0, widest = 0;
	for (; h < 16 && top + h < fy; ++h) {
		for (int c = fx - 12; c < fx + 12; ++c) wid[h] += (emu_fb(e)[(top + h) * GBA_W + c] & 0xFFFFFF) != magenta;
		if (wid[h] > widest) widest = wid[h];
		/* (the chin: narrower than the widest, and the next row wider) */
		if (h > 4 && wid[h] < widest && h + 1 < 16) {
			int next = 0;
			for (int c = fx - 12; c < fx + 12; ++c) next += (emu_fb(e)[(top + h + 1) * GBA_W + c] & 0xFFFFFF) != magenta;
			if (next > wid[h]) {
				++h;
				break;
			}
		}
	}
	for (int r = 0; r < h; ++r)
		for (int c = 0; c < 24; ++c) {
			uint32_t px = emu_fb(e)[(top + r) * GBA_W + fx - 12 + c] & 0xFFFFFF;
			m->head[r * 24 + c] = px == magenta ? 0 : px | 0xFF000000;
		}
	m->headW = 24, m->headH = h, m->headDown = fy - top;
}

static int mmbn_floor_z(int v) {
	return v >= 0 ? v / MMBN_Z : -((MMBN_Z - 1 - v) / MMBN_Z);
}

/* A finished row holds its windows grouped by the start's x modulo Z, each group in order of x: the group's first start (0, then
 * -2, -1: the first from -MMBN_PAD up) and where it begins. */
static int mmbn_group(int w, int a, int* first) {
	int begin = 0;
	for (int g = 0; g < a; ++g) begin += (w - 1 - (g ? g - MMBN_Z : 0)) / MMBN_Z + 1;
	*first = a ? a - MMBN_Z : 0;
	return begin;
}

/* The means a view needs, made once the map is done, over the map itself: the Z x Z window starting at each pixel (what is off the
 * map counts as 0), row after row (a window only reads pixels not yet written over), each row put in the order above. */
static bool mmbn_means(MmbnMap* m) {
	const int w = m->w, h = m->h, stride = w + 2 * MMBN_Z;
	/* a row's channels packed 21 bits apart (a window's sums fit), then its sums over Z pixels: the last Z rows' */
	uint64_t* line = calloc((size_t) (1 + MMBN_Z) * stride, sizeof(uint64_t));
	if (!line) return false;
	uint64_t* row[MMBN_Z];
	for (int k = 0; k < MMBN_Z; ++k) row[k] = line + (size_t) (1 + k) * stride;
	int first[MMBN_Z], begin[MMBN_Z];
	for (int a = 0; a < MMBN_Z; ++a) begin[a] = mmbn_group(w, a, &first[a]);
	const unsigned n = MMBN_Z * MMBN_Z;
	for (int y = -MMBN_PAD; y < h; ++y) {
		int r = y + MMBN_PAD; /* (this row joins the rows kept, the oldest leaves) */
		memset(line, 0, (size_t) stride * sizeof(uint64_t));
		for (int x = 0; r < h && x < w; ++x) {
			uint32_t c = MMBN_PX(m, x, r);
			line[x + MMBN_PAD] = (c & 0xFF) | (uint64_t) (c >> 8 & 0xFF) << 21 | (uint64_t) (c >> 16 & 0xFF) << 42;
		}
		uint64_t* sum = row[r % MMBN_Z];
		for (int x = 0; x < w + MMBN_PAD; ++x) {
			sum[x] = 0;
			for (int k = 0; k < MMBN_Z; ++k) sum[x] += line[x + k];
		}
		uint32_t* dst = &MMBN_PX(m, -MMBN_PAD, y);
		for (int x = -MMBN_PAD; x < w; ++x) {
			uint64_t t = 0;
			for (int k = 0; k < MMBN_Z; ++k) t += row[k][x + MMBN_PAD];
			int a = (x + MMBN_Z) % MMBN_Z;
			dst[begin[a] + (x - first[a]) / MMBN_Z] =
			    0xFF000000 | (uint32_t) (t >> 42) / n << 16 | (uint32_t) (t >> 21 & 0x1FFFFF) / n << 8 | (uint32_t) (t & 0x1FFFFF) / n;
		}
	}
	free(line);
	return true;
}

/* The view for the windows starting at (left + Z x, top + Z y): runs of the rows' groups, black where a window is off the map. */
static void mmbn_view(const MmbnMap* m, int left, int top, uint32_t* out) {
	int first, begin = mmbn_group(m->w, left - MMBN_Z * mmbn_floor_z(left), &first);
	/* the columns whose windows touch the map: starting from -MMBN_PAD up to its last pixel */
	int x0 = -mmbn_floor_z(left + MMBN_PAD), x1 = mmbn_floor_z(m->w - 1 - left) + 1;
	x0 = x0 < 0 ? 0 : x0 > GBA_W ? GBA_W : x0;
	x1 = x1 < x0 ? x0 : x1 > GBA_W ? GBA_W : x1;
	for (int oy = 0; oy < GBA_H; ++oy) {
		uint32_t* dst = out + oy * GBA_W;
		int py = top + oy * MMBN_Z;
		if (py < -MMBN_PAD || py >= m->h) {
			for (int ox = 0; ox < GBA_W; ++ox) dst[ox] = 0xFF000000;
			continue;
		}
		for (int ox = 0; ox < x0; ++ox) dst[ox] = 0xFF000000;
		if (x1 > x0) memcpy(dst + x0, &MMBN_PX(m, -MMBN_PAD, py) + begin + (left + MMBN_Z * x0 - first) / MMBN_Z, (size_t) (x1 - x0) * sizeof(uint32_t));
		for (int ox = x1; ox < GBA_W; ++ox) dst[ox] = 0xFF000000;
	}
}

static void* mmbn_worker(void* arg) {
	const MmbnNet* N = mmbnN;
	(void) arg;
	Emu* e = &mmbnEmu;
	MmbnMap* m = &mmbnMap;
	struct timespec t0;
	clock_gettime(CLOCK_MONOTONIC, &t0);
	const char* why = NULL;
	if (!mmbnEmuOpen) mmbnEmuOpen = emu_open(e, mmbnRom, NULL, false);
	if (!mmbnEmuOpen && (why = "the ROM didn't open")) goto out;
	if (!emu_state_load(e, mmbnJob) && (why = "the game's moment didn't load")) goto out;
	uint16_t area = m->area;
	uint32_t pos = emu_read32(e, N->cam + 0x10);
	if ((pos < 0x02000000 || pos >= 0x02040000) && (why = "no position")) goto out;
	int W = m->w, H = m->h, X0 = m->x0, Y0 = m->y0, cx, cy;
	/* the copy's magenta, as its renderer puts it out */
	if (!mmbn_look(e, area, pos, X0 + W / 2, Y0 + H / 2, 0, &cx, &cy) && (why = "he can't be set down")) goto out;
	uint32_t magenta = emu_fb(e)[0] & 0xFFFFFF;
	/* (arriving on a warp pad, he steps off it by himself, the camera
	 * following that, not where he's set down: tried again later) */
	int hz = (int32_t) emu_read32(e, pos + 8) >> 16; /* (his height, if the floor there lifts him) */
	if ((cx < X0 + W / 2 - 16 || cx > X0 + W / 2 + 16 || cy < Y0 + H / 2 - hz - 16 || cy > Y0 + H / 2 - hz + 16) &&
	    (why = "the camera isn't following him yet"))
		m->early = true;
	if (why) goto out;
	/* the backdrop: a layer with nothing transparent */
	unsigned layers = 0;
	for (int L = 2; L <= 3 && !work_stopping(&mmbnWork); ++L) {
		long clear = 0, drawn = 0;
		for (int k = 0; k < 9 && !work_stopping(&mmbnWork); ++k) {
			if (!mmbn_look(e, area, pos, X0 + W * (1 + k % 3) / 4, Y0 + H * (1 + k / 3) / 4, 1u << L, &cx, &cy)) continue;
			for (int i = 0; i < GBA_W * GBA_H; ++i) {
				if ((emu_fb(e)[i] & 0xFFFFFF) == magenta) ++clear;
				else ++drawn;
			}
		}
		if (drawn && clear) layers |= 1u << L;
	}
	if (!layers && !work_stopping(&mmbnWork) && (why = "nothing drawn")) goto out;
	/* the screens, 8 pixels overlapping; the second pass a little way off
	 * from where the first left something out */
	for (int pass = 0; pass < 2 && !work_stopping(&mmbnWork); ++pass)
		for (int ty0 = Y0 + GBA_H / 2; ty0 < Y0 + H + GBA_H / 2 && !work_stopping(&mmbnWork); ty0 += GBA_H - 8)
			for (int tx0 = X0 + GBA_W / 2; tx0 < X0 + W + GBA_W / 2 && !work_stopping(&mmbnWork); tx0 += GBA_W - 8) {
				int tx = tx0 < X0 + W - GBA_W / 2 ? tx0 : X0 + W - GBA_W / 2, ty = ty0 < Y0 + H - GBA_H / 2 ? ty0 : Y0 + H - GBA_H / 2;
				if (pass) {
					bool need = false;
					for (int y = ty - GBA_H / 2; y < ty + GBA_H / 2 && !need; y += 4)
						for (int x = tx - GBA_W / 2; x < tx + GBA_W / 2 && !need; x += 4)
							need = x >= X0 && y >= Y0 && x < X0 + W && y < Y0 + H && !MMBN_PX(m, x - X0, y - Y0);
					if (!need) continue;
					tx += 24, ty += 16;
				}
				if (!mmbn_look(e, area, pos, tx, ty, layers, &cx, &cy)) {
					if (getenv("GBADS_DEBUG"))
						fprintf(stderr, "mmbn map: no screen at %d,%d (state %d, area %04X)\n", tx, ty, emu_read8(e, N->state),
						        emu_read16(e, N->area));
					continue;
				}
				for (int sy = 0; sy < GBA_H; ++sy) {
					int py = cy - GBA_H / 2 + sy - Y0;
					if (py < 0 || py >= H) continue;
					for (int sx = 0; sx < GBA_W; ++sx) {
						int qx = cx - GBA_W / 2 + sx - X0;
						if (qx < 0 || qx >= W) continue;
						uint32_t c = emu_fb(e)[sy * GBA_W + sx] & 0xFFFFFF;
						/* (transparent: black, but marked seen) */
						MMBN_PX(m, qx, py) = c == magenta ? 0xFE000000 : c | 0xFF000000;
					}
				}
			}
	emu_layers(e, 0x1F);
	if (!work_stopping(&mmbnWork)) {
		/* the area's edges: its last paths and panels */
		m->ex0 = W, m->ey0 = H, m->ex1 = m->ey1 = 0;
		for (int y = 0; y < H; ++y)
			for (int x = 0; x < W; ++x)
				if (MMBN_PX(m, x, y) >> 24 == 0xFF) {
					if (x < m->ex0) m->ex0 = x;
					if (x >= m->ex1) m->ex1 = x + 1;
					if (y < m->ey0) m->ey0 = y;
					if (y >= m->ey1) m->ey1 = y + 1;
				}
		if (m->ex1 <= m->ex0) m->ex0 = 0, m->ey0 = 0, m->ex1 = W, m->ey1 = H;
		mmbn_head(e, area, pos, m, magenta);
		if (!mmbn_means(m) && (why = "no memory for its view")) goto out;
		__atomic_store_n(&m->done, true, __ATOMIC_RELEASE); /* (the view reads the means once it sees this) */
		struct timespec t1;
		clock_gettime(CLOCK_MONOTONIC, &t1);
		fprintf(stderr, "%s: area %04X mapped (%dx%d, layers %X, %ld ms)\n", N->title, area, W, H, layers,
		        (long) ((t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000));
	}
out:
	if (why) {
		m->failed = true;
		__atomic_store_n(&m->done, true, __ATOMIC_RELEASE);
		/* (always logged: why the second screen keeps the logo on the net) */
		fprintf(stderr, "%s: area %04X not mapped: %s\n", N->title, m->area, why);
	}
	work_publish(&mmbnWork, why ? WORK_FAILED : m->done ? WORK_READY : WORK_CANCELLED);
	return NULL;
}

/* the area MegaMan is in and how many frames he's walked about there (a new
 * map waits for half a second of it); the area that failed as "the camera
 * isn't following him yet" and how often (again in a second, ten times at
 * most). The frame thread's, reset by profiles_shutdown */
static uint16_t mmbnSettledArea, mmbnEarlyArea;
static int mmbnSettledFor, mmbnEarly;

/* the live game's map of its area on the net, at a third of its size around its
 * camera (MMBN-6); a new area's map made beside the game */
static const uint32_t* mmbn_live_view(Emu* live, const char* rom) {
	BIG(uint32_t, out, GBA_W * GBA_H);
	if (!out) return NULL; /* (no memory for it: issue #140) */
	const MmbnNet* N = mmbn_net(live); /* (mmbnN, the worker's, set as it starts) */
	uint8_t st = emu_read8(live, N->state);
	uint16_t area = emu_read16(live, N->area);
	if ((st != 4 && st != 0x18) || !mmbn_area_net(area)) return NULL;
	/* a warp: the area's number changes before its layout is in; a new map
	 * waits for half a second of the same area, walking, no fade */
	if (area != mmbnSettledArea) mmbnSettledArea = area, mmbnSettledFor = 0;
	else if (st == 4 && !emu_read8(live, N->fading)) ++mmbnSettledFor;
	else mmbnSettledFor = 0;
	MmbnMap* m = &mmbnMap;
	/* (m's area, size and px are this thread's; its pixels, edges and flags the
	 * worker's until it has published) */
	bool busy = work_busy(&mmbnWork);
	if (m->px && m->area != area) {
		/* another area: its map dropped (called off first if still being made) */
		if (busy) {
			work_stop(&mmbnWork);
			return NULL;
		}
		if (mmbnThread) pthread_join(mmbnThread, NULL), mmbnThread = 0;
		work_reset(&mmbnWork);
		free(m->px);
		memset(m, 0, sizeof(*m));
	}
	if (!m->px) {
		if (st != 4 || mmbnSettledFor < 30 || busy) return NULL;
		if (mmbnThread) pthread_join(mmbnThread, NULL), mmbnThread = 0;
		work_reset(&mmbnWork);
		int tw = emu_read8(live, N->bgdm), th = emu_read8(live, N->bgdm + 1);
		if (tw < 30 || th < 20) return NULL;
		m->area = area;
		m->w = tw * 8, m->h = th * 8, m->x0 = -tw * 4, m->y0 = -th * 4;
		if (!(m->px = calloc((size_t) (m->w + MMBN_PAD) * (m->h + MMBN_PAD), 4))) {
			memset(m, 0, sizeof(*m));
			return NULL;
		}
		size_t sz = emu_state_size(live);
		if (sz > mmbnJobSize) free(mmbnJob), mmbnJob = malloc(sz), mmbnJobSize = mmbnJob ? sz : 0;
		if (!mmbnJob || !emu_state_save(live, mmbnJob)) {
			free(m->px);
			memset(m, 0, sizeof(*m));
			return NULL;
		}
		snprintf(mmbnRom, sizeof(mmbnRom), "%s", rom);
		mmbnN = N;
		work_begin(&mmbnWork);
		/* in exact runs (the tests), and with no threads, made here */
		if (emu_sync_work() || pthread_create(&mmbnThread, NULL, mmbn_worker, NULL)) mmbnThread = 0, mmbn_worker(NULL);
	}
	/* (the logo meanwhile: it's quick) */
	if (work_busy(&mmbnWork)) return NULL;
	if (m->failed && m->early) {
		/* again in a second, for at most ten seconds */
		if (mmbnEarlyArea != area) mmbnEarlyArea = area, mmbnEarly = 0;
		if (++mmbnEarly <= 10) {
			if (mmbnThread) pthread_join(mmbnThread, NULL), mmbnThread = 0;
			work_reset(&mmbnWork);
			free(m->px);
			memset(m, 0, sizeof(*m));
			mmbnSettledFor = -30;
		}
		return NULL;
	}
	if (!__atomic_load_n(&m->done, __ATOMIC_ACQUIRE) || m->failed) return NULL; /* (the logo meanwhile: it's quick) */
	/* a third of the size: each pixel the mean of 3x3 of the picture's,
	 * centred on MegaMan (his screen position: x + y, (y - x) / 2 - z), but
	 * kept within the area's edges; an area smaller than the screen in
	 * its middle */
	enum { Z = MMBN_Z };
	int camx = (int16_t) emu_read16(live, N->cam + 4), camy = (int16_t) emu_read16(live, N->cam + 6);
	uint32_t pos = emu_read32(live, N->cam + 0x10);
	if (pos >= 0x02000000 && pos < 0x02040000) {
		int x = (int32_t) emu_read32(live, pos) >> 16, y = (int32_t) emu_read32(live, pos + 4) >> 16;
		int z = (int32_t) emu_read32(live, pos + 8) >> 16; /* (his height: on a raised floor, higher up) */
		camx = x + y, camy = (y - x) / 2 - z;
	}
	int left = camx - GBA_W * Z / 2 - m->x0, top = camy - GBA_H * Z / 2 - m->y0;
	if (m->ex1 - m->ex0 <= GBA_W * Z) left = (m->ex0 + m->ex1) / 2 - GBA_W * Z / 2;
	else if (left < m->ex0) left = m->ex0;
	else if (left > m->ex1 - GBA_W * Z) left = m->ex1 - GBA_W * Z;
	if (m->ey1 - m->ey0 <= GBA_H * Z) top = (m->ey0 + m->ey1) / 2 - GBA_H * Z / 2;
	else if (top < m->ey0) top = m->ey0;
	else if (top > m->ey1 - GBA_H * Z) top = m->ey1 - GBA_H * Z;
	mmbn_view(m, left, top, out);
	/* his head where he stands, at the game's size: centred on where his
	 * sprite, at a third, would be */
	if (m->headH) {
		int hx = (camx - m->x0 - left) / Z - m->headW / 2, hy = (camy - m->y0 - top - m->headDown / 2) / Z - m->headH / 2;
		for (int r = 0; r < m->headH; ++r) {
			if (hy + r < 0 || hy + r >= GBA_H) continue;
			for (int c = 0; c < m->headW; ++c)
				if (m->head[r * 24 + c] && hx + c >= 0 && hx + c < GBA_W) out[(hy + r) * GBA_W + hx + c] = m->head[r * 24 + c];
		}
	}
	return out;
}

static void bgd_live_end(void);
static void gzd_live_end(void);

/* The game's over: the map's worker stopped, and its copy of the game (a whole machine and a share of the ROM) and
 * its state closed, which kept about 20 MiB of the heap for the rest of the run. */
void profile_live_end(void) {
	work_stop(&mmbnWork);
	if (mmbnThread) pthread_join(mmbnThread, NULL), mmbnThread = 0;
	if (mmbnEmuOpen) emu_close(&mmbnEmu), mmbnEmuOpen = false;
	free(mmbnJob);
	mmbnJob = NULL;
	mmbnJobSize = 0;
	free(mmbnMap.px);
	memset(&mmbnMap, 0, sizeof(mmbnMap));
	work_reset(&mmbnWork);
	for (int i = 0; i < SCRATCH_N; ++i) free(scratch[i].p);
	memset(scratch, 0, sizeof(scratch));
	bgd_live_end();
	gzd_live_end();
}

/* A state of the hidden copy's for a composer that takes the picture apart and
 * puts the copy back: as large as the emulator's states (armGBA's are larger
 * than mGBA's; a fixed buffer of mGBA's size failed every capture there, or
 * was written past). Two (slot 0 and 1); composers run one at a time, on the
 * capture's thread. */
static uint8_t* compose_state(Emu* s, int slot) {
	return scratch_state(s, SCRATCH_COMPOSE + slot);
}

/* ---- choosing chips: the chip's description (MMBN-7, MMBN2-7, MMBN3-7,
 * MMBN4-7; issue #125)
 *
 * While the custom screen is up, a copy of the game beside it is given the
 * live game's state whenever the cursor (or, in the first game, the chips
 * picked) changes, R pressed on it (unless the description is up already: R
 * turns it off), and three frames after the description is up (its box
 * drawn) the picture taken. The first game (an exception, see its rules
 * file): the whole custom screen as R draws it (its own bottom panel holds
 * the description): BG3 alone, against a frame of the backdrop alone (what
 * differs is the custom screen; it ends at x 114-119 by row, the field
 * beyond), x 0-119, in the middle of the second screen. The later games: R
 * opens a box across the bottom of the screen (BG0, its text sprites in the
 * fourth), taken alone (BG0 alone against the backdrop alone says where it
 * is, below row 80: the enemies' names at the top are BG0 too), from the
 * whole frame, its green arrow (the "press A" mark: every description is one
 * page) put back to the box under it, and centred on black. In the
 * tutorials R does nothing: no picture, the status stays. With the cursor on
 * OK or ADD, the last chip's picture stays. */
typedef struct {
	uint32_t mode;      /* the game's mode byte: 8 a battle */
	uint32_t custom;    /* the custom screen's state */
	uint8_t step;       /* its byte that says chips, description, OK... */
	uint8_t chips, desc, ok; /* its values: the chips to choose from, R's description up, the cursor on OK or ADD */
	uint8_t key[12];    /* the bytes a new picture is taken for (0 ends; the step's own normalised) */
	bool whole;         /* the whole custom screen (the first game), else the box alone */
	uint8_t arrow[4];   /* the box's arrow, x0, y0, x1, y1 (inclusive) */
	bool arrowBg;       /* the arrow on BG0 (the second game), else a sprite */
	uint8_t battle;     /* the mode byte's value in a battle (0: 8; the sixth game's game state: 0x0C) */
} MmbnDesc;
static const MmbnDesc mmbnDesc[4] = {
	/* the first game: gCustomScreen +1 4 the chips, 0x14 R's, 8 OK or ADD (0 sliding in, 0x10 going); the
	 * cursor +4, +5, the chips picked +6..+0xB, ADD +0xF */
	{ 0x02006CB8, 0x0200C270, 1, 4, 0x14, 8, { 1, 4, 5, 6, 7, 8, 9, 10, 11, 15 }, true, { 0 }, false },
	/* the second: 0x0C OK or ADD (8 going); +0xC, +0xD count by themselves */
	{ 0x02009078, 0x0200EEF0, 1, 4, 0x14, 0x0C, { 1, 4, 5 }, false, { 224, 144, 237, 157 }, true },
	/* the third: as the second, its arrow a sprite */
	{ 0x020097F8, 0x0200F7F0, 1, 4, 0x14, 0x0C, { 1, 4, 5 }, false, { 224, 145, 238, 156 }, false },
	/* the fourth: +0 and +1 4 while it's up, +2 4 the chips, 0x18 R's, 8 OK or ADD; the cursor +0xA, +0xB */
	{ 0x0200A7E0, 0x02036440, 2, 4, 0x18, 8, { 2, 10, 11 }, false, { 228, 142, 239, 156 }, false },
};
#define MMBN_CUSTOM_W 120       /* the first game's custom screen's width: the field from x 114-120 */
static const MmbnDesc* mmbnD = &mmbnDesc[0]; /* the live game's, set as a job starts (read by the worker) */
static pthread_t mmbnDescThread;
static WorkHandoff mmbnDescWork;
static uint8_t* mmbnDescJob;
static size_t mmbnDescJobSize;
static Emu mmbnDescEmu;
static bool mmbnDescEmuOpen;
BIG_FILE(uint32_t, mmbnDescPx, GBA_W * GBA_H) /* the worker's picture, read once it's published */
static char mmbnDescRom[1024];
static char mmbnDescOpened[1024]; /* the ROM the copy has open */

static bool mmbn_desc_up(Emu* e, const MmbnDesc* D) {
	if (emu_read8(e, D->mode) != (D->battle ? D->battle : 8) || emu_read8(e, D->custom) != 4) return false;
	if (D->step == 2 && emu_read8(e, D->custom + 1) != 4) return false;
	uint8_t s = emu_read8(e, D->custom + D->step);
	return s == D->chips || s == D->desc || s == D->ok;
}

static void* mmbn_desc_worker(void* arg) {
	(void) arg;
	const MmbnDesc* D = mmbnD;
	Emu* e = &mmbnDescEmu;
	const char* why = NULL;
	BIG(uint8_t, tmp, 0x80000);
	BIG(uint32_t, full, GBA_W * GBA_H);
	BIG(uint32_t, part, GBA_W * GBA_H);
	BIG(uint32_t, bgs, GBA_W * GBA_H);
	uint32_t* const mmbnDescPx = mmbnDescPxGet();
	if ((!tmp || !full || !part || !bgs || !mmbnDescPx) && (why = "no memory")) goto out; /* (issue #140) */
	if (mmbnDescEmuOpen && strcmp(mmbnDescOpened, mmbnDescRom)) emu_close(e), mmbnDescEmuOpen = false; /* (another game) */
	if (!mmbnDescEmuOpen) mmbnDescEmuOpen = emu_open(e, mmbnDescRom, NULL, false);
	if (!mmbnDescEmuOpen && (why = "the ROM didn't open")) goto out;
	snprintf(mmbnDescOpened, sizeof(mmbnDescOpened), "%s", mmbnDescRom);
	if (!emu_state_load(e, mmbnDescJob) && (why = "the game's moment didn't load")) goto out;
	uint32_t at = D->custom + D->step;
	if (emu_read8(e, at) != D->desc) {
		emu_frame_blind(e, 0); /* (R let go first: a press held in the game wouldn't count) */
		emu_frame_blind(e, K_R);
		for (int f = 0; f < 10 && emu_read8(e, at) != D->desc; ++f) emu_frame_blind(e, 0);
		if (emu_read8(e, at) != D->desc && (why = "R showed no description")) goto out;
	}
	for (int f = 0; f < (D->whole ? 3 : 10); ++f) emu_frame_blind(e, 0); /* (its box drawn, its text printed) */
	if (work_stopping(&mmbnDescWork) && (why = "called off")) goto out;
	if ((emu_state_size(e) > (sizeof(uint8_t) * (0x80000)) || !emu_state_save(e, tmp)) && (why = "state save failed")) goto out;
	/* (the layers take effect as the display registers are loaded) */
	if (!D->whole) {
		emu_state_load(e, tmp);
		emu_frame(e, 0);
		memcpy(full, emu_fb(e), (sizeof(uint32_t) * (GBA_W * GBA_H)));
		emu_layers(e, 0x0F); /* the backgrounds alone: under a sprite arrow, the box */
		emu_state_load(e, tmp);
		emu_frame(e, 0);
		memcpy(bgs, emu_fb(e), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	emu_layers(e, D->whole ? 0x08 : 0x01); /* the custom screen (BG3), or the box (BG0) */
	emu_state_load(e, tmp);
	emu_frame(e, 0);
	memcpy(part, emu_fb(e), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	emu_layers(e, 0x00); /* the backdrop alone */
	emu_state_load(e, tmp);
	emu_frame(e, 0);
	emu_layers(e, 0x1F);
	emu_state_load(e, tmp);
	for (int i = 0; i < GBA_W * GBA_H; ++i) mmbnDescPx[i] = 0xFF000000;
	if (D->whole) {
		enum { X0 = (GBA_W - MMBN_CUSTOM_W) / 2 }; /* (in the middle) */
		for (int y = 0; y < GBA_H; ++y) {
			for (int x = 0; x < MMBN_CUSTOM_W; ++x) {
				uint32_t c = part[y * GBA_W + x];
				if (c != emu_fb(e)[y * GBA_W + x]) mmbnDescPx[y * GBA_W + X0 + x] = c;
			}
		}
	} else {
		/* the box: where BG0 draws below row 80 */
		int x0 = GBA_W, y0 = GBA_H, x1 = -1, y1 = -1;
		for (int y = 80; y < GBA_H; ++y) {
			for (int x = 0; x < GBA_W; ++x) {
				if (part[y * GBA_W + x] == emu_fb(e)[y * GBA_W + x]) continue;
				if (x < x0) x0 = x;
				if (x > x1) x1 = x;
				if (y < y0) y0 = y;
				if (y > y1) y1 = y;
			}
		}
		if ((x1 - x0 < 160 || y1 - y0 < 40) && (why = "no description box")) goto out;
		/* its arrow put back to the box under it: a sprite's from the frame
		 * without sprites; one on BG0 (and its shadow) from the box's
		 * columns just above it (its inside, light edge and frame carried
		 * down), the box's light bottom rows from left of it */
		for (int y = D->arrow[1]; y <= D->arrow[3]; ++y) {
			for (int x = D->arrow[0]; x <= D->arrow[2]; ++x) {
				uint32_t* p = &full[y * GBA_W + x];
				if (!D->arrowBg) *p = bgs[y * GBA_W + x];
				else if (y <= y1 - 4) *p = full[(D->arrow[1] - 1) * GBA_W + x];
				else if (y <= y1 - 2 && x <= x1 - 2) *p = full[y * GBA_W + D->arrow[0] - 4];
			}
		}
		int ox = (GBA_W - (x1 - x0 + 1)) / 2 - x0, oy = (GBA_H - (y1 - y0 + 1)) / 2 - y0;
		for (int y = y0; y <= y1; ++y) {
			for (int x = x0; x <= x1; ++x) {
				/* (inside the box's rows and columns: where BG0 draws, or the
				 * sprites on it, the text; outside its shape, black) */
				if (part[y * GBA_W + x] != emu_fb(e)[y * GBA_W + x]) mmbnDescPx[(y + oy) * GBA_W + x + ox] = full[y * GBA_W + x];
			}
		}
	}
out:
	/* (always logged: the tests look for it) */
	fprintf(stderr, "Mega Man Battle Network: chip description %s%s\n", why ? "not taken: " : "taken", why ? why : "");
	work_publish(&mmbnDescWork, why ? WORK_FAILED : WORK_READY);
	return NULL;
}

/* the description view's own (the frame thread's, reset by profiles_shutdown,
 * so a game starting on its custom screen doesn't show the last game's) */
static bool mmbnDescHave;       /* mmbn_desc_view's picture holds this custom screen's last description */
static uint8_t mmbnDescKey[12]; /* what it was taken for: the cursor (the chips picked) */
static bool mmbnDescKeyed;
static int mmbnDescTries;       /* failed tries for this key: again after half a second, three at most */
static int mmbnDescWait;

/* the chip's description while choosing chips (the games' rule 7); NULL otherwise */
static const uint32_t* mmbn_desc_view(Emu* live, const char* rom, const MmbnDesc* D) {
	BIG(uint32_t, out, GBA_W * GBA_H);
	const uint32_t* const mmbnDescPx = mmbnDescPxGet();
	if (!out || !mmbnDescPx) return NULL; /* (no memory for them: issue #140) */
	bool up = mmbn_desc_up(live, D);
	/* a finished job: its picture taken */
	int ws = work_state(&mmbnDescWork);
	if (ws != WORK_IDLE && ws != WORK_BUSY) {
		if (mmbnDescThread) pthread_join(mmbnDescThread, NULL), mmbnDescThread = 0;
		if (ws == WORK_READY && up) memcpy(out, mmbnDescPx, PICTURE_BYTES), mmbnDescHave = true, mmbnDescTries = 0;
		else if (ws == WORK_FAILED) ++mmbnDescTries, mmbnDescWait = 30;
		work_reset(&mmbnDescWork);
	}
	if (!up) {
		/* the fighting, or no battle: MegaMan's status; the next custom
		 * screen starts again */
		if (work_busy(&mmbnDescWork)) work_stop(&mmbnDescWork);
		mmbnDescHave = false, mmbnDescKeyed = false, mmbnDescTries = 0, mmbnDescWait = 0;
		return NULL;
	}
	if (mmbnDescWait > 0) --mmbnDescWait;
	/* a chip under the cursor (not OK or ADD): its description taken when
	 * the cursor (or the chips picked) has changed */
	uint8_t k[12] = { 0 };
	for (int i = 0; i < 12 && D->key[i]; ++i) {
		uint8_t v = emu_read8(live, D->custom + D->key[i]);
		k[i] = D->key[i] == D->step && v == D->desc ? D->chips : v; /* (R's box up or not: the same chip) */
	}
	uint8_t s = emu_read8(live, D->custom + D->step);
	bool newKey = !mmbnDescKeyed || memcmp(k, mmbnDescKey, sizeof(k));
	if (newKey) mmbnDescTries = 0, mmbnDescWait = 0;
	bool retry = !mmbnDescHave && mmbnDescTries && mmbnDescTries < 3 && !mmbnDescWait;
	if ((s == D->chips || s == D->desc) && !work_busy(&mmbnDescWork) && (newKey || retry)) {
		size_t sz = emu_state_size(live);
		if (sz > mmbnDescJobSize) free(mmbnDescJob), mmbnDescJob = malloc(sz), mmbnDescJobSize = mmbnDescJob ? sz : 0;
		if (mmbnDescJob && emu_state_save(live, mmbnDescJob)) {
			memcpy(mmbnDescKey, k, sizeof(mmbnDescKey)), mmbnDescKeyed = true;
			snprintf(mmbnDescRom, sizeof(mmbnDescRom), "%s", rom);
			mmbnD = D;
			work_begin(&mmbnDescWork);
			/* in exact runs (the tests), and with no threads, taken here */
			if (emu_sync_work() || pthread_create(&mmbnDescThread, NULL, mmbn_desc_worker, NULL))
				mmbnDescThread = 0, mmbn_desc_worker(NULL);
			if (!mmbnDescThread && work_state(&mmbnDescWork) == WORK_READY) {
				memcpy(out, mmbnDescPx, PICTURE_BYTES), mmbnDescHave = true, mmbnDescTries = 0;
				work_reset(&mmbnDescWork);
			} else if (!mmbnDescThread && work_state(&mmbnDescWork) == WORK_FAILED) {
				++mmbnDescTries, mmbnDescWait = 30;
				work_reset(&mmbnDescWork);
			}
		}
	}
	return mmbnDescHave ? out : NULL;
}

/* the games' live pictures: the chip's description while choosing chips
 * (rule 7), the net's maps walking about (rule 6) */
static const uint32_t* mmbn1_live_view(Emu* live, const char* rom) {
	const uint32_t* d = mmbn_desc_view(live, rom, &mmbnDesc[0]);
	return d ? d : mmbn_live_view(live, rom);
}
static const uint32_t* mmbn2_live_view(Emu* live, const char* rom) {
	const uint32_t* d = mmbn_desc_view(live, rom, &mmbnDesc[1]);
	return d ? d : mmbn_live_view(live, rom);
}
static const uint32_t* mmbn3_live_view(Emu* live, const char* rom) {
	const uint32_t* d = mmbn_desc_view(live, rom, &mmbnDesc[2]);
	return d ? d : mmbn_live_view(live, rom);
}

static const char* mmbn_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "not a GBA screen";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (emu_read8(s, MMBN_STATE) != 4) return "not walking about";
	/* (on the net too: the map's shown there while walking about, MMBN-6,
	 * the status in its battles, MMBN-4) */
	mmbn_tap(s, K_START);
	int f = 0;
	while (f < 40 && emu_read8(s, MMBN_SMENU) != 4) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (emu_read8(s, MMBN_SMENU) != 4) return "START opened nothing";
	aw_run(s, 0, 3); /* (drawn) */
	if (emu_cancelled(s)) return "called off";
	/* the counter's frame rows and inside, kept: from a frame drawn with
	 * the menu's layer (BG0) alone (whatever is behind the counter, the
	 * net's paths, a Navi walking by, shows through it in places) */
	uint8_t* tmp = compose_state(s, 0);
	if (!tmp || !emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x01);
	emu_state_load(s, tmp); /* (the layers take effect as the display registers are loaded) */
	emu_frame(s, 0);
	BIG(uint32_t, money, 32 * GBA_W);
	if (!money) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(money, emu_fb(s), (sizeof(uint32_t) * (32 * GBA_W)));
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	if (emu_cancelled(s)) return "called off";
	if (!px_probes(money, mmbnMoney, 8, 8, 8)) return "no money counter";
	for (int i = 0; i < 8 && emu_read8(s, MMBN_SMENU + 6) != 2; ++i)
		mmbn_tap(s, emu_read8(s, MMBN_SMENU + 6) < 2 ? K_DOWN : K_UP);
	if (emu_read8(s, MMBN_SMENU + 6) != 2) return "MegaMan not reached in the menu";
	mmbn_tap(s, K_A);
	f = 0;
	while (f < 90 && !mmbn_megaman_up(s)) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (!mmbn_megaman_up(s)) return "the MegaMan screen didn't open";
	aw_run(s, 0, 4); /* (its values printed) */
	if (emu_cancelled(s)) return "called off";
	if (!som_probes(s, mmbnPanel, 8, 8, 8)) return "not the MegaMan screen";
	/* the panel, then the cursor arrow (BG2, left of the armor and the
	 * stats) from a frame drawn without BG2 there: the panel's grid (BG1) */
	BIG(uint32_t, panel, MMBN_PANEL_ROWS * GBA_W);
	if (!panel) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(panel, emu_fb(s), (sizeof(uint32_t) * (MMBN_PANEL_ROWS * GBA_W)));
	if (!emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x1B);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	for (int y = 20; y < MMBN_PANEL_ROWS; ++y) {
		for (int x = 112; x <= 139; ++x) panel[y * GBA_W + x] = emu_fb(s)[y * GBA_W + x];
	}
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	/* the frame: edge, money, panel, edge, centred top to bottom */
	for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] = 0xFF000000;
	int all = 2 * MMBN_EDGE + MMBN_MONEY_H + MMBN_PANEL_ROWS, y0 = (GBA_H - all) / 2;
	int glow0 = (GBA_W - (GBA_W - MMBN_GLOW_X)) / 2; /* (the glow in the middle) */
	for (int e = 0; e < 2; ++e) {
		int from = e ? 32 - MMBN_EDGE : 0, to = e ? y0 + all - MMBN_EDGE : y0;
		for (int r = 0; r < MMBN_EDGE; ++r) {
			const uint32_t* src = &money[(from + r) * GBA_W];
			for (int x = 0; x < GBA_W; ++x) {
				int g = x - glow0;
				out[(to + r) * GBA_W + x] = g >= 0 && g < GBA_W - MMBN_GLOW_X ? src[MMBN_GLOW_X + g] : src[MMBN_PLAIN_X];
			}
		}
	}
	/* the counter's row in the panel's top row's colour (its own lighter
	 * grey behind the amount too), so the two read as one piece */
	uint32_t head = panel[2 * GBA_W + 2], light = money[(MMBN_MONEY_Y + 6) * GBA_W + MMBN_MONEY_X + 2];
	for (int r = 0; r < MMBN_MONEY_H; ++r) {
		uint32_t* o = &out[(y0 + MMBN_EDGE + r) * GBA_W];
		const uint32_t* m = &money[(MMBN_MONEY_Y + r) * GBA_W];
		for (int x = 0; x < GBA_W; ++x) o[x] = x < MMBN_MONEY_X || m[x] == light ? head : m[x];
	}
	memcpy(&out[(y0 + MMBN_EDGE + MMBN_MONEY_H) * GBA_W], panel, (sizeof(uint32_t) * (MMBN_PANEL_ROWS * GBA_W)));
	return NULL;
}

/* ---------------------------------------------------------- Mega Man Battle Network 2
 *
 * The first game's second screen (docs/games/mega-man-battle-network-2.md):
 * walking about, MegaMan's status and money in one frame (MMBN2-2),
 * mmbn2_compose on the shadow core: START's menu opened, the money from its
 * box at the top right (its HP line left out), then the MegaMan screen's
 * panel (rows 0-95) with its cursor (a sprite) left out; put together as
 * the first game's, the box's orange edge across the screen above and
 * below. On the net, the area's map (MMBN2-6): mmbn_live_view, shared with
 * the first game (mmbnNet). Every release has the same RAM addresses. */
#define MMBN2_STATE 0x02009078  /* gManager.gameState: 4 walking about, 8 battle, 0x18 a PET menu */
#define MMBN2_FADING 0x02009073 /* gManager: a fade going */
#define MMBN2_AREA 0x02000DC4   /* gWorld: the area (halfword) */
#define MMBN2_HP 0x02001130     /* HP, then its maximum (what the MegaMan screen prints; gWorld +0x20 a copy) */
#define MMBN2_ZENNY 0x02000E34  /* gWorld: the money (word) */
#define MMBN2_SMENU 0x0200D580  /* START's menu: state (+0, 4 open), cursor (+6, 3 MegaMan) */
#define MMBN2_MENU 0x02007EA0   /* the PET's menus: which (+0, 0x0C MegaMan), step (+1, 4 open) */
/* START's box (BG0): x 146-239, rows 0-47; its outline and orange frame
 * rows 0-3 and 44-47, columns 146-151; inside x 152-239: the dark band
 * rows 4-7, HP rows 10-22, the money rows 26-38 */
#define MMBN2_BOX_X 152
#define MMBN2_BAND_Y 4
#define MMBN2_BAND_H 4
#define MMBN2_MONEY_Y 23        /* the money's rows, 3 above it to 4 below */
#define MMBN2_MONEY_H 20
#define MMBN2_BOX_H 48
#define MMBN2_EDGE 4
#define MMBN2_GLOW_X 160        /* its edges' glow, x 160-231 (72 wide), with plain orange either side */
#define MMBN2_GLOW_W 72
#define MMBN2_PLAIN_X 154
static const Probe mmbn2Panel[8] = { { 5, 5, 0x5A6B6B }, { 120, 3, 0x5A6B6B }, { 238, 10, 0x5A6B6B }, { 2, 50, 0x313939 },
                                     { 236, 60, 0x5A6B6B }, { 230, 90, 0x313939 }, { 120, 92, 0x313939 }, { 150, 94, 0x313939 } };
static const Probe mmbn2Money[8] = { { 146, 0, 0x313939 }, { 146, 47, 0x313939 }, { 148, 2, 0xCE5A39 }, { 148, 45, 0xCE5A39 },
                                     { 200, 1, 0xF78C00 }, { 200, 45, 0xF78C00 }, { 180, 5, 0x4A5A63 }, { 160, 25, 0x5A6B6B } };
/* the MegaMan screen's cursor (a 16x16 sprite at x 88, Japan's at 96), by
 * the STYLE / ATTACK / RAPID / CHARGE rows; MegaMan's sprites left of it */
#define MMBN2_CURSOR_X0 72
#define MMBN2_CURSOR_X1 119
#define MMBN2_CURSOR_Y0 16
#define MMBN2_LIGHT 0x10AD21    /* the stats' lights' dark green (21AD10), as the frame buffer holds it */
static bool mmbn2_megaman_up(Emu* s) {
	return emu_read8(s, MMBN2_STATE) == 0x18 && emu_read8(s, MMBN2_MENU) == 0x0C && emu_read8(s, MMBN2_MENU + 1) == 4 &&
	       !emu_read8(s, MMBN2_FADING);
}
static const char* mmbn2_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "not a GBA screen";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (emu_read8(s, MMBN2_STATE) != 4) return "not walking about";
	/* (on the net too: the map's shown there while walking about, MMBN2-6,
	 * the status in its battles, MMBN2-4) */
	mmbn_tap(s, K_START);
	int f = 0;
	while (f < 40 && emu_read8(s, MMBN2_SMENU) != 4) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (emu_read8(s, MMBN2_SMENU) != 4) return "START opened nothing";
	aw_run(s, 0, 3); /* (drawn) */
	if (emu_cancelled(s)) return "called off";
	/* the box, from a frame drawn with the menu's layer (BG0) alone */
	uint8_t* tmp = compose_state(s, 0);
	if (!tmp || !emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x01);
	emu_state_load(s, tmp); /* (the layers take effect as the display registers are loaded) */
	emu_frame(s, 0);
	static uint32_t box[MMBN2_BOX_H * GBA_W];
	memcpy(box, emu_fb(s), sizeof(box));
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	if (emu_cancelled(s)) return "called off";
	if (!px_probes(box, mmbn2Money, 8, 8, 8)) return "no money box";
	for (int i = 0; i < 10 && emu_read8(s, MMBN2_SMENU + 6) != 3; ++i)
		mmbn_tap(s, emu_read8(s, MMBN2_SMENU + 6) < 3 ? K_DOWN : K_UP);
	if (emu_read8(s, MMBN2_SMENU + 6) != 3) return "MegaMan not reached in the menu";
	mmbn_tap(s, K_A);
	f = 0;
	while (f < 90 && !mmbn2_megaman_up(s)) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (!mmbn2_megaman_up(s)) return "the MegaMan screen didn't open";
	aw_run(s, 0, 4); /* (its values printed) */
	if (emu_cancelled(s)) return "called off";
	if (!som_probes(s, mmbn2Panel, 8, 8, 8)) return "not the MegaMan screen";
	/* the panel, its flashing lights steady (MMBN2-2: with a PowerUP to use,
	 * some flash in a 16-frame cycle, 8 frames bright, 8 as they are): taken
	 * twice, 8 frames apart, the one with more of the lights' dark green
	 * kept; then the cursor (a sprite, by the rows) from a frame drawn
	 * without sprites there (MegaMan's are left of it) */
	BIG(uint32_t, panel, MMBN_PANEL_ROWS * GBA_W);
	if (!panel) return "out of memory"; /* (no memory for it: issue #140) */
	uint8_t* tmp2 = compose_state(s, 1);
	memcpy(panel, emu_fb(s), (sizeof(uint32_t) * (MMBN_PANEL_ROWS * GBA_W)));
	if (!emu_state_save(s, tmp)) return "state save failed";
	int dark[2] = { 0, 0 };
	for (int i = 0; i < MMBN_PANEL_ROWS * GBA_W; ++i) dark[0] += (panel[i] & 0xFFFFFF) == MMBN2_LIGHT;
	aw_run(s, 0, 8);
	if (emu_cancelled(s)) return "called off";
	for (int i = 0; i < MMBN_PANEL_ROWS * GBA_W; ++i) dark[1] += (emu_fb(s)[i] & 0xFFFFFF) == MMBN2_LIGHT;
	if (dark[1] > dark[0] && mmbn2_megaman_up(s) && som_probes(s, mmbn2Panel, 8, 8, 8)) {
		memcpy(panel, emu_fb(s), (sizeof(uint32_t) * (MMBN_PANEL_ROWS * GBA_W)));
		if (!tmp2 || !emu_state_save(s, tmp2)) return "state save failed";
		memcpy(tmp, tmp2, emu_state_size(s));
	}
	emu_layers(s, 0x0F);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	for (int y = MMBN2_CURSOR_Y0; y < MMBN_PANEL_ROWS; ++y)
		for (int x = MMBN2_CURSOR_X0; x <= MMBN2_CURSOR_X1; ++x) panel[y * GBA_W + x] = emu_fb(s)[y * GBA_W + x];
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	/* the frame: edge, money, panel, edge, centred top to bottom */
	for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] = 0xFF000000;
	int all = 2 * MMBN2_EDGE + MMBN2_BAND_H + MMBN2_MONEY_H + MMBN_PANEL_ROWS, y0 = (GBA_H - all) / 2;
	int glow0 = (GBA_W - MMBN2_GLOW_W) / 2; /* (the glow in the middle) */
	for (int e = 0; e < 2; ++e) {
		int from = e ? MMBN2_BOX_H - MMBN2_EDGE : 0, to = e ? y0 + all - MMBN2_EDGE : y0;
		for (int r = 0; r < MMBN2_EDGE; ++r) {
			const uint32_t* src = &box[(from + r) * GBA_W];
			for (int x = 0; x < GBA_W; ++x) {
				int g = x - glow0;
				out[(to + r) * GBA_W + x] = g >= 0 && g < MMBN2_GLOW_W ? src[MMBN2_GLOW_X + g] : src[MMBN2_PLAIN_X];
			}
		}
	}
	/* the box's dark band carried across the screen, then the money's rows
	 * in the panel's top row's colour (the box's lighter grey too), so the
	 * two read as one piece */
	uint32_t head = panel[2 * GBA_W + 2], light = box[(MMBN2_MONEY_Y + 1) * GBA_W + MMBN2_BOX_X + 2];
	int y = y0 + MMBN2_EDGE;
	for (int r = 0; r < MMBN2_BAND_H; ++r, ++y) {
		const uint32_t* m = &box[(MMBN2_BAND_Y + r) * GBA_W];
		for (int x = 0; x < GBA_W; ++x) out[y * GBA_W + x] = m[x < MMBN2_BOX_X ? MMBN2_BOX_X : x];
	}
	for (int r = 0; r < MMBN2_MONEY_H; ++r, ++y) {
		const uint32_t* m = &box[(MMBN2_MONEY_Y + r) * GBA_W];
		for (int x = 0; x < GBA_W; ++x) out[y * GBA_W + x] = x < MMBN2_BOX_X || m[x] == light ? head : m[x];
	}
	memcpy(&out[y * GBA_W], panel, (sizeof(uint32_t) * (MMBN_PANEL_ROWS * GBA_W)));
	return NULL;
}

/* ---------------------------------------------------------- Mega Man Battle Network 3
 *
 * Blue and White (docs/games/mega-man-battle-network-3.md): walking about,
 * MegaMan's status, money and bug frags in one picture (MMBN3-2),
 * mmbn3_compose on the shadow core: START's menu opened, its ZENNY and BUG
 * FRAG boxes kept, then the MegaMan screen: its window drawn without the
 * NAVIGATOR box (BG3: the screen's own menu, its cursor and MegaMan's
 * face) or the arrow by the MEGA BUSTER box, the window's grid where the
 * box was, and the two boxes laid on that grid side by side. On the net,
 * the area's map (MMBN3-6): mmbn_live_view, shared with the first two
 * games (mmbnNet). Every release has the same RAM addresses (the code's
 * table of RAM pointers, at 0x4C0, is the same in all twelve dumps). */
#define MMBN3_STATE 0x020097F8  /* gManager (0x020097F0) + 8: 4 walking about, 8 battle, 0x18 a PET menu, 0x20 game over */
#define MMBN3_FADING 0x020097F3 /* gManager + 3: a fade going */
#define MMBN3_AREA 0x02001884   /* gWorld (0x02001880) + 4: the area (halfword) */
#define MMBN3_HP 0x020018A0     /* HP, then its maximum */
#define MMBN3_ZENNY 0x020018F4  /* the money (word) */
#define MMBN3_BUGS 0x020018F8   /* bug frags (halfword) */
#define MMBN3_SMENU 0x0200DE50  /* START's menu: state (+0, 4 open), cursor (+6, 3 MegaMan) */
#define MMBN3_MENU 0x020093D0   /* the PET's menus: which (+0, 0x0C MegaMan), step (+1, 4 open) */
/* START's ZENNY and BUG FRAG boxes (their white outline x 126-213, their
 * shadow two pixels right and below: 90 x 30 with it), at rows 52 and 84 */
#define MMBN3_BOX_X 126
#define MMBN3_BOX_W 90
#define MMBN3_BOX_H 30
#define MMBN3_ZENNY_Y 52
#define MMBN3_BUGS_Y 84
/* the MegaMan screen: its NAVIGATOR box from row 94 down; MegaMan and his
 * style's name left of x 120, the MEGA BUSTER box's arrow at x 224 */
#define MMBN3_NAV_Y 94
#define MMBN3_SPRITES_X 120
#define MMBN3_GAP 8             /* between the two boxes */
static const Probe mmbn3Boxes[8] = { { 126, 52, 0xF7FFFF }, { 126, 79, 0xF7FFFF }, { 126, 84, 0xF7FFFF }, { 126, 111, 0xF7FFFF },
                                     { 200, 55, 0x7B7B7B }, { 200, 87, 0x7B7B7B }, { 130, 80, 0x7B7B7B }, { 130, 100, 0xADADAD } };
/* the MegaMan screen's window (drawn without BG3): its frame, its heading
 * bar, HP's box and the MEGA BUSTER box's inside */
static const Probe mmbn3Panel[8] = { { 2, 2, 0xE7E7E7 }, { 60, 3, 0x7B7B7B }, { 200, 3, 0x7B7B7B }, { 1, 50, 0xF7FFFF },
                                     { 10, 40, 0x5A5A5A }, { 5, 150, 0xE7E7E7 }, { 234, 150, 0xE7E7E7 }, { 120, 159, 0x292929 } };
/* White's PET (A6Bx, Japan's Rockman EXE 3 too) is blue where Blue's is grey */
static const Probe mmbn3BoxesW[8] = { { 126, 52, 0xF7FFFF }, { 126, 79, 0xF7FFFF }, { 126, 84, 0xF7FFFF }, { 126, 111, 0xF7FFFF },
                                      { 200, 55, 0x6373C6 }, { 200, 87, 0x6373C6 }, { 130, 80, 0x6373C6 }, { 130, 100, 0x7B9CDE } };
static const Probe mmbn3PanelW[8] = { { 2, 2, 0xCEE7FF }, { 60, 3, 0x6373C6 }, { 200, 3, 0x6373C6 }, { 1, 50, 0xF7FFFF },
                                      { 10, 40, 0x4A637B }, { 5, 150, 0xCEE7FF }, { 234, 150, 0xCEE7FF }, { 120, 159, 0x292929 } };
static bool mmbn3_megaman_up(Emu* s) {
	return emu_read8(s, MMBN3_STATE) == 0x18 && emu_read8(s, MMBN3_MENU) == 0x0C && emu_read8(s, MMBN3_MENU + 1) == 4 &&
	       !emu_read8(s, MMBN3_FADING);
}
static const char* mmbn3_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "not a GBA screen";
	bool white = s->gameCode[1] == '6';
	const Probe* boxes = white ? mmbn3BoxesW : mmbn3Boxes;
	const Probe* panel = white ? mmbn3PanelW : mmbn3Panel;
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (emu_read8(s, MMBN3_STATE) != 4) return "not walking about";
	/* (START's menu already open in the game: left as it is) */
	if (emu_read8(s, MMBN3_SMENU) != 4) mmbn_tap(s, K_START);
	int f = 0;
	while (f < 40 && emu_read8(s, MMBN3_SMENU) != 4) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (emu_read8(s, MMBN3_SMENU) != 4) return "START opened nothing";
	/* (its boxes drawn about 15 frames after it opens) */
	f = 0;
	while (f < 40 && !som_probes(s, boxes, 8, 8, 8) && !emu_cancelled(s)) emu_frame(s, 0), ++f;
	aw_run(s, 0, 2);
	if (emu_cancelled(s)) return "called off";
	if (!som_probes(s, boxes, 8, 8, 8)) return "no ZENNY and BUG FRAG boxes";
	static uint32_t box[2][MMBN3_BOX_H * MMBN3_BOX_W];
	for (int b = 0; b < 2; ++b)
		for (int r = 0; r < MMBN3_BOX_H; ++r)
			memcpy(&box[b][r * MMBN3_BOX_W], &emu_fb(s)[((b ? MMBN3_BUGS_Y : MMBN3_ZENNY_Y) + r) * GBA_W + MMBN3_BOX_X],
			       MMBN3_BOX_W * sizeof(uint32_t));
	for (int i = 0; i < 10 && emu_read8(s, MMBN3_SMENU + 6) != 3; ++i)
		mmbn_tap(s, emu_read8(s, MMBN3_SMENU + 6) < 3 ? K_DOWN : K_UP);
	if (emu_read8(s, MMBN3_SMENU + 6) != 3) return "MegaMan not reached in the menu";
	mmbn_tap(s, K_A);
	f = 0;
	while (f < 90 && !mmbn3_megaman_up(s)) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (!mmbn3_megaman_up(s)) return "the MegaMan screen didn't open";
	aw_run(s, 0, 4); /* (its values printed) */
	if (emu_cancelled(s)) return "called off";
	/* the window without the NAVIGATOR box (BG3) or sprites, then MegaMan
	 * (sprites, under BG2's style name) from a frame with sprites, left of
	 * the MEGA BUSTER box and above the NAVIGATOR box */
	BIG(uint8_t, tmp, 0x80000);
	if (!tmp) return "out of memory"; /* (no memory for it: issue #140) */
	if (emu_state_size(s) > (sizeof(uint8_t) * (0x80000)) || !emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x06);
	emu_state_load(s, tmp); /* (the layers take effect as the display registers are loaded) */
	emu_frame(s, 0);
	bool ok = som_probes(s, panel, 8, 8, 8);
	memcpy(out, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
	emu_layers(s, 0x16);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	for (int y = 0; y < MMBN3_NAV_Y; ++y)
		memcpy(&out[y * GBA_W], &emu_fb(s)[y * GBA_W], MMBN3_SPRITES_X * sizeof(uint32_t));
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	if (!ok) return "not the MegaMan screen";
	/* the two boxes side by side, in the middle of the grid where the
	 * NAVIGATOR box was (their shadows' outer corners, the PET's grey,
	 * left out) */
	int x0 = (GBA_W - 2 * MMBN3_BOX_W - MMBN3_GAP) / 2, y0 = MMBN3_NAV_Y + (GBA_H - 6 - MMBN3_NAV_Y - MMBN3_BOX_H) / 2;
	for (int b = 0; b < 2; ++b)
		for (int r = 0; r < MMBN3_BOX_H; ++r)
			for (int c = 0; c < MMBN3_BOX_W; ++c) {
				if ((c >= MMBN3_BOX_W - 2 && r < 2) || (c < 2 && r >= MMBN3_BOX_H - 2)) continue;
				out[(y0 + r) * GBA_W + x0 + b * (MMBN3_BOX_W + MMBN3_GAP) + c] = box[b][r * MMBN3_BOX_W + c];
			}
	return NULL;
}

/* ---------------------------------------------------------- Mega Man Battle Network 4
 *
 * Red Sun and Blue Moon (docs/games/mega-man-battle-network-4.md). Walking
 * about, in the real world and on the net, the second screen is the PET's
 * MegaMan screen with START's ZENNY and BUG FRAG boxes where its message box
 * was (MMBN4-2): mmbn4_compose on the shadow core, START's menu opened and
 * its boxes taken, then the MegaMan screen: its top (rows 0-99) drawn with
 * BG1, BG2 and the sprites left of x 200 (the souls' emblems and MegaMan,
 * not the arrow to the next page), the rest with BG1 and BG2 alone (the
 * grid the game draws under the message box, BG3), the two boxes put on
 * that grid. Kept through battles (MMBN4-4). The world's block (HP, the
 * area, the money) moves in RAM (an anti-cheat shift), so it's read through
 * its pointer in the game's toolkit: mmbn4_virt. Every release has the same
 * RAM addresses; Red Sun's PET is red, Blue Moon's purple (the probes are
 * colours both share). */
#define MMBN4_MODE 0x0200A7E0   /* 0 title, 4 walking about, 8 battle, 0x18 game over, 0x1C a PET screen */
#define MMBN4_WORLDP 0x02009EB0 /* the toolkit's pointer to the world (+4 area, +0x20 HP, +0x22 its maximum, +0x74 money) */
#define MMBN4_SMENU 0x0200F770  /* START's menu: state (+0, 4 open), cursor (+4, 3 MegaMan) */
#define MMBN4_PET 0x0200A450    /* the PET's screens: which (+0, 0x0C MegaMan), step (+1, 4 open) */
#define MMBN4_V_HP 0xF0000040   /* HP and its maximum (a word) */
#define MMBN4_V_AREA 0xF0000041 /* the area and sub-area */
#define MMBN4_V_MONEY 0xF0000042
#define MMBN4_TOP 100           /* the MegaMan screen's rows kept whole (its message box from row 94 is BG3) */
#define MMBN4_OBJ_X 200         /* its sprites left of this (the arrow to the next page is at x 225-230) */
/* START's boxes (sprites): x 133-220 with the shadow to 222; ZENNY rows
 * 61-88, BUG FRAG 90-117, each with its shadow row below */
#define MMBN4_BOX_X 133
#define MMBN4_BOX_W 90
#define MMBN4_BOX_H 29
#define MMBN4_ZENNY_Y 61
#define MMBN4_BUG_Y 90
/* where they go: under the HP box (from x 20) and under the buster's box
 * (its outline at x 228), in the middle of the grid's rows 96-153 */
#define MMBN4_ZENNY_TO_X 20
#define MMBN4_BUG_TO_X 141
#define MMBN4_BOXES_TO_Y 110
static const Probe mmbn4Panel[8] = { { 22, 18, 0x4A637B }, { 98, 29, 0x4A637B }, { 120, 30, 0xF7FFF7 }, { 120, 60, 0xF7FFF7 },
                                     { 120, 85, 0xF7FFF7 }, { 140, 16, 0xF7FFF7 }, { 0, 50, 0x292929 }, { 239, 50, 0x292929 } };
static const Probe mmbn4Boxes[8] = { { 133, 61, 0xF7FFF7 }, { 220, 61, 0xF7FFF7 }, { 133, 88, 0xF7FFF7 }, { 220, 88, 0xF7FFF7 },
                                     { 133, 90, 0xF7FFF7 }, { 220, 117, 0xF7FFF7 }, { 180, 61, 0xF7FFF7 }, { 180, 117, 0xF7FFF7 } };

static uint32_t mmbn4_world(Emu* e) {
	uint32_t p = emu_read32(e, MMBN4_WORLDP);
	return p >= 0x02000000 && p < 0x0203FF00 ? p : 0;
}
static uint32_t mmbn4_virt(Emu* e, uint32_t addr) {
	uint32_t w = mmbn4_world(e);
	if (!w) return 0;
	if (addr == MMBN4_V_HP) return emu_read32(e, w + 0x20);
	if (addr == MMBN4_V_AREA) return emu_read16(e, w + 4);
	if (addr == MMBN4_V_MONEY) return emu_read32(e, w + 0x74);
	return 0;
}
static bool mmbn4_megaman_up(Emu* s) {
	return emu_read8(s, MMBN4_MODE) == 0x1C && emu_read8(s, MMBN4_PET) == 0x0C && emu_read8(s, MMBN4_PET + 1) == 4;
}
/* one of START's boxes onto the picture: the box, then its shadow (2
 * pixels right of it from its third row, a row below it from its third
 * column), the menu's own colour beside the shadow left out */
static void mmbn4_box(uint32_t* out, const uint32_t* menu, int fromY, int toX, int toY) {
	for (int r = 0; r < MMBN4_BOX_H; ++r)
		for (int c = 0; c < MMBN4_BOX_W; ++c) {
			bool box = c < MMBN4_BOX_W - 2 && r < MMBN4_BOX_H - 1;
			bool shadow = (c >= MMBN4_BOX_W - 2 && r >= 2) || (r == MMBN4_BOX_H - 1 && c >= 2);
			if (box || shadow) out[(toY + r) * GBA_W + toX + c] = menu[(fromY + r) * GBA_W + MMBN4_BOX_X + c] | 0xFF000000;
		}
}
/* ---- the net's area maps (MMBN4-6, an exception: see the rules file)
 *
 * As the first games' (mmbn_live_view): the game draws a whole screen of
 * the net's paths (BG1, raised floors BG2; BG3 the backdrop, left out) at
 * once when its camera jumps. A copy of the game is given the live game's
 * state once MegaMan has been in a new area of the net for half a second,
 * the camera's bounds opened up, and MegaMan set down a screen at a time
 * (camera = (x + y, (y - x) / 2), as the first games'); each frame's BG1
 * and BG2 go into the area's picture where the camera was. The area's
 * extent is its camera bounds (gCamera +0x14..+0x23, as the first games')
 * and half a screen round them. MegaMan's head, the marker, as theirs. */
#define MMBN4_CAM 0x0200A380    /* cameraX (+4), cameraY (+6), the player's position pointer (+0x10), bounds (+0x14..0x23) */
/* a pixel of the backdrop made magenta (mmbn_iso_magenta), however the
 * renderer widened it (red and blue full, no green: no path's colour) */
static bool mmbn4_is_magenta(uint32_t c) {
	return (c & 0xFF) >= 0xF0 && ((c >> 8) & 0xFF) < 0x10 && ((c >> 16) & 0xFF) >= 0xF0;
}

/* A game whose net is drawn as the fourth game's (Battle Network 4 and 6):
 * what differs between them */
typedef struct {
	MmbnMap map;
	pthread_t thread;
	WorkHandoff work;
	uint8_t* job;        /* the state it starts from */
	size_t jobSize;
	char rom[1024];      /* the ROM the map is asked for */
	char opened[1024];   /* the one the copy holds (opened again for another:
	                      * Red Sun, then Blue Moon from the game list, the copy
	                      * still held Red Sun and no map was made) */
	Emu emu;
	bool emuOpen;
	/* the frame thread's, as mmbnSettledArea... (reset by profiles_shutdown) */
	uint16_t settledArea, earlyArea;
	int settledFor, early;
} MmbnIsoRun;
typedef struct {
	const char* name;           /* for the log */
	uint32_t cam;               /* the camera: cameraX (+4), cameraY (+6) */
	uint8_t posAt;              /* +posAt: the player's position pointer */
	uint8_t boundsAt;           /* +boundsAt: its bounds, x0, x1, y1, y0 (words, 16.16) */
	uint32_t pal[2];            /* the IWRAM buffers the game copies its palette from every frame */
	int8_t arriveAt;            /* his arrival: the byte at his position + arriveAt ... */
	uint8_t arriving;           /* ... is this until it's over */
	uint8_t (*mode)(Emu*);      /* 4: walking about */
	uint8_t pet;                /* mode(): a PET screen (the map stays up) */
	uint16_t (*area)(Emu*);     /* the area and sub-area */
	uint8_t homeFloor;          /* an area (its low byte) whose BG3 is its floor, kept; 0: none */
	MmbnIsoRun* run;
} MmbnIso;

/* the backdrop colour (palette 0) made magenta, so what's transparent can
 * be told: the game copies its palette from two buffers in IWRAM every
 * frame (Lan's homepage animates its backdrop), so those too */
static void mmbn_iso_magenta(Emu* e, const MmbnIso* G) {
	emu_write16(e, 0x05000000, 0x7C1F);
	emu_write16(e, G->pal[0], 0x7C1F);
	emu_write16(e, G->pal[1], 0x7C1F);
}
/* a frame drawn with the backdrop magenta: Lan's homepage animates its
 * colours, and on one frame in 30 (Blue Moon's) the game puts its own back
 * before the frame is drawn (MegaMan's head came out as a block of its blue).
 * Told by the palette after the frame holding the game's own colour (not our
 * magenta, nor it faded by a fade) and the frame showing that colour; the
 * palette alone can't tell, as Red Sun's homepage puts its colour back after
 * every frame is drawn. Then again, a few times at most */
static bool mmbn_iso_frame_magenta(Emu* e, const MmbnIso* G) {
	for (int k = 0; k < 4; ++k) {
		mmbn_iso_magenta(e, G);
		emu_frame(e, 0);
		uint16_t v = emu_read16(e, 0x05000000);
		uint32_t r = v & 31, g = (v >> 5) & 31, b = (v >> 10) & 31;
		if (!g && r == b) return true; /* (magenta, or it faded) */
		uint32_t own = (r << 3 | r >> 2) | (g << 3 | g >> 2) << 8 | (b << 3 | b >> 2) << 16;
		const uint32_t* fb = emu_fb(e);
		bool theirs = false;
		for (int i = 0; i < GBA_W * GBA_H && !theirs; ++i) theirs = (fb[i] & 0xFFFFFF) == own;
		if (!theirs) return true;
	}
	return false;
}

static bool mmbn_iso_walking(Emu* e, const MmbnIso* G, uint16_t area) {
	return G->mode(e) == 4 && G->area(e) == area;
}
/* his arrival (warped in, jacked in, on a link pad): he's the cyan shape
 * he arrives as, and doesn't turn; the camera stays put till it's over */
static bool mmbn_iso_arriving(Emu* e, const MmbnIso* G, uint32_t pos) {
	return emu_read8(e, pos + G->arriveAt) == G->arriving;
}
/* the copy, from the job's state, its camera's bounds opened and MegaMan
 * set down where the camera's to be (cx, cy), on the ground */
static void mmbn_iso_set_down(Emu* e, const MmbnIso* G, uint32_t pos, int cx, int cy) {
	emu_state_load(e, G->run->job);
	emu_write32(e, G->cam + G->boundsAt, (uint32_t) (-30000 * 65536));
	emu_write32(e, G->cam + G->boundsAt + 4, (uint32_t) (30000 * 65536));
	emu_write32(e, G->cam + G->boundsAt + 8, (uint32_t) (30000 * 65536));
	emu_write32(e, G->cam + G->boundsAt + 12, (uint32_t) (-30000 * 65536));
	int x = (cx - 2 * cy) / 2, y = (cx + 2 * cy) / 2;
	for (int c = 0; c < 2; ++c) { /* (his position and its copy) */
		emu_write32(e, pos + 0x0C * c, (uint32_t) (x * 65536));
		emu_write32(e, pos + 0x0C * c + 4, (uint32_t) (y * 65536));
		emu_write32(e, pos + 0x0C * c + 8, 0);
	}
}
static bool mmbn_iso_look(Emu* e, const MmbnIso* G, uint16_t area, uint32_t pos, int cx, int cy, unsigned layers, int* camx, int* camy) {
	emu_layers(e, layers); /* (layers take effect as a state's registers load) */
	mmbn_iso_set_down(e, G, pos, cx, cy);
	for (int f = 0; f < MMBN_SETTLE; ++f) emu_frame_blind(e, 0);
	bool clear = mmbn_iso_frame_magenta(e, G);
	*camx = (int16_t) emu_read16(e, G->cam + 4), *camy = (int16_t) emu_read16(e, G->cam + 6);
	return clear && mmbn_iso_walking(e, G, area);
}
/* his head, facing the camera, set down in a corner of the area (as mmbn_head) */
static void mmbn_iso_head(Emu* e, const MmbnIso* G, uint16_t area, uint32_t pos, MmbnMap* m) {
	m->headW = m->headH = 0;
	emu_layers(e, 0x10);
	mmbn_iso_set_down(e, G, pos, m->x0 + 40, m->y0 + 60); /* (a corner: nothing else there) */
	/* (first the end of his arrival: just after a warp he's still the cyan
	 * shape he arrives as, and doesn't turn; about 90 frames) */
	for (int f = 0; f < 150 && mmbn_iso_arriving(e, G, pos); ++f) emu_frame_blind(e, 0);
	for (int f = 0; f < 2; ++f) emu_frame_blind(e, K_DOWN);
	for (int f = 0; f < 20; ++f) emu_frame_blind(e, 0);
	bool clear = mmbn_iso_frame_magenta(e, G);
	emu_layers(e, 0x1F);
	if (!clear) return;
	if (!mmbn_iso_walking(e, G, area)) return;
	int x = (int32_t) emu_read32(e, pos) >> 16, y = (int32_t) emu_read32(e, pos + 4) >> 16;
	int camx = (int16_t) emu_read16(e, G->cam + 4), camy = (int16_t) emu_read16(e, G->cam + 6);
	int fx = x + y - camx + GBA_W / 2, fy = (y - x) / 2 - camy + GBA_H / 2; /* his feet on the screen */
	if (fx < 12 || fx > GBA_W - 12 || fy < 48 || fy > GBA_H) return;
	const uint32_t* fb = emu_fb(e);
	int top = -1, wid[16] = { 0 };
	for (int r = fy - 48; r < fy && top < 0; ++r)
		for (int c = fx - 12; c < fx + 12; ++c)
			if (!mmbn4_is_magenta(fb[r * GBA_W + c])) top = r;
	if (top < 0) return;
	int h = 0, widest = 0;
	for (; h < 16 && top + h < fy; ++h) {
		for (int c = fx - 12; c < fx + 12; ++c) wid[h] += !mmbn4_is_magenta(fb[(top + h) * GBA_W + c]);
		if (wid[h] > widest) widest = wid[h];
		if (h > 4 && wid[h] < widest && h + 1 < 16) { /* (the chin) */
			int next = 0;
			for (int c = fx - 12; c < fx + 12; ++c) next += !mmbn4_is_magenta(fb[(top + h + 1) * GBA_W + c]);
			if (next > wid[h]) {
				++h;
				break;
			}
		}
	}
	for (int r = 0; r < h; ++r)
		for (int c = 0; c < 24; ++c) {
			uint32_t px = fb[(top + r) * GBA_W + fx - 12 + c] & 0xFFFFFF;
			m->head[r * 24 + c] = mmbn4_is_magenta(px) ? 0 : px | 0xFF000000;
		}
	m->headW = 24, m->headH = h, m->headDown = fy - top;
}
/* a screen's worth of the map around (tx, ty) with something never seen in it.
 * spots: also where to stand to see the parts cut off, that is drawn pixels
 * (a path) beside never-seen ones, up to n of them a little apart (the empty
 * backdrop round the area's edges gives none); their number */
static int mmbn4_unseen(const MmbnMap* m, int tx, int ty, int (*spots)[2], int n) {
	int found = 0;
	bool any = false;
	for (int y = ty - GBA_H / 2; y < ty + GBA_H / 2; y += 4)
		for (int x = tx - GBA_W / 2; x < tx + GBA_W / 2; x += 4) {
			int px = x - m->x0, py = y - m->y0;
			if (px < 0 || py < 0 || px >= m->w || py >= m->h || m->px[(size_t) py * m->w + px]) continue;
			any = true;
			for (int d = 0; d < 4 && found < n; ++d) {
				int nx = px + (d == 0 ? 4 : d == 1 ? -4 : 0), ny = py + (d == 2 ? 4 : d == 3 ? -4 : 0);
				if (nx < 0 || ny < 0 || nx >= m->w || ny >= m->h || m->px[(size_t) ny * m->w + nx] >> 24 != 0xFF) continue;
				/* (further onto the path where it goes on: its edge may not be walkable) */
				int fx = px + (nx - px) * 6, fy = py + (ny - py) * 6;
				if (fx >= 0 && fy >= 0 && fx < m->w && fy < m->h && m->px[(size_t) fy * m->w + fx] >> 24 == 0xFF) nx = fx, ny = fy;
				bool nearby = false;
				for (int k = 0; k < found && !nearby; ++k) nearby = abs(spots[k][0] - (nx + m->x0)) < 48 && abs(spots[k][1] - (ny + m->y0)) < 32;
				if (!nearby) spots[found][0] = nx + m->x0, spots[found][1] = ny + m->y0, ++found;
			}
		}
	return n ? found : any;
}
static void* mmbn_iso_worker(void* arg) {
	const MmbnIso* G = arg;
	MmbnIsoRun* R = G->run;
	Emu* e = &R->emu;
	MmbnMap* m = &R->map;
	struct timespec t0;
	clock_gettime(CLOCK_MONOTONIC, &t0);
	const char* why = NULL;
	if (R->emuOpen && strcmp(R->opened, R->rom)) emu_close(e), R->emuOpen = false; /* (another game) */
	if (!R->emuOpen && (R->emuOpen = emu_open(e, R->rom, NULL, false))) snprintf(R->opened, sizeof(R->opened), "%s", R->rom);
	if (!R->emuOpen && (why = "the ROM didn't open")) goto out;
	if (!emu_state_load(e, R->job) && (why = "the game's moment didn't load")) goto out;
	uint16_t area = m->area;
	uint32_t pos = emu_read32(e, G->cam + G->posAt);
	if ((pos < 0x02000000 || pos >= 0x02040000) && (why = "no position")) goto out;
	/* (arriving, the camera stays put till his arrival is over, about 70
	 * frames, and is free a few frames after. The copy plays it out first
	 * and starts every look from there, rather than failing "the camera isn't
	 * following him yet" and trying again a second later, twice or more:
	 * MegaMan's status, not the map, for seconds on the device. Battle
	 * Network 4's arrival byte is also stepping onto a pad to leave: then the
	 * area changes, and the moment is kept as it was) */
	if (mmbn_iso_arriving(e, G, pos)) {
		for (int f = 0; f < 150 && mmbn_iso_arriving(e, G, pos); ++f) emu_frame_blind(e, 0);
		for (int f = 0; f < 10; ++f) emu_frame_blind(e, 0);
		if (mmbn_iso_walking(e, G, area) && emu_read32(e, G->cam + G->posAt) == pos) {
			if (!emu_state_save(e, R->job) && (why = "the game's moment didn't save")) goto out;
		} else if (!emu_state_load(e, R->job) && (why = "the game's moment didn't load")) goto out;
	}
	int W = m->w, H = m->h, X0 = m->x0, Y0 = m->y0, cx, cy;
	if (!mmbn_iso_look(e, G, area, pos, X0 + W / 2, Y0 + H / 2, 0, &cx, &cy) && (why = "he can't be set down")) goto out;
	if ((cx < X0 + W / 2 - 16 || cx > X0 + W / 2 + 16 || cy < Y0 + H / 2 - 16 || cy > Y0 + H / 2 + 16) &&
	    (why = "the camera isn't following him yet"))
		m->early = true;
	if (why) goto out;
	/* the paths and raised floors and walls (BG1, BG2): a layer drawn
	 * somewhere and not everywhere (a layer with nothing transparent is a
	 * backdrop) */
	unsigned layers = 0;
	for (int L = 1; L <= 2 && !work_stopping(&R->work); ++L) {
		long clear = 0, drawn = 0;
		for (int k = 0; k < 9 && !work_stopping(&R->work); ++k) {
			if (!mmbn_iso_look(e, G, area, pos, X0 + W * (1 + k % 3) / 4, Y0 + H * (1 + k / 3) / 4, 1u << L, &cx, &cy)) continue;
			const uint32_t* fb = emu_fb(e);
			for (int i = 0; i < GBA_W * GBA_H; ++i) {
				if (mmbn4_is_magenta(fb[i])) ++clear;
				else ++drawn;
			}
		}
		if (drawn && clear) layers |= 1u << L;
	}
	/* (BG3 is the net's backdrop, left out: it fills the screen; but a
	 * homepage's patterned floor, which fills its screens there too, is kept) */
	if (G->homeFloor && (area & 0xFF) == G->homeFloor) layers |= 1u << 3;
	if (!layers && !work_stopping(&R->work) && (why = "nothing drawn")) goto out;
	/* a second pass over the screens with something never seen: set down a
	 * little way off. The game puts him back where he stood when a spot isn't
	 * free (off the paths, or a Navi there: it varies with the moment), so a
	 * screen can be missed from both (arriving back in ACDC Area from Lan's
	 * homepage left paths cut off, a third of it black); then on the path
	 * beside each part still cut off, a few at most */
	enum { MMBN_ISO_SPOTS = 6 };
	for (int pass = 0; pass < 2 && !work_stopping(&R->work); ++pass)
		for (int ty0 = Y0 + GBA_H / 2; ty0 < Y0 + H + GBA_H / 2 && !work_stopping(&R->work); ty0 += GBA_H - 8)
			for (int tx0 = X0 + GBA_W / 2; tx0 < X0 + W + GBA_W / 2 && !work_stopping(&R->work); tx0 += GBA_W - 8) {
				int tx = tx0 < X0 + W - GBA_W / 2 ? tx0 : X0 + W - GBA_W / 2, ty = ty0 < Y0 + H - GBA_H / 2 ? ty0 : Y0 + H - GBA_H / 2;
				int spots[MMBN_ISO_SPOTS][2], nSpots = 0, next = 0, rounds = 0;
				for (int t = 0; !work_stopping(&R->work); ++t) {
					int lx = tx, ly = ty;
					if (pass && t == 0) {
						if (!mmbn4_unseen(m, tx, ty, NULL, 0)) break;
						lx += 24, ly += 16;
					} else if (pass) {
						if (next == nSpots) {
							/* (again from what's still cut off: two rounds at most) */
							if (++rounds > 2 || !(nSpots = mmbn4_unseen(m, tx, ty, spots, MMBN_ISO_SPOTS))) break;
							next = 0;
						}
						lx = spots[next][0], ly = spots[next][1], ++next;
					} else if (t) break;
					if (mmbn_iso_look(e, G, area, pos, lx, ly, layers, &cx, &cy)) {
						const uint32_t* fb = emu_fb(e);
						for (int sy = 0; sy < GBA_H; ++sy) {
							int py = cy - GBA_H / 2 + sy - Y0;
							if (py < 0 || py >= H) continue;
							for (int sx = 0; sx < GBA_W; ++sx) {
								int qx = cx - GBA_W / 2 + sx - X0;
								if (qx < 0 || qx >= W) continue;
								uint32_t c = fb[sy * GBA_W + sx] & 0xFFFFFF;
								m->px[(size_t) py * W + qx] = mmbn4_is_magenta(c) ? 0xFE000000 : c | 0xFF000000;
							}
						}
					}
				}
			}
	emu_layers(e, 0x1F);
	if (!work_stopping(&R->work)) {
		mmbn_map_edges(m);
		mmbn_iso_head(e, G, area, pos, m);
		m->done = true;
		struct timespec t1;
		clock_gettime(CLOCK_MONOTONIC, &t1);
		fprintf(stderr, "%s: area %04X mapped (%dx%d, layers %X, %ld ms)\n", G->name, area, W, H, layers,
		        (long) ((t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000));
	}
out:
	if (why) {
		m->done = m->failed = true;
		fprintf(stderr, "%s: area %04X not mapped: %s\n", G->name, m->area, why);
	}
	work_publish(&R->work, why ? WORK_FAILED : m->done ? WORK_READY : WORK_CANCELLED);
	return NULL;
}

/* the live game's map of its area on the net, as mmbn_live_view */
static const uint32_t* mmbn_iso_live_view(Emu* live, const char* rom, const MmbnIso* G) {
	BIG(uint32_t, out, GBA_W * GBA_H);
	if (!out) return NULL; /* (no memory for it: issue #140) */
	MmbnIsoRun* R = G->run;
	uint8_t st = G->mode(live);
	uint16_t area = G->area(live);
	if ((st != 4 && st != G->pet) || (area & 0xFF) < 0x80) return NULL;
	if (area != R->settledArea) R->settledArea = area, R->settledFor = 0;
	else if (st == 4) ++R->settledFor;
	else R->settledFor = 0;
	MmbnMap* m = &R->map;
	/* (as mmbn_live_view: the pixels, edges and flags read only once published) */
	bool busy = work_busy(&R->work);
	if (m->px && m->area != area) {
		if (busy) {
			work_stop(&R->work);
			return NULL;
		}
		if (R->thread) pthread_join(R->thread, NULL), R->thread = 0;
		work_reset(&R->work);
		free(m->px);
		memset(m, 0, sizeof(*m));
	}
	if (!m->px) {
		if (st != 4 || R->settledFor < 30 || busy) return NULL;
		if (R->thread) pthread_join(R->thread, NULL), R->thread = 0;
		work_reset(&R->work);
		/* the area: the camera's bounds, and half a screen round them */
		uint32_t b = G->cam + G->boundsAt;
		int bx0 = (int32_t) emu_read32(live, b) >> 16, bx1 = (int32_t) emu_read32(live, b + 4) >> 16;
		int by1 = (int32_t) emu_read32(live, b + 8) >> 16, by0 = (int32_t) emu_read32(live, b + 12) >> 16;
		if (bx1 < bx0 || by1 < by0 || bx1 - bx0 > 4000 || by1 - by0 > 4000) return NULL;
		m->area = area;
		m->x0 = bx0 - GBA_W / 2, m->y0 = by0 - GBA_H / 2;
		m->w = bx1 - bx0 + GBA_W, m->h = by1 - by0 + GBA_H;
		if (!(m->px = calloc((size_t) m->w * m->h, 4))) {
			memset(m, 0, sizeof(*m));
			return NULL;
		}
		size_t sz = emu_state_size(live);
		if (sz > R->jobSize) free(R->job), R->job = malloc(sz), R->jobSize = R->job ? sz : 0;
		if (!R->job || !emu_state_save(live, R->job)) {
			free(m->px);
			memset(m, 0, sizeof(*m));
			return NULL;
		}
		snprintf(R->rom, sizeof(R->rom), "%s", rom);
		work_begin(&R->work);
		if (emu_sync_work() || pthread_create(&R->thread, NULL, mmbn_iso_worker, (void*) G)) R->thread = 0, mmbn_iso_worker((void*) G);
	}
	if (work_busy(&R->work)) return NULL;
	if (m->failed && m->early) {
		if (R->earlyArea != area) R->earlyArea = area, R->early = 0;
		if (++R->early <= 10) {
			if (R->thread) pthread_join(R->thread, NULL), R->thread = 0;
			work_reset(&R->work);
			free(m->px);
			memset(m, 0, sizeof(*m));
			R->settledFor = -30;
		}
		return NULL;
	}
	if (m->failed || !m->done) return NULL;
	mmbn_map_draw(live, G->cam, G->posAt, m, out);
	return out;
}
/* (profiles_shutdown, at every game's end) the copy, its map and the counts gone */
static void mmbn_iso_forget(MmbnIsoRun* R) {
	work_stop(&R->work);
	if (R->thread) pthread_join(R->thread, NULL), R->thread = 0;
	if (R->emuOpen) emu_close(&R->emu), R->emuOpen = false;
	free(R->map.px);
	memset(&R->map, 0, sizeof(R->map));
	free(R->job), R->job = NULL, R->jobSize = 0;
	work_reset(&R->work);
	R->settledArea = R->earlyArea = 0, R->settledFor = R->early = 0;
}

/* Battle Network 4: the game copies its palette from IWRAM 0x03002A50 and
 * 0x03002C50; his state, 27 bytes before his position, is 0x14 while he
 * arrives (4 walking, 0 standing) */
static uint8_t mmbn4_mode(Emu* e) {
	return emu_read8(e, MMBN4_MODE);
}
static uint16_t mmbn4_area(Emu* e) {
	uint32_t w = mmbn4_world(e);
	return w ? emu_read16(e, w + 4) : 0;
}
static MmbnIsoRun mmbn4Run;
static const MmbnIso mmbn4Iso = {
	.name = "Mega Man Battle Network 4", .cam = MMBN4_CAM, .posAt = 0x10, .boundsAt = 0x14,
	.pal = { 0x03002A50, 0x03002C50 }, .arriveAt = -0x1B, .arriving = 0x14,
	.mode = mmbn4_mode, .pet = 0x1C, .area = mmbn4_area, .run = &mmbn4Run,
};
static const uint32_t* mmbn4_live_view(Emu* live, const char* rom) {
	return mmbn_iso_live_view(live, rom, &mmbn4Iso);
}
/* the fourth game's live pictures: the chip's description while choosing
 * chips (MMBN4-7), the net's maps walking about (MMBN4-6) */
static const uint32_t* mmbn4_desc_live_view(Emu* live, const char* rom) {
	const uint32_t* d = mmbn_desc_view(live, rom, &mmbnDesc[3]);
	return d ? d : mmbn4_live_view(live, rom);
}

static const char* mmbn4_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "not a GBA screen";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (emu_read8(s, MMBN4_MODE) != 4) return "not walking about";
	mmbn_tap(s, K_START);
	int f = 0;
	while (f < 40 && emu_read8(s, MMBN4_SMENU) != 4) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (emu_read8(s, MMBN4_SMENU) != 4) return "START opened nothing";
	/* (its boxes slide in: until their outlines are in place) */
	for (f = 0; f < 30; ++f) {
		aw_run(s, 0, 2);
		if (emu_cancelled(s)) return "called off";
		if (som_probes(s, mmbn4Boxes, 8, 8, 8)) break;
	}
	if (!som_probes(s, mmbn4Boxes, 8, 8, 8)) return "no money box";
	BIG(uint32_t, menu, GBA_W * GBA_H);
	if (!menu) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(menu, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int i = 0; i < 10 && emu_read8(s, MMBN4_SMENU + 4) != 3; ++i)
		mmbn_tap(s, emu_read8(s, MMBN4_SMENU + 4) < 3 ? K_DOWN : K_UP);
	if (emu_read8(s, MMBN4_SMENU + 4) != 3) return "MegaMan not reached in the menu";
	mmbn_tap(s, K_A);
	f = 0;
	while (f < 90 && !mmbn4_megaman_up(s)) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (!mmbn4_megaman_up(s)) return "the MegaMan screen didn't open";
	for (f = 0; f < 30; ++f) {
		aw_run(s, 0, 2);
		if (emu_cancelled(s)) return "called off";
		if (som_probes(s, mmbn4Panel, 8, 8, 8)) break;
	}
	if (!som_probes(s, mmbn4Panel, 8, 8, 8)) return "not the MegaMan screen";
	aw_run(s, 0, 4); /* (its values printed) */
	if (emu_cancelled(s)) return "called off";
	/* the screen without its message box (BG3) or sprites, then its top
	 * with the sprites (the layers take effect as the display registers
	 * are loaded) */
	BIG(uint8_t, tmp, 0x80000);
	if (!tmp) return "out of memory"; /* (no memory for it: issue #140) */
	if (emu_state_size(s) > (sizeof(uint8_t) * (0x80000)) || !emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x06);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	memcpy(out, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
	emu_layers(s, 0x16);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	for (int y = 0; y < MMBN4_TOP; ++y)
		for (int x = 0; x < MMBN4_OBJ_X; ++x) out[y * GBA_W + x] = emu_fb(s)[y * GBA_W + x];
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] |= 0xFF000000;
	mmbn4_box(out, menu, MMBN4_ZENNY_Y, MMBN4_ZENNY_TO_X, MMBN4_BOXES_TO_Y);
	mmbn4_box(out, menu, MMBN4_BUG_Y, MMBN4_BUG_TO_X, MMBN4_BOXES_TO_Y);
	return NULL;
}

/* ---------------------------------------------------------- Mega Man Battle Network 6
 *
 * Cybeast Gregar and Cybeast Falzar (docs/games/mmbn6.md): the fourth game's
 * engine. Walking about, the PET's STATUS screen with START's box's ZENNY and
 * BUGFRAGS parts where its NAVIGATOR box was (MMBN6-2): mmbn6_compose on the
 * shadow core, START's menu opened and its box taken, then the STATUS
 * screen: its top (rows 0-93) drawn with BG1-3 and the sprites left of x 230
 * (MegaMan, not the arrow to the next page), the rest with BG1-3 alone (the
 * green the game draws under the NAVIGATOR box, BG0), the two parts put on
 * it. Kept through battles (MMBN6-4); on the net the area's map (MMBN6-6, as
 * the fourth game's, its own copy for this game's camera); choosing chips,
 * the chip's description (MMBN6-7, mmbn_desc_view). The game has two mode
 * bytes, the main one (the title, the game, a PET screen, a shop...) and the
 * game state's own (walking about, a battle, a warp), so they're read as one,
 * through the toolkit: mmbn6_virt. Every release has these addresses (Japan's
 * cutscene state and warp, which aren't read here, are elsewhere). */
#define MMBN6_TK 0x020093B0     /* the toolkit: +0 the main mode's address, +0x34 the PET screens', +0x3C the game state's, +0x74 the Navis' stats' */
#define MMBN6_CAM 0x02009980    /* cameraX (+4), cameraY (+6), the player's position pointer (+0x14), bounds (+0x18..0x27) */
#define MMBN6_SMENU 0x0200DF20  /* START's menu: state (+0, 4 open), cursor (+4, 3 MegaMan) */
#define MMBN6_GSTATE 0x02001B80 /* the game state (toolkit +0x3C, fixed): +0 its mode, 0x0C a battle */
#define MMBN6_CUSTOM 0x020364C0 /* the custom screen: +0 4 while it's up, +1 4 the chips, 0x18 R's description; +7 the cursor */
#define MMBN6_V_MODE 0xF0000060 /* the two modes as one: 0 title, 4 walking about, 8 battle, 0x18 game over, 0x40|x the game state's x, 0x80|x the main mode's x */
#define MMBN6_V_HP 0xF0000061   /* HP and its maximum (a word) */
#define MMBN6_V_AREA 0xF0000062 /* the area and sub-area */
#define MMBN6_V_MONEY 0xF0000063
#define MMBN6_V_BUGS 0xF0000064
#define MMBN6_TOP 94            /* the STATUS screen's rows kept whole (its NAVIGATOR box from row 96 is BG0 and sprites) */
#define MMBN6_OBJ_X 230         /* its sprites left of this (the arrow to the next page is at x 232-239) */
/* START's box (sprites, opaque): x 136-223 with its shadow; its top edge rows
 * 24-26, ZENNY rows 51-72, BUGFRAGS rows 75-96, its bottom edge rows 97-101 */
#define MMBN6_BOX_X 136
#define MMBN6_ZENNY_Y 51
#define MMBN6_BUG_Y 75
#define MMBN6_PART_H 22
/* where they go: under MegaMan's box and under the BUSTER box, in the
 * middle of the green's rows 94-155 */
#define MMBN6_ZENNY_TO_X 12
#define MMBN6_BUG_TO_X 136
#define MMBN6_PARTS_TO_Y 110
/* the box's shape: each row's first and last column (its corners rounded,
 * its shadow at the right and below) */
static const uint8_t mmbn6BoxTop[3][2] = { { 138, 220 }, { 137, 222 }, { 136, 223 } };
static const uint8_t mmbn6BoxBottom[5][2] = { { 136, 223 }, { 136, 223 }, { 137, 223 }, { 138, 223 }, { 138, 221 } };
/* the probes in each version's PET colours: Gregar's green, Falzar's orange
 * (not the HP box's frame: dark early in the game, white later) */
static const Probe mmbn6Panel[2][8] = {
	{ { 5, 2, 0x007B31 }, { 120, 2, 0x007B31 }, { 2, 30, 0x08BD73 }, { 110, 40, 0x08BD73 },
	  { 20, 80, 0x10526B }, { 140, 25, 0x6BDEFF }, { 2, 60, 0x08BD73 }, { 225, 90, 0x08BD73 } },
	{ { 5, 2, 0xAD4229 }, { 120, 2, 0xAD4229 }, { 2, 30, 0xE78C39 }, { 110, 40, 0xE78C39 },
	  { 20, 80, 0x10526B }, { 140, 25, 0xCEE7FF }, { 2, 60, 0xE78C39 }, { 225, 90, 0xE78C39 } } };
static const Probe mmbn6Box[2][8] = {
	{ { 150, 24, 0xC6FF8C }, { 200, 24, 0xC6FF8C }, { 136, 60, 0xC6FF8C }, { 222, 60, 0xC6FF8C },
	  { 150, 100, 0xC6FF8C }, { 140, 50, 0x00BD4A }, { 140, 74, 0x00BD4A }, { 223, 60, 0x214A52 } },
	{ { 150, 24, 0xF7EF8C }, { 200, 24, 0xF7EF8C }, { 136, 60, 0xF7EF8C }, { 222, 60, 0xF7EF8C },
	  { 150, 100, 0xF7EF8C }, { 140, 50, 0xE77B29 }, { 140, 74, 0xE77B29 }, { 223, 60, 0x214A52 } } };
static bool mmbn6_probes(Emu* s, const Probe (*p)[8], int need) {
	return som_probes(s, p[0], 8, need, 8) || som_probes(s, p[1], 8, need, 8);
}

/* a toolkit pointer, or 0 */
static uint32_t mmbn6_ptr(Emu* e, int off) {
	uint32_t p = emu_read32(e, MMBN6_TK + off);
	return p >= 0x02000000 && p < 0x0203FF00 ? p : 0;
}
static uint8_t mmbn6_mode(Emu* e) {
	uint32_t m = mmbn6_ptr(e, 0), g = mmbn6_ptr(e, 0x3C);
	if (!m) return 0xFF;
	uint8_t main = emu_read8(e, m);
	if (main == 0) return 0;       /* the title, its file menu */
	if (main == 0x14) return 0x18; /* game over */
	if (main != 4) return 0x80 | main; /* 0x28 a PET screen, 0x2C a shop, 0x34 a chip trader, 0x48 e-mail... */
	uint8_t s = g ? emu_read8(e, g) : 0xFF;
	if (s == 4) return 4;              /* walking about (scenes and START's menu too) */
	if (s == 8 || s == 0x0C) return 8; /* a battle */
	return 0x40 | (s & 0x3F);          /* arriving in a map, warping */
}
static uint32_t mmbn6_virt(Emu* e, uint32_t addr) {
	if (addr == MMBN6_V_MODE) return mmbn6_mode(e);
	if (addr == MMBN6_V_HP) {
		uint32_t n = mmbn6_ptr(e, 0x74); /* (MegaMan's stats, the first Navi's) */
		return n ? emu_read32(e, n + 0x40) : 0;
	}
	uint32_t g = mmbn6_ptr(e, 0x3C);
	if (!g) return 0;
	if (addr == MMBN6_V_AREA) return emu_read16(e, g + 4);
	if (addr == MMBN6_V_MONEY) return emu_read32(e, g + 0x5C);
	if (addr == MMBN6_V_BUGS) return emu_read32(e, g + 0x60);
	return 0;
}
static uint16_t mmbn6_area(Emu* e) {
	uint32_t g = mmbn6_ptr(e, 0x3C);
	return g ? emu_read16(e, g + 4) : 0;
}
static bool mmbn6_status_up(Emu* s) {
	uint32_t m = mmbn6_ptr(s, 0), p = mmbn6_ptr(s, 0x34);
	return m && p && emu_read8(s, m) == 0x28 && emu_read8(s, p) == 0x0C && emu_read8(s, p + 1) == 4;
}
/* one of START's box's parts onto the picture: the box's top edge, the
 * part's rows, the box's bottom edge, each row only as wide as the box is
 * there */
static void mmbn6_part(uint32_t* out, const uint32_t* menu, int fromY, int toX, int toY) {
	int r = 0;
	for (int i = 0; i < 3; ++i, ++r)
		for (int x = mmbn6BoxTop[i][0]; x <= mmbn6BoxTop[i][1]; ++x)
			out[(toY + r) * GBA_W + toX + x - MMBN6_BOX_X] = menu[(24 + i) * GBA_W + x] | 0xFF000000;
	for (int i = 0; i < MMBN6_PART_H; ++i, ++r)
		for (int x = MMBN6_BOX_X; x <= 223; ++x)
			out[(toY + r) * GBA_W + toX + x - MMBN6_BOX_X] = menu[(fromY + i) * GBA_W + x] | 0xFF000000;
	for (int i = 0; i < 5; ++i, ++r)
		for (int x = mmbn6BoxBottom[i][0]; x <= mmbn6BoxBottom[i][1]; ++x)
			out[(toY + r) * GBA_W + toX + x - MMBN6_BOX_X] = menu[(97 + i) * GBA_W + x] | 0xFF000000;
}

/* ---- the net's area maps (MMBN6-6, an exception: see the rules file)
 *
 * As the fourth game's (mmbn_iso_worker): a copy of the game given the live
 * game's state once MegaMan has been in a new area of the net for half a
 * second, the camera's bounds opened up and MegaMan set down a screen at a
 * time; each frame's paths (BG2) and raised floors and walls (BG1) go into
 * the area's picture where the camera was (BG3, the backdrop, left out: it
 * fills the screen; on a homepage, 0x88, it's the patterned floor, kept).
 * Only the camera's layout differs from the fourth game's: the player's
 * position pointer at +0x14 and its bounds from +0x18; his arrival is his
 * object's +9 at 0x10 (19 bytes before his position); the palette is copied
 * every frame from IWRAM 0x03001960 and 0x03001B60. */
static MmbnIsoRun mmbn6Run;
static const MmbnIso mmbn6Iso = {
	.name = "Mega Man Battle Network 6", .cam = MMBN6_CAM, .posAt = 0x14, .boundsAt = 0x18,
	.pal = { 0x03001960, 0x03001B60 }, .arriveAt = -0x1C + 9, .arriving = 0x10,
	.mode = mmbn6_mode, .pet = 0x80 | 0x28, .area = mmbn6_area, .homeFloor = 0x88, .run = &mmbn6Run,
};
static const uint32_t* mmbn6_live_view(Emu* live, const char* rom) {
	return mmbn_iso_live_view(live, rom, &mmbn6Iso);
}
/* choosing chips (MMBN6-7): the custom screen as the third and fourth
 * games' (R's box on BG0, its arrow a sprite), the battle the game state's
 * 0x0C; the cursor (+7) is the chip described (0x0A OK: R shows nothing
 * there, so the last description stays) */
static const MmbnDesc mmbn6Desc = { MMBN6_GSTATE, MMBN6_CUSTOM, 1, 4, 0x18, 0xFF, { 1, 7 }, false, { 204, 138, 215, 152 }, false, 0x0C };
static const uint32_t* mmbn6_desc_live_view(Emu* live, const char* rom) {
	const uint32_t* d = mmbn_desc_view(live, rom, &mmbn6Desc);
	return d ? d : mmbn6_live_view(live, rom);
}

static const char* mmbn6_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "not a GBA screen";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (mmbn6_mode(s) != 4) return "not walking about";
	mmbn_tap(s, K_START);
	int f = 0;
	while (f < 40 && emu_read8(s, MMBN6_SMENU) != 4) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (emu_read8(s, MMBN6_SMENU) != 4) return "START opened nothing";
	/* (its box slides in: until its outline is in place) */
	for (f = 0; f < 30; ++f) {
		aw_run(s, 0, 2);
		if (emu_cancelled(s)) return "called off";
		if (mmbn6_probes(s, mmbn6Box, 8)) break;
	}
	if (!mmbn6_probes(s, mmbn6Box, 8)) return "no money box";
	BIG(uint32_t, menu, GBA_W * GBA_H);
	if (!menu) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(menu, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int i = 0; i < 10 && emu_read8(s, MMBN6_SMENU + 4) != 3; ++i)
		mmbn_tap(s, emu_read8(s, MMBN6_SMENU + 4) < 3 ? K_DOWN : K_UP);
	if (emu_read8(s, MMBN6_SMENU + 4) != 3) return "MegaMan not reached in the menu";
	mmbn_tap(s, K_A);
	f = 0;
	while (f < 90 && !mmbn6_status_up(s)) emu_frame_blind(s, 0), ++f;
	if (emu_cancelled(s)) return "called off";
	if (!mmbn6_status_up(s)) return "the STATUS screen didn't open";
	for (f = 0; f < 30; ++f) {
		aw_run(s, 0, 2);
		if (emu_cancelled(s)) return "called off";
		if (mmbn6_probes(s, mmbn6Panel, 7)) break;
	}
	if (!mmbn6_probes(s, mmbn6Panel, 7)) return "not the STATUS screen";
	aw_run(s, 0, 4); /* (its values printed) */
	if (emu_cancelled(s)) return "called off";
	/* the screen without its NAVIGATOR box (BG0) or sprites, then its top
	 * with the sprites (the layers take effect as the display registers are
	 * loaded) */
	BIG(uint8_t, tmp, 0x80000);
	if (!tmp) return "out of memory"; /* (no memory for it: issue #140) */
	if (emu_state_size(s) > (sizeof(uint8_t) * (0x80000)) || !emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x0E);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	memcpy(out, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
	emu_layers(s, 0x1E);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	for (int y = 0; y < MMBN6_TOP; ++y)
		for (int x = 0; x < MMBN6_OBJ_X; ++x) out[y * GBA_W + x] = emu_fb(s)[y * GBA_W + x];
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] |= 0xFF000000;
	mmbn6_part(out, menu, MMBN6_ZENNY_Y, MMBN6_ZENNY_TO_X, MMBN6_PARTS_TO_Y);
	mmbn6_part(out, menu, MMBN6_BUG_Y, MMBN6_BUG_TO_X, MMBN6_PARTS_TO_Y);
	return NULL;
}

/* ------------------------------ Harry Potter and the Prisoner of Azkaban
 *
 * Walking about, the second screen is the party's summary from START's
 * Status/Equip screen above the task box from the bottom of START's menu
 * (HPA-1): hpa_compose, on the hidden copy. The screen the game is on,
 * HPA_MODE: 3 the title, 7 the file screens, 8 walking about, 0x18 a
 * conversation or a scene (START opens nothing), 9 a battle, 0x2C its
 * results; START's menu 0x0A (opened) or 0x0B (back from one of its
 * screens), Status/Equip's summary 0x0C or 0x0D, a character's page 0x0E,
 * Items 0x10, Folios 0x13, Save Game 0x14, Connectivity 0x16, Help 0x17.
 * HPA_CURSOR: the menu's cursor (0 Status/Equip). Japan (Harry Potter to
 * Azkaban no Shuujin): both 0x60 higher (by romxref), the rest the same. */
#define HPA_MODE 0x03003F18
#define HPA_CURSOR 0x03003F14
#define HPA_J(e) ((e)->gameCode[3] == 'J' ? 0x60u : 0u)
#define HPA_SP 0x030024F4 /* Harry's Stamina (SP), then his Magic (MP): halves */
#define HPA_V_LIVE 0xF0000040 /* walking about, or START's menu open (HPA-1, HPA-2) */
#define HPA_V_FORGET 0xF0000041 /* not walking about, in the menu or a scene: the title, a battle... (HPA-4, HPA-5) */
#define HPA_V_BATTLE 0xF0000042 /* a battle, to its results (HPA-4) */
/* the summary: rows 25-148 (each one's figure to the bottom of their box;
 * the heading bar above it left out); the task box: rows 122-157 (its frame,
 * the posts at its ends but for their outer rows) */
#define HPA_SUM_Y 25
#define HPA_SUM_H 124
#define HPA_TASK_Y 122
#define HPA_TASK_H 36
static bool hpa_menu_mode(int m) {
	return m >= 0x0A && m <= 0x17;
}
static int hpa_mode(Emu* e) {
	return emu_read8(e, HPA_MODE + HPA_J(e)) & 0x7F; /* (0x80 set for a frame or two as it changes) */
}
static uint32_t hpa_virt(Emu* e, uint32_t addr) {
	int m = hpa_mode(e);
	if (addr == HPA_V_LIVE) return m == 8 || hpa_menu_mode(m);
	if (addr == HPA_V_FORGET) return !(m == 8 || m == 0x18 || hpa_menu_mode(m));
	if (addr == HPA_V_BATTLE) return m == 9 || m == 0x2C;
	return 0;
}
/* the menu's task box (its frame's gold and cream); the Status/Equip
 * screen's heading bar and the parchment's left edge */
static const Probe hpaTask[6] = { { 5, 121, 0xB57B31 }, { 60, 123, 0xD6A54A }, { 60, 124, 0xF7E78C },
                                  { 120, 155, 0xF7E78C }, { 120, 156, 0xD6A54A }, { 5, 158, 0xB57B31 } };
static const Probe hpaStatus[6] = { { 5, 22, 0x845A31 }, { 60, 22, 0x845A31 }, { 0, 23, 0x8C8C84 },
                                    { 200, 23, 0x8C8C84 }, { 5, 60, 0x9C634A }, { 5, 146, 0x9C634A } };
static void hpa_tap(Emu* s, uint32_t keys) {
	aw_run(s, keys, 3);
	aw_run(s, 0, 8);
}
static bool hpa_wait_mode(Emu* s, int a, int b, int n) {
	for (int f = 0; f < n; ++f) {
		int m = hpa_mode(s);
		if (m == a || m == b) return true;
		emu_frame_blind(s, 0);
	}
	int m = hpa_mode(s);
	return m == a || m == b;
}
static const char* hpa_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "not a GBA screen";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	/* to START's menu: from walking about, START; from one of its
	 * screens, B back to it (HPA-2) */
	int m = hpa_mode(s);
	for (int i = 0; i < 4 && hpa_menu_mode(m) && m != 0x0A && m != 0x0B; ++i) {
		hpa_tap(s, K_B);
		hpa_wait_mode(s, 0x0A, 0x0B, 30);
		m = hpa_mode(s);
	}
	if (m == 8) hpa_tap(s, K_START);
	else if (m != 0x0A && m != 0x0B) return "not walking about";
	if (!hpa_wait_mode(s, 0x0A, 0x0B, 60)) return "START opened nothing";
	aw_run(s, 0, 50); /* (faded in) */
	if (emu_cancelled(s)) return "called off";
	if (!som_probes(s, hpaTask, 6, 6, 8)) return "no task box";
	static uint32_t task[HPA_TASK_H * GBA_W];
	memcpy(task, &emu_fb(s)[HPA_TASK_Y * GBA_W], sizeof(task));
	/* Status/Equip, the menu's first line */
	for (int i = 0; i < 8 && emu_read8(s, HPA_CURSOR + HPA_J(s)) != 0; ++i) hpa_tap(s, K_UP);
	if (emu_read8(s, HPA_CURSOR + HPA_J(s)) != 0) return "Status/Equip not reached in the menu";
	hpa_tap(s, K_A);
	if (!hpa_wait_mode(s, 0x0C, 0x0D, 60)) return "Status/Equip didn't open";
	aw_run(s, 0, 50);
	if (emu_cancelled(s)) return "called off";
	if (!som_probes(s, hpaStatus, 6, 6, 8)) return "not the Status/Equip screen";
	/* drawn without its sprites: the wand cursor and its sparkles */
	uint8_t* tmp = compose_state(s, 0);
	if (!tmp || !emu_state_save(s, tmp)) return "state save failed";
	emu_layers(s, 0x0F);
	emu_state_load(s, tmp); /* (the layers take effect as the display registers are loaded) */
	emu_frame(s, 0);
	memcpy(out, &emu_fb(s)[HPA_SUM_Y * GBA_W], HPA_SUM_H * GBA_W * sizeof(uint32_t));
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	memcpy(&out[HPA_SUM_H * GBA_W], task, sizeof(task));
	return NULL;
}

/* -------------------------------------------------- Super Mario Advance 3: Yoshi's Island
 *
 * In a level, the status screen SELECT opens (SM3-1); on a world's panel,
 * its score page (SM3-3): sm3_compose, on the hidden copy. The screen the
 * game is on, 0x03006AF6: 0 a level, 6 a world's panel, 0x0A the island
 * map, 1 a bonus game, 2 the file menu and the opening story, 3 the
 * title, 9 the game select, 5 and 8 Mario Bros. */
#define SM3_SCREEN 0x03006AF6
#define SM3_IN_LEVEL 0x00
#define SM3_ON_PANEL 0x06
/* the world the panel shows: (world - 1) * 2 */
#define SM3_WORLD 0x0300633C
/* the panel's hand on the tab row: the tab's place * 2 (world 1 0 ...
 * world 6 10, SCORE 12); 0 on the levels' rows too */
#define SM3_TAB 0x03002E92
#define SM3_TAB_SCORE 12
/* the panel's score page up: 1 from SCORE picked, 2 as the bar slides
 * in and as the cards turn back, 0 once they're back (beside the hand's
 * own fields) */
#define SM3_SCORE_UP 0x03002ECF
/* each level's score (12 bytes a world, 100 = 0x64), and what follows
 * them (the worlds' totals): what the score page shows */
#define SM3_SCORES 0x03006B08
#define SM3_SCORES_LEN 0x68
/* the status screen: BG3 and the sprites (the items), from about 50
 * frames after SELECT (the level fades out, the screen fades in by its
 * palette over the next 35) */
#define SM3_STATUS_DISP 0x1800
#define SM3_STATUS_BG3 0x7A04
/* the item cursor's colour (BG palette 1, colour 14), cycled by the game;
 * where it's drawn, round an item slot, is black otherwise */
#define SM3_CURSOR_PAL 0x0500003C
#define SM3_CURSOR_MAGENTA 0x7C1F
/* the item row, the only place it's drawn: four slots, 24 pixels apart
 * from x 132, the cursor's ring 24 wide over the slot's white frame */
#define SM3_ITEMS_Y0 124
#define SM3_SLOT0_X 132
#define SM3_SLOT_STEP 24
#define SM3_SLOTS 4
/* what the cursor's tiles change on slot 0 (slot k: 24k to the right) */
#define SM3_RING_X0 131
#define SM3_RING_W 26
#define SM3_RING_Y0 131
#define SM3_RING_Y1 156
/* the red arrows beside the slots (more items that way), 8 x 10 on the
 * bar's white, at x 122 and 230 from row 139 */
#define SM3_ARROW_L_X 122
#define SM3_ARROW_R_X 230
#define SM3_ARROW_Y0 139
/* the score page's GBA box with #1 (another menu), at the panel's bottom
 * right in every world and release, painted over with the panel's colour,
 * taken from beside the cards (SM3-3) */
#define SM3_BOX_X0 187
#define SM3_BOX_X1 220
#define SM3_BOX_Y0 59
#define SM3_BOX_Y1 92
#define SM3_PANEL_AT_X 10
#define SM3_PANEL_AT_Y 60
#define SM3_CARD_GREEN 0x08A542 /* (also the bar's) */
/* 1 in a level or on a world's panel: a picture is taken */
#define SM3_V_LIVE 0xF0000070
/* 1 anywhere but a level or a world's panel (the titles, file menu,
 * opening, island map, a bonus game, Mario Bros.): the logo, the last
 * picture forgotten (SM3-4) */
#define SM3_V_MENU 0xF0000071

static uint32_t sm3_virt(Emu* e, uint32_t addr) {
	uint8_t s = emu_read8(e, SM3_SCREEN);
	if (addr == SM3_V_LIVE) return s == SM3_IN_LEVEL || s == SM3_ON_PANEL;
	if (addr == SM3_V_MENU) return s != SM3_IN_LEVEL && s != SM3_ON_PANEL;
	return 0;
}

static bool sm3_rgb(const uint32_t* fb, int x, int y, uint32_t rgb) {
	uint32_t c = fb[y * GBA_W + x];
	return (((c & 0xFF) << 16) | (c & 0xFF00) | ((c >> 16) & 0xFF)) == rgb;
}

/* the score page's total bar in its place (it slides in from the right
 * once the last card has turned): its green and black left edge, and its
 * rim the panel's colour (each world's panel has its own) */
static bool sm3_bar(const uint32_t* fb) {
	uint32_t panel = fb[60 * GBA_W + 10] & 0xFFFFFF;
	return sm3_rgb(fb, 20, 140, SM3_CARD_GREEN) && sm3_rgb(fb, 200, 140, SM3_CARD_GREEN) && sm3_rgb(fb, 16, 140, 0) &&
	       (fb[132 * GBA_W + 12] & 0xFFFFFF) == panel && (fb[132 * GBA_W + 228] & 0xFFFFFF) == panel;
}

static int sm3_green(const uint32_t* fb) {
	int n = 0;
	for (int y = 24; y < 88; y += 2) {
		for (int x = 24; x < 208; x += 2) n += sm3_rgb(fb, x, y, SM3_CARD_GREEN);
	}
	return n;
}

/* a press the game takes (its logic runs every other frame at times):
 * 5 frames down, 10 up */
static void sm3_tap(Emu* s, uint32_t keys, int n) {
	for (int i = 0; i < n; ++i) {
		aw_run(s, keys, 5);
		aw_run(s, 0, 10);
	}
}

static bool sm3_status(Emu* s) {
	return emu_read16(s, 0x04000000) == SM3_STATUS_DISP && emu_read16(s, 0x0400000E) == SM3_STATUS_BG3;
}

/* SM3-1, SM3-2: SELECT; once the status screen is up and its fade-in done
 * (its palette still for 4 frames), without the item cursor and the
 * arrows */
static const char* sm3_status_page(Emu* s, uint32_t* out, int w, int h) {
	if (sm3_status(s)) return "screen already looks like the map";
	sm3_tap(s, K_SELECT, 1);
	int f = 0;
	while (f < 90 && !sm3_status(s)) emu_frame_blind(s, 0), ++f;
	if (!sm3_status(s)) return "map button did nothing";
	uint16_t last[4] = { 0 };
	int still = 0;
	for (f = 0; f < 90 && still < 4; ++f) {
		emu_frame_blind(s, 0);
		if (!sm3_status(s)) return "the status screen closed";
		bool same = true;
		for (int i = 0; i < 4; ++i) {
			uint16_t c = emu_read16(s, 0x05000002 + i * 2);
			same &= c == last[i];
			last[i] = c;
		}
		still = same && last[2] ? still + 1 : 0;
	}
	if (still < 4) return "the status screen never settled";
	/* The cursor cycles blue, magenta, red, yellow, green and back, 8
	 * frames each: the picture is taken while it's magenta, which nothing
	 * else on the screen is (in its yellow, the star, the flower and the
	 * figures would go black with it) */
	for (f = 0; f < 72 && emu_read16(s, SM3_CURSOR_PAL) != SM3_CURSOR_MAGENTA; ++f) {
		emu_frame_blind(s, 0);
		if (!sm3_status(s)) return "the status screen closed";
	}
	if (emu_read16(s, SM3_CURSOR_PAL) != SM3_CURSOR_MAGENTA) return "the status screen's cursor never turned magenta";
	/* The game sets the cursor's colour in its vblank, before drawing:
	 * the frame is drawn twice from the same moment, BG3 alone and
	 * whole, and where BG3 alone has the cursor's colour and the whole
	 * picture too (no item over it), black instead (SM3-2). */
	size_t n = emu_state_size(s);
	uint8_t* st = malloc(n);
	if (!st || !emu_state_save(s, st)) {
		free(st);
		return "out of memory";
	}
	/* (the whole picture from the frame as the game runs on: drawn again
	 * from a loaded state, its sprites can be missing, depending on the
	 * moment) */
	BIG(uint32_t, bg3, GBA_W * GBA_H);
	BIG(uint32_t, whole, GBA_W * GBA_H);
	BIG(uint32_t, moved, GBA_W * GBA_H);
	if (!bg3 || !whole || !moved) return "out of memory"; /* (no memory for it: issue #140) */
	emu_frame(s, 0);
	memcpy(whole, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	uint16_t cc = emu_read16(s, SM3_CURSOR_PAL);
	emu_layers(s, 0x08);
	emu_state_load(s, st);
	emu_frame(s, 0);
	memcpy(bg3, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	emu_layers(s, 0x1F);
	uint32_t r = cc & 31, g = (cc >> 5) & 31, b = (cc >> 10) & 31;
	uint32_t rgb = ((r << 3 | r >> 2) << 16) | ((g << 3 | g >> 2) << 8) | (b << 3 | b >> 2);
	/* the cursor's ring: where BG3 alone has its colour and the whole
	 * picture too (no item over it), in the item row */
	int cx0 = GBA_W, cx1 = -1, cy0 = GBA_H, cy1 = -1;
	for (int y = SM3_ITEMS_Y0; y < GBA_H; ++y) {
		for (int x = SM3_SLOT0_X; x < GBA_W; ++x) {
			if (!sm3_rgb(bg3, x, y, rgb) || !sm3_rgb(whole, x, y, rgb)) continue;
			if (x < cx0) cx0 = x;
			if (x > cx1) cx1 = x;
			if (y < cy0) cy0 = y;
			if (y > cy1) cy1 = y;
		}
	}
	/* The slot under it, as the game draws a slot the cursor isn't on.
	 * The cursor's tiles on slot k change x 131 + 24k to 156 + 24k, rows
	 * 131-156 (a column more than its dots on each side), so two slots'
	 * share their two columns of the separator between them. The cursor
	 * is moved two slots over (no scrolling; the other way if it can't
	 * go that way) and BG3 alone drawn again: in slot c's area, where
	 * that differs, it's the slot as the game draws it (its white frame,
	 * the black round it, the bar's zigzag). Moved only one slot (two or
	 * three items), the shared columns come from another separator with
	 * no cursor by it; with one item it can't move, and the slot comes
	 * from the next one, its left edge from the bar beside it. (The
	 * slots differ at their edges, the first against the bar, so one
	 * slot can't stand in for another whole.) */
	int c = cx1 >= 0 ? (cx0 - SM3_SLOT0_X) / SM3_SLOT_STEP : -1, m = c;
	for (int tries = 0; c >= 0 && m == c && tries < 2; ++tries) {
		bool right = (c < SM3_SLOTS / 2) != (tries == 1);
		emu_state_load(s, st);
		sm3_tap(s, right ? K_RIGHT : K_LEFT, 2);
		if (!sm3_status(s)) {
			free(st);
			return "the status screen closed";
		}
		uint8_t* st2 = malloc(n);
		if (!st2 || !emu_state_save(s, st2)) {
			free(st2);
			break;
		}
		emu_layers(s, 0x08);
		emu_state_load(s, st2);
		emu_frame(s, 0);
		memcpy(moved, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
		emu_layers(s, 0x1F);
		free(st2);
		/* where it went: the other slot whose ring differs (its colour
		 * may change on the frame drawn) */
		int most = 20;
		for (int k = 0; k < SM3_SLOTS; ++k) {
			if (k == c) continue;
			int x0 = SM3_RING_X0 + SM3_SLOT_STEP * k + 2, x1 = x0 + SM3_RING_W - 5, diff = 0;
			for (int y = SM3_RING_Y0; y <= SM3_RING_Y1; ++y) {
				for (int x = x0; x <= x1; ++x) diff += bg3[y * GBA_W + x] != moved[y * GBA_W + x];
			}
			if (diff > most) most = diff, m = k;
		}
	}
	free(st);
	int rx0 = SM3_RING_X0 + SM3_SLOT_STEP * c, rx1 = rx0 + SM3_RING_W - 1;
	int mx0 = SM3_RING_X0 + SM3_SLOT_STEP * m, mx1 = mx0 + SM3_RING_W - 1;
	/* a separator with no cursor by it: not c - 1 | c, nor c | c + 1 */
	int sep = c >= 2 ? 0 : c + 1;
	uint32_t white[2] = { whole[SM3_ARROW_Y0 * GBA_W + SM3_ARROW_L_X - 1], whole[SM3_ARROW_Y0 * GBA_W + SM3_ARROW_R_X + 8] };
	for (int y = 0; y < h && y < GBA_H; ++y) {
		for (int x = 0; x < w && x < GBA_W; ++x) {
			uint32_t px = whole[y * GBA_W + x];
			if (c >= 0 && y >= SM3_RING_Y0 && y <= SM3_RING_Y1 && x >= rx0 && x <= rx1) {
				int sx = x, sy = y;
				const uint32_t* from = whole;
				if (m == c) {
					/* one item: the next slot (where BG3 differs: not
					 * the item inside); the first's left edge, the bar */
					sx = c < SM3_SLOTS - 1 ? x + SM3_SLOT_STEP : x - SM3_SLOT_STEP;
					if (c == 0 && x < SM3_RING_X0 + 2) sx = y < SM3_RING_Y0 + 2 || y > SM3_RING_Y1 - 2 ? x - 8 : SM3_RING_X0 - 1;
					if (bg3[y * GBA_W + x] == bg3[sy * GBA_W + sx]) sx = x;
				} else if (x >= mx0 && x <= mx1) {
					/* the columns shared with where it went: another
					 * separator's */
					int at = (x - (SM3_RING_X0 + SM3_SLOT_STEP)) / SM3_SLOT_STEP;
					sx = x + SM3_SLOT_STEP * (sep - at);
				} else if (bg3[y * GBA_W + x] != moved[y * GBA_W + x]) {
					from = moved;
				}
				px = (from[sy * GBA_W + sx] & 0xFFFFFF) | (px & 0xFF000000u);
			}
			/* the arrows (more items to the left or right): the bar's
			 * white */
			if (y >= SM3_ARROW_Y0 && y < SM3_ARROW_Y0 + 10) {
				if (x >= SM3_ARROW_L_X && x < SM3_ARROW_L_X + 8) px = white[0];
				if (x >= SM3_ARROW_R_X && x < SM3_ARROW_R_X + 8) px = white[1];
			}
			out[y * w + x] = px;
		}
	}
	return NULL;
}

/* SM3-3: UP twice (from either row of levels to the tabs; on the tabs it
 * does nothing), RIGHT to SCORE, A, and the cards turning until the total
 * bar is in; then, of the next 64 frames, the one with the most green
 * (the 100-point cards blink red and green), drawn again with the BG
 * layers alone (the panel, cards, bar and the map's scenery; Yoshi, the
 * levels' markers and the hand are sprites), the #1 box painted over. The
 * same world and scores as last time in this game: the same picture,
 * without the 5 seconds of turning cards (sm3Have, reset by
 * composers_forget: another release's page differs). */
static uint8_t sm3LastKey[SM3_SCORES_LEN + 1];
BIG_FILE(uint32_t, sm3LastPage, GBA_W * GBA_H)
static bool sm3Have;
static const char* sm3_score_page(Emu* s, uint32_t* out, int w, int h) {
	uint32_t* const sm3LastPage = sm3LastPageGet();
	if (!sm3LastPage) return "out of memory"; /* (issue #140) */
	uint8_t key[SM3_SCORES_LEN + 1];
	key[0] = emu_read8(s, SM3_WORLD);
	for (int i = 0; i < SM3_SCORES_LEN; ++i) key[i + 1] = emu_read8(s, SM3_SCORES + i);
	bool cw = w == GBA_W && h == GBA_H;
	if (sm3Have && cw && !memcmp(key, sm3LastKey, sizeof(key))) {
		memcpy(out, sm3LastPage, PICTURE_BYTES);
		return NULL;
	}
	if (!sm3_bar(emu_fb(s))) {
		sm3_tap(s, K_UP, 2);
		for (int i = 0; i < 8 && emu_read8(s, SM3_TAB) != SM3_TAB_SCORE; ++i) sm3_tap(s, K_RIGHT, 1);
		if (emu_read8(s, SM3_TAB) != SM3_TAB_SCORE) return "map button did nothing";
		sm3_tap(s, K_A, 1);
		int f = 0, still = 0;
		while (f < 480 && still < 3) {
			aw_run(s, 0, 4);
			f += 4;
			still = sm3_bar(emu_fb(s)) ? still + 1 : 0;
		}
		if (still < 3) return "the score page never came up";
	}
	size_t n = emu_state_size(s);
	uint8_t* st = malloc(n);
	uint8_t* best = malloc(n);
	if (!st || !best) {
		free(st);
		free(best);
		return "out of memory";
	}
	int bestGreen = -1;
	for (int f = 0; f < 64; ++f) {
		if (!emu_state_save(s, st)) break;
		emu_frame(s, 0);
		if (!sm3_bar(emu_fb(s))) break;
		int g = sm3_green(emu_fb(s));
		if (g > bestGreen) bestGreen = g, memcpy(best, st, n);
	}
	if (bestGreen < 0) {
		free(st);
		free(best);
		return "the score page closed";
	}
	/* every BG layer, no sprites */
	emu_layers(s, 0x0F);
	emu_state_load(s, best);
	emu_frame(s, 0);
	emu_layers(s, 0x1F);
	free(st);
	free(best);
	uint32_t panel = emu_fb(s)[SM3_PANEL_AT_Y * GBA_W + SM3_PANEL_AT_X];
	for (int y = 0; y < h && y < GBA_H; ++y) {
		for (int x = 0; x < w && x < GBA_W; ++x) {
			bool box = x >= SM3_BOX_X0 && x <= SM3_BOX_X1 && y >= SM3_BOX_Y0 && y <= SM3_BOX_Y1;
			out[y * w + x] = box ? panel : emu_fb(s)[y * GBA_W + x];
		}
	}
	if (cw && !emu_cancelled(s)) {
		memcpy(sm3LastPage, out, PICTURE_BYTES);
		memcpy(sm3LastKey, key, sizeof(key));
		sm3Have = true;
	}
	return NULL;
}

static const char* sm3_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	uint8_t screen = emu_read8(s, SM3_SCREEN);
	if (screen == SM3_IN_LEVEL) return sm3_status_page(s, out, w, h);
	if (screen == SM3_ON_PANEL) return sm3_score_page(s, out, w, h);
	return "map button did nothing";
}

/* ---------------------------------------------------------------- Eragon
 *
 * docs/games/eragon.md. Where L opens the map (the overworld), the map;
 * elsewhere (towns and dungeons), the Party screen (START, Party) with every member's card lit;
 * the logo in battles and on the title. Both releases use these addresses:
 *   ER_SCREEN 1 in the field, 3 the title, 6 a conversation, 7 the
 *             European language screen, 13 the START menu, 14 the Party
 *             screen, 16 a battle, 26 the overworld map (0x8x / 0x9x
 *             between)
 *   ER_PLACE  12 the overworld, 10 a town or dungeon, but also some wild
 *             places with a map (the desert); in a battle it runs through
 *             the battle's own steps: only for following the player (ER-9),
 *             L itself tells where there's a map
 *   ER_BATTLE 1 from a battle's start to its end (5 or 6 in the debug
 *             menu's battles): a battle is anything but 0
 * The Party screen dims every card but the chosen one (the first as it
 * opens); its cards are ER_CARD rows apart, so each band of rows is taken
 * from the picture with that card chosen (DOWN), ER-2. */
#define ER_SCREEN 0x03005660
#define ER_PLACE 0x03002330
#define ER_BATTLE 0x0200CAF1
#define ER_FIELD 1
#define ER_MENU 13
#define ER_PARTY 14
#define ER_MAP 26
#define ER_CARD 56
#define ER_V_TITLE 0xF0000080  /* the title or the language screen (ER-6) */
#define ER_V_FORGET 0xF0000081 /* the title or a battle: the pictures go (ER-5, ER-6) */
#define ER_V_PLACE 0xF0000082  /* the kind of place, 0 in a battle (ER-9) */
#define ER_V_BATTLE 0xF0000083 /* a battle: its plates' last picture kept (ER-5) */
/* the party's name plates and HP bars along the top in a battle (ER-5):
 * BG3's first map entry is the first plate's corner exactly while they're
 * up (the combo track has none there) */
#define ER_PLATES 0x0600E002
#define ER_PLATE 0x0212

static uint32_t er_virt(Emu* e, uint32_t addr) {
	int screen = emu_read8(e, ER_SCREEN);
	bool title = screen == 3 || screen == 7;
	bool battle = emu_read8(e, ER_BATTLE) != 0;
	if (addr == ER_V_TITLE) return title;
	if (addr == ER_V_BATTLE) return battle;
	if (addr == ER_V_FORGET) return title || battle;
	if (addr == ER_V_PLACE) return battle ? 0 : emu_read8(e, ER_PLACE);
	return 0;
}

/* a press the game takes (it misses the quickest taps) */
static void er_press(Emu* s, uint32_t key) {
	aw_run(s, key, 4);
	aw_run(s, 0, 4);
}

static bool er_on(Emu* s, int screen) {
	return emu_read8(s, ER_SCREEN) == screen;
}

/* runs up to max frames (not drawn) until the screen byte reads screen */
static bool er_wait(Emu* s, int screen, int max) {
	for (int f = 0; f < max && !er_on(s, screen); ++f) emu_frame_blind(s, 0);
	return er_on(s, screen);
}

/* runs frames until the picture, not dark (the black between the field and
 * the map), has stayed the same for `need` frames after the first (past a
 * slide or a fade): 12 for the Party screen (its cards come in two steps,
 * ~8 frames apart), 4 for the map (Eragon's figure steps in place every 6);
 * false if it hasn't within max */
static bool er_settle(Emu* s, int need, int max) {
	int still = 0;
	for (int f = 0; f < max; ++f) {
		emu_frame(s, 0);
		if (held_still(s, !sn_dark(emu_fb(s)), &still, need + 1)) return true;
	}
	return false;
}

/* back to walking about from the START menu or one of its screens, the
 * map too (B, each step) */
static bool er_to_field(Emu* s) {
	if (er_on(s, ER_FIELD)) return true;
	for (int i = 0; i < 5 && !er_on(s, ER_FIELD); ++i) {
		er_press(s, K_B);
		er_wait(s, ER_FIELD, 40);
	}
	/* (the field takes no START or L for ~120 frames after the menu,
	 * ~140 after the map) */
	aw_run(s, 0, 160);
	return er_on(s, ER_FIELD);
}

static void er_put(const uint32_t* px, uint32_t* out, int w, int h, int y0, int y1) {
	int cw = w < GBA_W ? w : GBA_W;
	for (int y = y0; y < y1 && y < h && y < GBA_H; ++y) memcpy(&out[y * w], &px[y * GBA_W], (size_t) cw * 4);
}

static const char* er_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	/* a battle: the logo (ER-5); elsewhere neither screen opens but from
	 * the field, its menu or the map (ER-4): quick failures */
	if (emu_read8(s, ER_BATTLE) != 0) return "map button did nothing";
	int screen = emu_read8(s, ER_SCREEN);
	if (screen != ER_FIELD && screen != ER_MENU && screen != ER_PARTY && screen != ER_MAP) return "map button did nothing";
	/* the map where L opens one (ER-3): the screen byte reads 0x9A (its
	 * way in) at once; in a town it stays at ER_FIELD. (ER_PLACE doesn't
	 * tell: the desert reads as a town there.) */
	bool map = er_on(s, ER_MAP);
	if (!map) {
		if (!er_to_field(s)) return "not walking about";
		er_press(s, K_L);
		map = (emu_read8(s, ER_SCREEN) & 0x7F) == ER_MAP;
		if (map && !er_wait(s, ER_MAP, 60)) return "the map didn't open";
	}
	if (map) {
		if (!er_settle(s, 4, 120)) return "the map didn't settle";
		if (emu_cancelled(s)) return "called off";
		er_put(emu_fb(s), out, w, h, 0, GBA_H);
		return NULL;
	}
	/* no map here: the Party screen (ER-1), opened afresh so the first
	 * card is chosen */
	if (!er_on(s, ER_FIELD)) return "not walking about";
	er_press(s, K_START);
	if (!er_wait(s, ER_MENU, 60)) return "map button did nothing";
	/* the menu takes A ~50 frames after it's up (its eye keeps moving, so
	 * no still picture tells when): wait, then A until the Party screen
	 * opens (its cursor starts on Party) */
	aw_run(s, 0, 46);
	for (int i = 0; i < 4 && !er_on(s, ER_PARTY); ++i) {
		er_press(s, K_A);
		er_wait(s, ER_PARTY, 12);
	}
	if (!er_on(s, ER_PARTY)) return "the Party screen didn't open";
	if (!er_settle(s, 12, 150)) return "the Party screen didn't settle";
	/* each card from the picture with it chosen (ER-2): DOWN to the next,
	 * until DOWN changes nothing (fewer in the party: the empty slot stays
	 * as drawn) */
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return "out of memory"; /* (no memory for it: issue #140) */
	memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	er_put(emu_fb(s), out, w, h, 0, GBA_H);
	for (int k = 1; k * ER_CARD < GBA_H; ++k) {
		er_press(s, K_DOWN);
		if (!er_settle(s, 12, 60)) return "the Party screen didn't settle";
		if (!er_on(s, ER_PARTY)) return "the Party screen closed";
		if (!memcmp(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)))) break;
		memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
		er_put(emu_fb(s), out, w, h, k * ER_CARD, (k + 1) * ER_CARD);
	}
	if (emu_cancelled(s)) return "called off";
	return NULL;
}

/* ---------------------------------------------------------------- The Lord of the Rings: The Return of the King
 *
 * docs/games/lord-of-the-rings-the-return-of-the-king.md. In a level, the hero's stats page from
 * START's menu, with the backpack as the other view (Toggle `views`, HELD); with START's menu open
 * in the game, the page it isn't showing: the backpack while it shows the stats, else the stats
 * (LOTR-2, LOTR-3); the logo off-game (LOTR-5). The game's own state, per release:
 *   mode  (byte) play in a level: 1 in most, 12 in some (any value but those below); 3 with START's
 *         menu open (and on SELECT's menu, the language screen, the hero's choice and for ~30
 *         frames as the menu closes, with the menu's pointer 0), 9 on the studio logos and the
 *         title, 0 in the story's pictures and a level's conversations
 *   menu  (word) START's menu object while it's open, 0 otherwise
 *   level (word, 0x18 on from menu) the level's object: set from a level's start to its end, through
 *         its conversations (mode 0 there, as in the story's pictures), 0 on the title, its menus and
 *         in the story's pictures
 * START's menu turns through three pages with R (L back): Backpack (where it opens), the skills, the
 * stats ("Hero - Level N"), and round again (L from the backpack is the stats). The game keeps the page only on its stack, so the page
 * up is told by the BG layers it draws with (masked BGxCNT bits): the stats page alone has BG3 in
 * 256 colours, the backpack alone BG1 on character base 2 (and the Rune Forge, a smith's menu opened
 * with R beside a forge in a level, the same menu object, drawn with the backpack's layers but no
 * header buttons). Every page's header has the L and R buttons with arrows, sprites in palette 1
 * along the top; the backpack's slot cursor is palette 3
 * over the slots (the items there are palettes 8 and up). */
#define LOTR_MODE_E 0x03001B5C
#define LOTR_MENU_E 0x0300321C
#define LOTR_MODE_J 0x03001C00
#define LOTR_MENU_J 0x030032BC
#define LOTR_LEVEL_OFF 0x18 /* the level's object: 0x18 bytes on from the menu's pointer, both releases */
#define LOTR_IN_LEVEL 1
#define LOTR_PAUSED 3
#define LOTR_V_LIVE 0xF0000090  /* a level, START's menu open or not: captures (LOTR-1) */
#define LOTR_V_OFF 0xF0000091   /* no level: the title, its menus, the story's pictures: the logo (LOTR-5) */
#define LOTR_V_PAGE 0xF0000092  /* START's page in the game: 0 none, 1 backpack, 2 skills, 3 stats */
enum { LOTR_NONE, LOTR_BACKPACK, LOTR_SKILLS, LOTR_STATS, LOTR_FORGE };

/* the header's L button, as every page of START's menu draws it: a sprite at row 3, palette 1, in
 * the top left corner (the Rune Forge, drawn with the backpack's layers, has no header buttons) */
static bool lotr_header_buttons(Emu* e) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a1 = emu_read16(e, 0x07000000 + i * 8 + 2);
		uint16_t a2 = emu_read16(e, 0x07000000 + i * 8 + 4);
		if ((a0 & 0x0300) == 0x0200) continue; /* (hidden) */
		if ((a0 & 0xFF) == 3 && (a2 >> 12) == 1 && (a1 & 0x1FF) < 16) return true;
	}
	return false;
}

static int lotr_page_drawn(Emu* e) {
	if (emu_read16(e, 0x0400000E) & 0x0080) return LOTR_STATS;
	if ((emu_read16(e, 0x0400000A) & 0x000C) == 0x0008) return lotr_header_buttons(e) ? LOTR_BACKPACK : LOTR_FORGE;
	return LOTR_SKILLS;
}

static int lotr_state(Emu* e, uint32_t modeAt, uint32_t menuAt) {
	/* off-game: no level (the language screen, the logos, the title and its menus, the story's
	 * pictures): -1 */
	if (emu_read32(e, menuAt + LOTR_LEVEL_OFF) == 0) return -1;
	int mode = emu_read8(e, modeAt);
	bool menu = emu_read32(e, menuAt) != 0;
	if (mode == LOTR_PAUSED && menu) return LOTR_PAUSED;
	/* in a level, a conversation (0), SELECT's menu or START's closing (3 with no menu): 0, the last
	 * picture held, no captures (LOTR-8) */
	if (mode == 0 || mode == LOTR_PAUSED || mode == 9 || menu) return 0;
	/* anything else is play: 1 in most of it, 12 in other parts (Aragorn with Gandalf at Orthanc's
	 * foot: the owner's bug report, Dec 16, 2026), the full set not known */
	return LOTR_IN_LEVEL;
}

static uint32_t lotr_virt_at(Emu* e, uint32_t addr, uint32_t modeAt, uint32_t menuAt) {
	int st = lotr_state(e, modeAt, menuAt);
	if (addr == LOTR_V_LIVE) return st == LOTR_IN_LEVEL || st == LOTR_PAUSED;
	if (addr == LOTR_V_OFF) return st < 0;
	if (addr == LOTR_V_PAGE) return st == LOTR_PAUSED ? lotr_page_drawn(e) : LOTR_NONE;
	return 0;
}
static uint32_t lotr_virt_e(Emu* e, uint32_t addr) { return lotr_virt_at(e, addr, LOTR_MODE_E, LOTR_MENU_E); }
static uint32_t lotr_virt_j(Emu* e, uint32_t addr) { return lotr_virt_at(e, addr, LOTR_MODE_J, LOTR_MENU_J); }

/* left out of the pictures: the header's L / R buttons and arrows, and the backpack's slot cursor
 * (LOTR-4) */
static const SpriteRule lotrHide[2] = {
	{ -64, -16, 255, 15, 0, 1023, 0, 1u << 1 },
	{ 96, 16, 255, 159, 0, 1023, 1, 1u << 3 },
};

/* a press the menu takes */
static void lotr_press(Emu* s, uint32_t key) {
	aw_run(s, key, 4);
	aw_run(s, 0, 4);
}

/* runs frames until START's menu shows `page` and the picture has held still for 16 frames (its
 * fade and slide done; the backpack's and the stats' pictures have nothing moving once the cursor
 * is left out); false if not within max */
static bool lotr_settle(Emu* s, uint32_t modeAt, uint32_t menuAt, int page, int max) {
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		bool up = lotr_state(s, modeAt, menuAt) == LOTR_PAUSED && lotr_page_drawn(s) == page;
		if (held_still(s, up, &still, 16)) return true;
	}
	return false;
}

static bool lotr_settle_stats(Emu* s, uint32_t modeAt, uint32_t menuAt, int max);

/* runs frames until START's menu shows `page` (the skills' cursor blinks: no still picture) */
static bool lotr_wait_page(Emu* s, uint32_t modeAt, uint32_t menuAt, int page, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		if (lotr_state(s, modeAt, menuAt) == LOTR_PAUSED && lotr_page_drawn(s) == page) return true;
		emu_frame(s, 0);
	}
	return false;
}

/* turns START's menu to `page` and waits for it to settle: R forward round the three pages
 * (backpack, skills, stats, backpack...), L back, whichever is one step; pressed again while the
 * menu hasn't taken it (it ignores presses for a while after each turn) */
static bool lotr_turn_to(Emu* s, uint32_t modeAt, uint32_t menuAt, int page) {
	for (int turns = 0; turns < 3 && lotr_page_drawn(s) != page; ++turns) {
		int from = lotr_page_drawn(s);
		uint32_t key = (page - from + 3) % 3 == 1 ? K_R : K_L;
		bool moved = false;
		for (int tries = 0; tries < 8 && !moved && !emu_cancelled(s); ++tries) {
			lotr_press(s, key);
			for (int f = 0; f < 30 && !moved; ++f) {
				emu_frame(s, 0);
				moved = lotr_page_drawn(s) != from;
			}
		}
		if (!moved) return false;
		if (!lotr_wait_page(s, modeAt, menuAt, lotr_page_drawn(s), 60)) return false;
	}
	return page == LOTR_STATS ? lotr_settle_stats(s, modeAt, menuAt, 240) : lotr_settle(s, modeAt, menuAt, page, 240);
}

/* the stats page settled: up and its left column (the figures and the portrait, which nothing
 * animates) unchanged for 16 frames; the column of abilities on the right has a cursor whose colours
 * turn every 4 frames while there are points to spend (LOTR-12), and the header a line that
 * shimmers */
#define LOTR_STATS_STILL_W 104
#define LOTR_HEADER_ROWS 18
static bool lotr_settle_stats(Emu* s, uint32_t modeAt, uint32_t menuAt, int max) {
	BIG(uint32_t, prev, GBA_W * GBA_H);
	if (!prev) return false;
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (lotr_state(s, modeAt, menuAt) != LOTR_PAUSED || lotr_page_drawn(s) != LOTR_STATS) {
			still = 0;
			continue;
		}
		bool same = still > 0;
		for (int y = 16; y < GBA_H && same; ++y)
			same = !memcmp(&prev[y * GBA_W], &emu_fb(s)[y * GBA_W], sizeof(uint32_t) * LOTR_STATS_STILL_W);
		still = same ? still + 1 : 1;
		if (still >= 16) return true;
		for (int y = 16; y < GBA_H; ++y)
			memcpy(&prev[y * GBA_W], &emu_fb(s)[y * GBA_W], sizeof(uint32_t) * LOTR_STATS_STILL_W);
	}
	return false;
}

static void lotr_put_rows(Emu* s, uint32_t* out, int w, int h, int y0) {
	int cw = w < GBA_W ? w : GBA_W;
	for (int y = y0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (size_t) cw * 4);
}
static void lotr_put(Emu* s, uint32_t* out, int w, int h) {
	lotr_put_rows(s, out, w, h, 0);
}

/* the stats: the header as drawn, and below it the page drawn on a frame with BG palette 0's colours
 * 1-3 (which the game turns every 4 frames, the chosen ability's when there are points to spend)
 * set to colours 4-6 (the other abilities' yellow), so no ability stands out (LOTR-12): tried on
 * frames until the game hasn't turned them in the frame drawn */
static void lotr_put_stats(Emu* s, uint32_t* out, int w, int h) {
	lotr_put(s, out, w, h);
	for (int tries = 0; tries < 8 && !emu_cancelled(s); ++tries) {
		uint16_t want[3];
		for (int i = 0; i < 3; ++i) {
			want[i] = emu_read16(s, 0x05000008 + i * 2);
			emu_write16(s, 0x05000002 + i * 2, want[i]);
		}
		emu_frame(s, 0);
		bool kept = true;
		for (int i = 0; i < 3; ++i) kept = kept && emu_read16(s, 0x05000002 + i * 2) == want[i];
		if (kept) {
			lotr_put_rows(s, out, w, h, LOTR_HEADER_ROWS);
			return;
		}
	}
	lotr_put_rows(s, out, w, h, LOTR_HEADER_ROWS); /* (the game turned them every frame: as drawn) */
}

/* the backpack: its header as drawn, and below it the page drawn again without BG1, which holds
 * only the header's title and the chosen item's name and lines, so the panel behind them shows
 * there instead (LOTR-9) */
static void lotr_put_backpack(Emu* s, uint32_t* out, int w, int h) {
	lotr_put(s, out, w, h);
	emu_layers(s, 0x1F & ~0x02);
	emu_frame(s, 0);
	lotr_put_rows(s, out, w, h, LOTR_HEADER_ROWS);
	emu_layers(s, 0x1F);
	emu_frame(s, 0);
}

/* START in a level until the game's menu is up (pressed again while it isn't: the game takes no
 * START for a moment after its menu closes), then the backpack settled */
static bool lotr_open_menu(Emu* s, uint32_t modeAt, uint32_t menuAt) {
	bool open = false;
	for (int tries = 0; tries < 6 && !open && !emu_cancelled(s); ++tries) {
		if (lotr_state(s, modeAt, menuAt) == LOTR_IN_LEVEL) lotr_press(s, K_START);
		for (int f = 0; f < 40 && !open; ++f) {
			emu_frame(s, 0);
			open = lotr_state(s, modeAt, menuAt) == LOTR_PAUSED;
		}
	}
	return open && lotr_settle(s, modeAt, menuAt, LOTR_BACKPACK, 240);
}

/* out of the Rune Forge (B), back to the level (LOTR-11) */
static bool lotr_leave_forge(Emu* s, uint32_t modeAt, uint32_t menuAt) {
	for (int tries = 0; tries < 6 && !emu_cancelled(s); ++tries) {
		if (lotr_state(s, modeAt, menuAt) == LOTR_IN_LEVEL) return true;
		if (lotr_state(s, modeAt, menuAt) == LOTR_PAUSED) lotr_press(s, K_B);
		for (int f = 0; f < 60 && lotr_state(s, modeAt, menuAt) != LOTR_IN_LEVEL; ++f) emu_frame(s, 0);
	}
	return lotr_state(s, modeAt, menuAt) == LOTR_IN_LEVEL;
}

static const char* lotr_pages_at(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h,
                                 uint32_t modeAt, uint32_t menuAt) {
	int most = *n;
	*n = 0, *step = 1;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int st = lotr_state(s, modeAt, menuAt);
	if (st != LOTR_IN_LEVEL && st != LOTR_PAUSED) return "map button did nothing";
	emu_hide_sprites(s, lotrHide, 2);
	/* (the forge told only once it has gone 20 frames without the header's buttons: START's menu
	 * draws them a moment after its layers as it opens) */
	bool forge = st == LOTR_PAUSED && lotr_page_drawn(s) == LOTR_FORGE;
	for (int f = 0; f < 20 && forge; ++f) {
		emu_frame(s, 0);
		forge = lotr_state(s, modeAt, menuAt) == LOTR_PAUSED && lotr_page_drawn(s) == LOTR_FORGE;
	}
	if (forge) {
		/* the Rune Forge: it shows the items itself, so the stats, alone: out of the forge, then
		 * START's menu and its stats page as in play (LOTR-11) */
		if (!lotr_leave_forge(s, modeAt, menuAt)) return "map button did nothing (the forge didn't close)";
		if (!lotr_open_menu(s, modeAt, menuAt)) return "map button did nothing (START's menu didn't open)";
		if (!lotr_turn_to(s, modeAt, menuAt, LOTR_STATS)) return "map button did nothing (the stats page didn't open)";
		if (emu_cancelled(s)) return "called off";
		lotr_put_stats(s, out[0], w, h);
		*n = 1;
		return NULL;
	}
	if (st == LOTR_PAUSED) {
		/* START's menu open in the game: the page it isn't showing, alone (LOTR-3) */
		if (!lotr_wait_page(s, modeAt, menuAt, lotr_page_drawn(s), 60)) return "map button did nothing (the menu didn't settle)";
		int want = lotr_page_drawn(s) == LOTR_STATS ? LOTR_BACKPACK : LOTR_STATS;
		if (!lotr_turn_to(s, modeAt, menuAt, want)) return "map button did nothing (the menu didn't turn)";
		if (emu_cancelled(s)) return "called off";
		if (want == LOTR_BACKPACK) lotr_put_backpack(s, out[0], w, h);
		else lotr_put_stats(s, out[0], w, h);
		*n = 1;
		return NULL;
	}
	/* in a level: START opens the menu on the backpack; L from there is the stats (LOTR-1, LOTR-2) */
	if (!lotr_open_menu(s, modeAt, menuAt)) return "map button did nothing (START's menu didn't open)";
	if (most < 2) return "no room";
	lotr_put_backpack(s, out[1], w, h);
	if (!lotr_turn_to(s, modeAt, menuAt, LOTR_STATS)) return "map button did nothing (the stats page didn't open)";
	if (emu_cancelled(s)) return "called off";
	lotr_put_stats(s, out[0], w, h);
	*n = 2;
	return NULL;
}
static const char* lotr_pages_e(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	return lotr_pages_at(s, state, out, n, step, w, h, LOTR_MODE_E, LOTR_MENU_E);
}
static const char* lotr_pages_j(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	return lotr_pages_at(s, state, out, n, step, w, h, LOTR_MODE_J, LOTR_MENU_J);
}

/* ---------------------------------------------------------------- The Nightmare Before Christmas: The Pumpkin King
 *
 * docs/games/nightmare-before-xmas.md. In play, the area map (SELECT);
 * where the map doesn't come up, START's screen (Pick-ups / Extras, the
 * Mayor's hint, the pick-up count) without its cursor (NBC-2, NBC-3); the
 * logo off-game and once Jack's health is gone (NBC-6). The game's own objects (the same offsets in both
 * releases; the Japanese release's IWRAM words 4 lower):
 *   scene  (word) the play scene's object, 0 on the title, the file
 *          screen and the story's pictures; its byte +0x18 is 0 in play
 *          and counts up to 0x1F as the game fades out to the map or
 *          START's screen (back to 0 as it fades back)
 *   mode   (word, right after it; the game's manager object's +0x30B8)
 *          1 in play (and with the map or START's screen up), 5 a
 *          conversation, 8 a room change fading out, 0 between rooms
 *   jack   (word) Jack's object (0x0200062C), its state at +0x58; his
 *          health the byte at 0x0200062E (5 at the start), 0 from the
 *          blow that ends him through the Game Over screen, back as
 *          Continue puts him in the room again
 * The game's set-mode code (0x080B1814 in BNCE, 0x080B1908 in BNCJ)
 * refuses the map (mode 4) and START's screen (mode 3) alike when the mode
 * is 5 or Jack's state is 0x0E or 0x10, so where one opens the other does
 * too. The map is mode 0, every BG layer and sprites in 2D mapping (DISPCNT
 * 0x1F00); START's screen BG0, BG2, BG3 and sprites in 1D (0x1D40); play
 * always has 1D mapping on. */
#define NBC_SCENE_U 0x03006EC8
#define NBC_SCENE_J 0x03006EC4
#define NBC_JACK_U 0x03007118
#define NBC_JACK_J 0x03007114
#define NBC_FADE 0x18
#define NBC_JACK_STATE 0x58
#define NBC_HEALTH 0x0200062E
#define NBC_DISP_MASK 0x1F47
#define NBC_DISP_MAP 0x1F00
#define NBC_DISP_START 0x1D40
#define NBC_V_OFF 0xF00000A0  /* off-game (the title, file screen, story pictures, minigames) or Jack's health gone (NBC-6) */
#define NBC_V_PLAY 0xF00000A1 /* in play, nothing in the way of SELECT (NBC-2) */
#define NBC_V_OWN 0xF00000A2  /* the map or START's screen open in the game (NBC-5) */

static bool nbc_jp(Emu* e) {
	return emu_read8(e, 0x080000AF) == 'J';
}

static uint32_t nbc_scene(Emu* e) {
	uint32_t p = emu_read32(e, nbc_jp(e) ? NBC_SCENE_J : NBC_SCENE_U);
	return p >= 0x02000000 && p < 0x02040000 ? p : 0;
}

static uint32_t nbc_mode(Emu* e) {
	return emu_read32(e, (nbc_jp(e) ? NBC_SCENE_J : NBC_SCENE_U) + 4);
}

static int nbc_fade(Emu* e) {
	uint32_t p = nbc_scene(e);
	return p ? emu_read8(e, p + NBC_FADE) : 0;
}

/* Jack's state lets the game take SELECT and START */
static bool nbc_jack_free(Emu* e) {
	uint32_t j = emu_read32(e, nbc_jp(e) ? NBC_JACK_J : NBC_JACK_U);
	if (j < 0x02000000 || j >= 0x02040000) return false;
	uint32_t st = emu_read32(e, j + NBC_JACK_STATE);
	return st != 0x0E && st != 0x10;
}

static uint32_t nbc_virt(Emu* e, uint32_t addr) {
	uint32_t scene = nbc_scene(e);
	if (addr == NBC_V_OFF) return scene == 0 || emu_read8(e, NBC_HEALTH) == 0;
	if (!scene || nbc_mode(e) != 1) return 0;
	if (addr == NBC_V_PLAY) return nbc_fade(e) == 0 && nbc_jack_free(e);
	if (addr == NBC_V_OWN) return nbc_fade(e) != 0;
	return 0;
}

/* the map's marker, Jack's head (16x16, palette 1), wherever it is: left
 * out while the map settles, as it cycles its tiles (1, 3, 5) and goes out for a third of a
 * second every second or so */
static const SpriteRule nbcMarker[1] = { { -64, -64, 240, 160, 0, 7, -1, 1u << 1, 0, 1u << 1 } };
/* START's screen's cursor (8x8, palette 1, bobbing at x 10, y 18-19; the
 * box has room round it) */
static const SpriteRule nbcCursor[1] = { { 0, 8, 24, 30, 0, 1023, -1, 1u << 1, 0, 1u << 0 } };

static bool nbc_display_is(Emu* s, unsigned disp) {
	return (emu_read16(s, 0x04000000) & NBC_DISP_MASK) == disp;
}

/* frames until the screen (`disp` in the display's layers, the play
 * scene faded out) has held still for `need` (held_still: up, then `need`
 * frames the same); false if not within max */
static bool nbc_settle(Emu* s, unsigned disp, int need, int max) {
	int still = 0;
	for (int f = 0; f < max; ++f) {
		emu_frame(s, 0);
		if (emu_cancelled(s)) return false;
		if (held_still(s, nbc_display_is(s, disp) && nbc_fade(s) == 0x1F, &still, need + 1)) return true;
	}
	return false;
}

/* the marker at its full size (tile 1) in the sprite table the next frame
 * draws */
static bool nbc_marker_full(Emu* s) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8);
		uint16_t a1 = emu_read16(s, 0x07000000 + i * 8 + 2);
		uint16_t a2 = emu_read16(s, 0x07000000 + i * 8 + 4);
		if ((a0 & 0x0300) == 0x0200) continue;
		if ((a2 & 0x3FF) == 1 && (a2 >> 12) == 1 && (a0 >> 14) == 0 && (a1 >> 14) == 1) return true;
	}
	return false;
}

static const char* nbc_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w < GBA_W || h < GBA_H) return "picture too small";
	emu_hide_sprites(s, NULL, 0);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	/* a conversation, a room change, Jack busy: neither opens (NBC-4) */
	if (!nbc_virt(s, NBC_V_PLAY)) return "map button did nothing";
	/* the map (NBC-2): its display comes some 27 frames after SELECT, then
	 * fades in over 30; taken once still (the marker left out while it
	 * settles), then with the marker at its full size */
	aw_run(s, K_SELECT, 4);
	bool map = false;
	for (int f = 0; f < 60 && !map; ++f) {
		emu_frame_blind(s, 0);
		map = nbc_display_is(s, NBC_DISP_MAP) && nbc_fade(s) == 0x1F;
	}
	if (map) {
		emu_hide_sprites(s, nbcMarker, 1);
		bool still = nbc_settle(s, NBC_DISP_MAP, 4, 120);
		emu_hide_sprites(s, NULL, 0);
		if (!still) return emu_cancelled(s) ? "called off" : "the map didn't settle";
		for (int f = 0; f < 90; ++f) {
			bool full = nbc_marker_full(s);
			emu_frame(s, 0);
			if (full && nbc_marker_full(s)) break;
		}
		if (!nbc_display_is(s, NBC_DISP_MAP)) return "the map closed";
		if (emu_cancelled(s)) return "called off";
		er_put(emu_fb(s), out, w, h, 0, GBA_H);
		return NULL;
	}
	/* no map came up: START's screen instead (NBC-3), from the moment
	 * again, its cursor left out */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	aw_run(s, K_START, 4);
	emu_hide_sprites(s, nbcCursor, 1);
	bool up = nbc_settle(s, NBC_DISP_START, 4, 150);
	if (up && !emu_cancelled(s)) er_put(emu_fb(s), out, w, h, 0, GBA_H);
	emu_hide_sprites(s, NULL, 0);
	if (emu_cancelled(s)) return "called off";
	return up ? NULL : "map button did nothing";
}

/* ---------------------------------------------------------------- MOTHER 3
 *
 * docs/games/mother-3.md. Walking about, the area's map where R opens one
 * (M3-2), else START's Status screen, a page per party member (M3-3); the
 * logo on the title and file screens (M3-6). The same addresses in the
 * Japanese release and the English translations:
 *   M3_MODE   0 walking about, 1 a text box (and scenes, and the story's own
 *             battles), 6 / 7 between rooms, 8 an enemy met (the swirl), 9 a
 *             battle (to the end of its results), 0x0A one of START's
 *             screens (Goods, Equip, PSI, Status), 0x0D the area map (R),
 *             0x0E START's menu, 0x0F the unused debug menu
 *   M3_MAP    (half) the area (the debug menu's map number); 0 on the title,
 *             the file screens and before, and on START's screens
 *   M3_ICON   START's menu: its icon (0 Goods, 1 Equip, 2 PSI, 3 Status,
 *             4 Sleep)
 *   M3_SCREEN 1 while one of the menu's screens is open
 *   M3_WHO    the party member the Status shows (0 the first)
 *   M3_SCENE  bit 0x10 while a scene plays (also while walking about:
 *             between two rooms, M3_MODE 6 / 7, and a dash carried into the
 *             next room, M3_MODE 0, until it stops; not in a conversation the
 *             player starts)
 *   M3_SCREEN_PTR (word) 0x0202CD88 while the battle screen of a story
 *             battle (M3_MODE 1: the Prologue's Mole Cricket) is up, else
 *             0x0202CD48 (0 on the title)
 * Sprites: the area map's scroll arrows (tiles 916-919, at its top and
 * bottom edges), the Status's L / R badges with their orange arrows (tiles
 * 592-595, either end of the portraits). */
#define M3_MODE 0x02005C00
#define M3_MAP 0x0201963C
#define M3_ICON 0x020281EB
#define M3_SCREEN 0x02000024
#define M3_WHO 0x02018E92
#define M3_SCENE 0x0200DEB7
#define M3_SCREEN_PTR 0x02000008
#define M3_PAGES 8
#define M3_V_LOGO 0xF0000060 /* the title, a scene or a battle */
#define M3_HELP_Y 128 /* the Status's help window: rows 130-159, the gap above it from 128 */
static const SpriteRule m3MapArrows = { 0, -16, 240, 160, 916, 919, -1 };
static const SpriteRule m3StatusLR = { -16, -16, 240, 24, 592, 595, -1 };

/* the title and file screens: no area (START's screens clear it too, so
 * not on one of those) */
static bool m3_title(Emu* e) {
	return emu_read16(e, M3_MAP) == 0 && emu_read8(e, M3_MODE) != 0x0A;
}

/* a battle (M3-11) or a scene (M3-10): the logo */
static bool m3_battle(Emu* e) {
	int mode = emu_read8(e, M3_MODE);
	return mode == 0x08 || mode == 0x09 || emu_read32(e, M3_SCREEN_PTR) == 0x0202CD88;
}

static bool m3_scene(Emu* e) {
	int mode = emu_read8(e, M3_MODE);
	return (emu_read8(e, M3_SCENE) & 0x10) && mode != 0 && mode != 6 && mode != 7;
}

static uint32_t m3_virt(Emu* e, uint32_t addr) {
	if (addr == M3_V_LOGO) return m3_title(e) || m3_battle(e) || m3_scene(e);
	return 0;
}

static bool m3_menu(int mode) {
	return mode == 0x0A || mode == 0x0D || mode == 0x0E;
}

/* runs until the mode has held 12 frames (at most n) */
static void m3_settle_mode(Emu* s, int n) {
	int last = -1, held = 0;
	for (int f = 0; f < n && held < 12; ++f) {
		emu_frame_blind(s, 0);
		int m = emu_read8(s, M3_MODE);
		held = m == last ? held + 1 : 0;
		last = m;
	}
}

static bool m3_wait_mode(Emu* s, int mode, int n) {
	for (int f = 0; f < n && emu_read8(s, M3_MODE) != mode; ++f) emu_frame_blind(s, 0);
	return emu_read8(s, M3_MODE) == mode;
}

/* sprites shown that aren't the map's scroll arrows (its marker: blinking) */
static int m3_marks(Emu* s) {
	int n = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a2 = emu_read16(s, 0x07000004 + i * 8);
		if ((a0 & 0x0300) == 0x0200) continue; /* (off) */
		int t = a2 & 0x3FF;
		if (t >= 916 && t <= 919) continue;
		++n;
	}
	return n;
}

/* the Status faded in (its window's white left edge, x 3) and the same in
 * 4 looks, 4 frames apart */
static bool m3_settle(Emu* s) {
	int still = 0;
	for (int f = 0; f < 120; ++f) {
		aw_run(s, 0, 4);
		if (held_still(s, (emu_pixel(s, 3, 140) & 0xFFFFFF) == 0xFFFFFF, &still, 4)) return true;
	}
	return false;
}

static void m3_put(const uint32_t* src, uint32_t* dst, int w, int h) {
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&dst[y * w], &src[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
}

/* The Status without its help window (M3-3: "Press the A Button for skill
 * info.", a prompt): the menu's brown background there, as in the gap
 * above it. Found by its white left edge at x 3 under that gap; left as it
 * is if not found. */
static void m3_no_help(uint32_t* px, int w) {
	if (w < GBA_W) return;
	uint32_t bg = px[M3_HELP_Y * w + 3];
	if ((bg & 0xFFFFFF) != (px[M3_HELP_Y * w] & 0xFFFFFF) || (px[140 * w + 3] & 0xFFFFFF) != 0xFFFFFF) return;
	for (int y = M3_HELP_Y; y < GBA_H; ++y) {
		for (int x = 0; x < GBA_W; ++x) px[y * w + x] = bg;
	}
}

/* the last first view found a map: the Status is then the toggle's other
 * view (GEN-14); reset by composers_forget */
static volatile bool m3HasMap;
/* the pages MOTHER 3's and MOTHER's composers take (one game at a time) */
BIG_FILE2(uint32_t, m3Page, M3_PAGES, GBA_W * GBA_H)
static bool m3_alt_here(Emu* live) {
	(void) live;
	return m3HasMap;
}
static const char* m3_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	uint32_t (*page)[GBA_W * GBA_H] = m3PageGet();
	if (!page) return "out of memory"; /* (issue #140) */
	int max = *nOut < M3_PAGES ? *nOut : M3_PAGES;
	*nOut = 1;
	*step = 300; /* 5 seconds a party member (M3-3) */
	emu_hide_sprites(s, NULL, 0);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (m3_title(s)) return "the title"; /* (M3-6) */
	if (m3_battle(s)) return "a battle"; /* (M3-11) */
	if (m3_scene(s)) return "a scene"; /* (M3-10) */
	/* back to walking about from the menu or the map (M3-4) */
	for (int i = 0; i < 5 && m3_menu(emu_read8(s, M3_MODE)); ++i) {
		aw_run(s, K_B, 6);
		m3_settle_mode(s, 120); /* (a screen passes through 0 and 6 on its way back to the menu) */
	}
	m3_settle_mode(s, 60);
	if (emu_read8(s, M3_MODE) != 0) return "not walking about"; /* (M3-5) */

	/* the area's map (M3-2): R, where there's one; not for the toggle's other view, the Status (GEN-14) */
	const bool wantStatus = mapcap_alt_view();
	if (!wantStatus) aw_run(s, K_R, 4);
	if (!wantStatus && m3_wait_mode(s, 0x0D, 90)) {
		m3HasMap = true;
		emu_hide_sprites(s, &m3MapArrows, 1);
		aw_run(s, 0, 30);
		/* the frame with the most of its marks shown (its marker blinks) */
		int best = -1;
		for (int f = 0; f < 60; ++f) {
			int n = m3_marks(s);
			emu_frame(s, 0);
			if (n > best) {
				best = n;
				memcpy(page[0], emu_fb(s), sizeof(page[0]));
			}
		}
		if (emu_cancelled(s)) return "called off";
		if (emu_read8(s, M3_MODE) != 0x0D) return "the map closed";
		m3_put(page[0], out[0], w, h);
		return NULL;
	}
	if (emu_read8(s, M3_MODE) != 0) return "not walking about";
	if (!wantStatus) m3HasMap = false; /* (no map here: the Status is the picture already) */

	/* no map here: START, Status, A (M3-3) */
	/* (waits generous: with the HQ audio mix the game lags, M3-9) */
	aw_run(s, K_START, 6);
	if (!m3_wait_mode(s, 0x0E, 120)) return "the menu didn't open";
	aw_run(s, 0, 16);
	for (int i = 0; i < 6 && emu_read8(s, M3_ICON) != 3; ++i) {
		aw_run(s, K_RIGHT, 4);
		aw_run(s, 0, 10);
	}
	if (emu_read8(s, M3_ICON) != 3) return "Status not reached";
	emu_hide_sprites(s, &m3StatusLR, 1);
	aw_run(s, K_A, 4);
	if (!m3_wait_mode(s, 0x0A, 120) || emu_read8(s, M3_SCREEN) != 1) return "the Status didn't open";
	if (!m3_settle(s)) return "the Status didn't fade in";
	int first = emu_read8(s, M3_WHO), n = 0;
	for (; n < max; ++n) {
		if (n) {
			aw_run(s, K_R, 4);
			aw_run(s, 0, 8);
			if (!m3_settle(s)) return "the Status didn't settle";
			if (emu_read8(s, M3_SCREEN) != 1 || emu_read8(s, M3_MODE) != 0x0A) return "the Status closed";
			if (emu_read8(s, M3_WHO) == first) break; /* (round to the first again) */
		}
		if (emu_cancelled(s)) return "called off";
		memcpy(page[n], emu_fb(s), sizeof(page[n]));
	}
	*nOut = n;
	for (int k = 0; k < n; ++k) {
		m3_put(page[k], out[k], w, h);
		m3_no_help(out[k], w);
	}
	return NULL;
}

/* ------------------------------------------------------------ MOTHER 1+2
 *
 * docs/games/mother-1-2.md. Two games on one cartridge, each with its own
 * code and RAM: the compilation's menus and MOTHER 2 show the logo (the
 * A2UJ profile, M12-2, M12-3); while MOTHER runs, m12_pick switches to
 * A2U1 (M12-12): walking about, its map where START opens one (M12-4), else
 * the Status a page per party member (M12-5). MOTHER's names, from the m12
 * disassembly (github.com/Normmatt/m12), the same in the English
 * translation:
 *   M1_IRQ_AT  the interrupt vector: MOTHER copies its handler to
 *              M1_IRQ (gUnknown_03000C70), the menus and MOTHER 2 run
 *              theirs from 0x03001310
 *   M1_BG0BUF  gBg0TilemapBuffer: BG0's 32x32 map, every window (all 0
 *              walking about)
 *   M1_VBLANK  v_blank_fnc: the battle's own from its start to its end, 0
 *              otherwise
 *   M1_PARTY   gGameInfo's CharactersInParty[4] (0 on the title)
 *   M1_AREA    gUnknown_030007F8: 1 or 2 where START opens the map
 *              (UseMap), else "This location is not on the map."
 *   M1_MUSIC   gCurrentBgMusic (with M1_AREA: another area)
 * DISPCNT: walking about BG0 + BG2 (0x1500), the map BG3 alone (0x1800),
 * a battle BG0, BG1, BG3. Window tiles (BG0): 0xF0DB a window's top left
 * corner, 0xF0DC its top edge, 0xF010 blank; the Status's name box at
 * (9..18, 0..2) with its cursor at (10, 1) (0xF0FF, blinking), its PSI
 * window's title with the arrow to turn its list at (19, 3) (0xF0E0) and
 * a blank before it at (18, 3). */
#define M1_IRQ_AT 0x03007FFC
#define M1_IRQ 0x03000C70
#define M1_BG0BUF 0x03001530
#define M1_VBLANK 0x03003494
#define M1_PARTY 0x03003198
#define M1_AREA 0x030007F8
#define M1_MUSIC 0x03000798
#define M1_PAGES 8
_Static_assert(M1_PAGES <= M3_PAGES, "MOTHER's pages go in MOTHER 3's buffer");
#define M1_V_LOGO 0xF00000E0 /* not in the game yet (the title, its file screen), or a battle */
#define M1_TILE_CORNER 0xF0DB
#define M1_TILE_EDGE 0xF0DC
#define M1_TILE_BLANK 0xF010

static bool m1_running(Emu* e) {
	return emu_read32(e, M1_IRQ_AT) == M1_IRQ;
}

static const char* m12_pick(Emu* e) {
	return m1_running(e) ? "A2U1" : NULL;
}

static bool m1_in_game(Emu* e) {
	return emu_read8(e, M1_PARTY) != 0;
}

static bool m1_battle(Emu* e) {
	return emu_read32(e, M1_VBLANK) != 0;
}

static uint32_t m1_virt(Emu* e, uint32_t addr) {
	if (addr == M1_V_LOGO) return !m1_running(e) || !m1_in_game(e) || m1_battle(e);
	return 0;
}

static uint16_t m1_bg0(Emu* e, int x, int y) {
	return emu_read16(e, M1_BG0BUF + (uint32_t) (y * 32 + x) * 2);
}

static unsigned m1_shown(Emu* e) {
	return (emu_read16(e, 0x04000000) >> 8) & 0x0F;
}

/* walking about: no window up, the field (BG2) shown */
static bool m1_walking(Emu* e) {
	if (m1_shown(e) != 0x05 || m1_battle(e) || !m1_in_game(e)) return false;
	for (int i = 0; i < 32 * 20; ++i) {
		if (emu_read16(e, M1_BG0BUF + (uint32_t) i * 2)) return false;
	}
	return true;
}

/* the Status (B): its name box above the windows, nothing at the top left */
static bool m1_status_open(Emu* e) {
	return m1_bg0(e, 0, 0) == 0 && m1_bg0(e, 9, 0) == M1_TILE_CORNER && m1_bg0(e, 0, 3) == M1_TILE_CORNER;
}

/* the command menu (A) alone: its window at the top left and the party's
 * window along the bottom, no conversation's box above that */
static bool m1_command_open(Emu* e) {
	if (m1_bg0(e, 0, 0) != M1_TILE_CORNER || m1_bg0(e, 0, 15) != M1_TILE_CORNER) return false;
	for (int y = 6; y < 15; ++y) {
		for (int x = 0; x < 30; ++x) {
			if (m1_bg0(e, x, y)) return false;
		}
	}
	return true;
}

static bool m1_map_open(Emu* e) {
	return m1_shown(e) == 0x08;
}

static bool m1_map_here(Emu* e) {
	return (uint8_t) (emu_read8(e, M1_AREA) - 1) <= 1;
}

/* the Status where the map is: the toggle's other view (GEN-14) */
static bool m1_alt_here(Emu* live) {
	return m1_map_here(live);
}

/* runs until walking about (at most n frames) */
static bool m1_wait_walking(Emu* s, int n) {
	for (int f = 0; f < n && !m1_walking(s); ++f) emu_frame_blind(s, 0);
	return m1_walking(s);
}

/* the 8x8 cell (x, y) of the picture made a copy of the cell (sx, sy) */
static void m1_cell(uint32_t* px, int x, int y, int sx, int sy) {
	for (int r = 0; r < 8; ++r) memcpy(&px[(y * 8 + r) * GBA_W + x * 8], &px[(sy * 8 + r) * GBA_W + sx * 8], 8 * sizeof(uint32_t));
}

/* The Status without its prompts (M12-5): the name box's cursor (blank
 * there, as in its other blinking frames) and the arrow before PSI that
 * turns its list (the window's top edge there, as before Status), as the
 * hidden copy's BG0 map has them. */
static void m1_no_prompts(Emu* s, uint32_t* px) {
	if (m1_bg0(s, 10, 1) != M1_TILE_BLANK) {
		for (int x = 11; x < 18; ++x) {
			if (m1_bg0(s, x, 1) == M1_TILE_BLANK) {
				m1_cell(px, 10, 1, x, 1);
				break;
			}
		}
	}
	if (m1_bg0(s, 17, 3) == M1_TILE_EDGE) {
		for (int x = 18; x <= 19; ++x) {
			if (m1_bg0(s, x, 3) != M1_TILE_EDGE) m1_cell(px, x, 3, 17, 3);
		}
	}
}

/* sprites shown (the map's marker blinks) */
static int m1_sprites(Emu* s) {
	int n = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8);
		if ((a0 & 0x0300) == 0x0200) continue; /* (off) */
		int y = a0 & 0xFF;
		if (y >= GBA_H && y < 240) continue;
		++n;
	}
	return n;
}

/* the windows drawn and still: BG0's map unchanged for 6 frames, the
 * name box's blinking cursor aside (at most n frames), then a frame drawn */
static bool m1_still(Emu* s, int n) {
	static uint16_t last[32 * 20];
	int still = 0;
	memset(last, 0xFF, sizeof(last));
	for (int f = 0; f < n && still < 6; ++f) {
		emu_frame_blind(s, 0);
		bool same = true;
		for (int i = 0; i < 32 * 20; ++i) {
			uint16_t t = i == 32 + 10 ? 0 : emu_read16(s, M1_BG0BUF + (uint32_t) i * 2);
			same = same && t == last[i];
			last[i] = t;
		}
		still = same ? still + 1 : 0;
	}
	aw_run(s, 0, 2);
	return still >= 6;
}

static const char* m1_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	uint32_t (*page)[GBA_W * GBA_H] = m3PageGet(); /* (MOTHER 3's: M1_PAGES fits) */
	if (!page) return "out of memory"; /* (issue #140) */
	int max = *nOut < M1_PAGES ? *nOut : M1_PAGES;
	*nOut = 1;
	*step = 300; /* 5 seconds a party member (M12-5) */
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (!m1_running(s)) return "not MOTHER";
	if (!m1_in_game(s)) return "the title";
	if (m1_battle(s)) return "a battle"; /* (M12-8) */
	/* back to walking about from the Status, the command menu or the map (M12-6) */
	for (int i = 0; i < 3 && !m1_walking(s); ++i) {
		if (!m1_status_open(s) && !m1_command_open(s) && !m1_map_open(s)) break;
		aw_run(s, K_B, 4);
		if (m1_wait_walking(s, 90)) aw_run(s, 0, 20); /* (the game takes no buttons for a moment after) */
	}
	if (!m1_walking(s)) return "not walking about"; /* (M12-7) */

	/* the map (M12-4): START, where there's one; not for the toggle's other view, the Status (GEN-14) */
	if (m1_map_here(s) && !mapcap_alt_view()) {
		aw_run(s, K_START, 4);
		for (int f = 0; f < 120 && !m1_map_open(s); ++f) emu_frame_blind(s, 0);
		if (!m1_map_open(s)) return "the map didn't open";
		aw_run(s, 0, 40); /* (its fade in) */
		/* the frame with its marker shown (it blinks) */
		int best = -1;
		for (int f = 0; f < 32; ++f) {
			emu_frame(s, 0);
			int n = m1_sprites(s);
			if (n > best) {
				best = n;
				memcpy(page[0], emu_fb(s), sizeof(page[0]));
			}
		}
		if (emu_cancelled(s)) return "called off";
		if (!m1_map_open(s)) return "the map closed";
		m3_put(page[0], out[0], w, h);
		return NULL;
	}

	/* no map here: the Status (B), its windows alone (M12-5) */
	aw_run(s, K_B, 4);
	for (int f = 0; f < 60 && !m1_status_open(s); ++f) emu_frame_blind(s, 0);
	if (!m1_status_open(s)) return "the Status didn't open";
	if (!m1_still(s, 60)) return "the Status didn't settle";
	void* tmp = malloc(emu_state_size(s));
	if (!tmp || !emu_state_save(s, tmp)) {
		free(tmp);
		return "state save failed";
	}
	emu_layers(s, 0x01); /* (only the windows: the field and the party left out) */
	emu_state_load(s, tmp);
	free(tmp);
	aw_run(s, 0, 2);
	int n = 0, members = 0;
	for (int i = 0; i < 4; ++i) members += emu_read8(s, M1_PARTY + i) != 0; /* (at most: guests among them) */
	for (; n < max && n < members; ++n) {
		if (n) {
			aw_run(s, K_DOWN, 4);
			if (!m1_still(s, 60)) {
				emu_layers(s, 0x1F);
				return "the Status didn't settle";
			}
			if (!m1_status_open(s)) {
				emu_layers(s, 0x1F);
				return "the Status closed";
			}
		}
		if (emu_cancelled(s)) {
			emu_layers(s, 0x1F);
			return "called off";
		}
		memcpy(page[n], emu_fb(s), sizeof(page[n]));
		m1_no_prompts(s, page[n]);
		/* (a member the Status doesn't turn to, Pippi following: the same page again) */
		if (n && !memcmp(page[n], page[n - 1], sizeof(page[n]))) break;
	}
	emu_layers(s, 0x1F);
	*nOut = n;
	for (int k = 0; k < n; ++k) m3_put(page[k], out[k], w, h);
	return NULL;
}

/* the English translation (v1.01): its title card waits for A, then the
 * Nintendo logo and the title, as in the Japanese game (M12-1, M12-11) */
static const LogoFor m12Logos[] = {
	{ 0x7B1FF152, "MOTHER 1+2 English v1.01", { .steps = { { 0, 200 }, { K_A, 4 }, { 0, 300 } }, .mask = &logoMaskM12 } },
};

/* ------------------------------------------- Final Fantasy I & II: Dawn of Souls
 *
 * docs/games/final-fantasy-1-2-dawn-of-souls.md. Two games on one cartridge,
 * each with its own memory, set up from a base the release keeps a pointer
 * to (FfRegion: the pointers, by release; tools/romxref.py):
 *   game1     (word) Final Fantasy's base while it runs, else 0
 *   game2     (word) Final Fantasy II's base while it runs, else 0
 *   FF_BATTLE 1 in a battle (either game) and on the cartridge's own menus,
 *             0 walking about and in the games' menus (every release)
 *   base + 0  Final Fantasy's map number (0 the world map, also on its own
 *             title and New Game screens; 0x38 Castle Cornelia 1F...: the
 *             numbers of the game's event list)
 *   base + FF2_WORLD  Final Fantasy II: the map's tile set, FF2_WORLD_SET on
 *             the world map (also with its map or START's menu open), 5 the
 *             Rebel Hideout, 6 towns, 8 Pandaemonium, 2 in a battle (all
 *             three releases)
 * START's menu and the world map screen are told by their windows' frames
 * (ffMenu1 / ffMenu2, ffMap); the hand cursor is a 16x16 sprite, at the
 * menu's command list or over the map's parchment (where the party's
 * marker is 8x8). */
typedef struct {
	const char* code;
	uint32_t game1, game2;
	/* Final Fantasy's characters: their names (Shift-JIS) from base +
	 * FF_NAMES, this long, then two bytes ending in the class; one record
	 * every this many bytes (FF-12) */
	int nameLen, stride;
	/* Final Fantasy's battle block (FF-13): where its own address is, and
	 * how far apart the characters' HP are */
	uint32_t blkSelf, blkStride;
	/* Final Fantasy II's party HP in a battle, past its base (FF-13) */
	uint32_t ff2BatHp;
} FfRegion;
static const FfRegion ffRegions[] = {
	{ "BFFE", 0x02000584, 0x0200099C, 12, 0x48, 0x7E8, 0x60, 0x7250 },
	{ "BFFP", 0x020004D0, 0x0200080C, 12, 0x48, 0x7E8, 0x60, 0x7274 },
	{ "BFFJ", 0x020004F8, 0x02000904, 8, 0x44, 0x7D8, 0x5C, 0x7240 },
};
#define FF_NAMES 0x7AC
/* Final Fantasy II's characters: their names (Shift-JIS, up to 12 bytes,
 * ended by a 0) from base + FF2_NAMES, one every FF2_STRIDE bytes (seen in
 * the USA release; assumed elsewhere) (FF-12) */
#define FF2_NAMES 0x12
#define FF2_STRIDE 0x80
#define FF2_MARK_TILE 0x87 /* the marks' step with a one-pixel black outline (FF-11) */
#define FF_BATTLE 0x02000000
#define FF_V_LOGO 0xF0000080 /* outside the games (FF-2), or the party defeated (FF-13) */
/* the party's HP in a battle (FF-13): Final Fantasy's in a block the game
 * allocates for the battle (found by its word at FfRegion.blkSelf holding
 * its own address), from FF1_BLK_HP, one every FfRegion.blkStride bytes;
 * Final Fantasy II's at its memory's base + FfRegion.ff2BatHp, one every
 * 0x1F8 bytes (seen in all three releases) */
#define FF1_BLK_HP 0x100
#define FF2_BAT_STRIDE 0x1F8
#define FF_V_MAP 0xF0000084 /* Final Fantasy's map number */
#define FF_MAP_W 128 /* the map screen's map, at its left, below the help window */
#define FF2_WORLD 0x1192 /* Final Fantasy II: the map's tile set (past its base) */
#define FF2_WORLD_SET 7 /* (the world map's) */
/* START's menu, faded in: its windows' frames (x, y, 0xRRGGBB) */
/* (Final Fantasy: the command window's lower frame, in every release, and
 * the party window's left edge) */
static const int ffMenu1[][3] = { { 185, 69, 0xFFFFFF }, { 185, 71, 0x212121 }, { 185, 72, 0xFFFFFF },
                                  { 185, 74, 0x212121 }, { 222, 71, 0x212121 }, { 222, 72, 0xFFFFFF },
                                  { 1, 80, 0xCECECE }, { 2, 80, 0x212121 } };
static const int ffMenu2[][3] = { { 200, 78, 0xCECECE }, { 200, 82, 0x212121 }, { 200, 110, 0xCECECE },
                                  { 200, 114, 0x212121 }, { 144, 90, 0xFFFFFF } };
/* the world map screen (either game): the frame right of the map, top to
 * bottom */
static const int ffMap[][3] = { { 128, 40, 0xFFFFFF }, { 129, 40, 0xCECECE }, { 130, 40, 0x212121 },
                                { 128, 80, 0xFFFFFF }, { 129, 80, 0xCECECE }, { 130, 80, 0x212121 },
                                { 128, 140, 0xFFFFFF }, { 129, 140, 0xCECECE }, { 130, 140, 0x212121 } };
/* the hand at the menu's command list */
static const SpriteRule ffMenuHand = { 136, -16, 200, 100, 0, 1023, -1, 0, 0, 1u << 1 };
/* Final Fantasy's Enlarged Map, over the whole screen: every sprite but the
 * 8x8 marks on the map (the party's, the vehicles'): the hands and button
 * icons (16x16: every shape but 8x8, bit 0), the command list's scroll
 * arrows (8x8, priority 0) */
static const SpriteRule ffEnlHide[] = { { -64, -64, 511, 255, 0, 1023, -1, 0, 0, 0xFFFEu },
                                        { -64, -64, 511, 255, 0, 1023, 0, 0, 0, 0 } };
/* the marker's place on the second screen: its middle at the screen's */
#define FF_ENL_X (GBA_W / 2 - 4)
#define FF_ENL_Y (GBA_H / 2 - 4)
#define FF_CMD_ROWS 72 /* START's menu: the command window's rows (FF-12) */
#define FF2_CMD_ROWS 80 /* (Final Fantasy II's) */
#define FF_PARTY_EVERY 4 /* on the world map, the party kept every 4th capture */
/* the party kept for battles (FF-12), and which party it is: the
 * composer's own (in the web player it runs apart from the game, so the
 * live side never looks at these) */
BIG_FILE(uint32_t, ffParty, GBA_W * GBA_H)
static bool ffPartyOk;
static uint32_t ffPartyId;
static int ffWorldCaptures;
/* the Final Fantasy II party whose map has opened (FF-11): the composer's */
static uint32_t ffMapParty;

static const FfRegion* ff_r(Emu* e) {
	for (size_t i = 0; i < COUNT(ffRegions); ++i) {
		if (!strncmp(e->gameCode, ffRegions[i].code, 4)) return &ffRegions[i];
	}
	return &ffRegions[0];
}

static bool ff_ram(uint32_t a) {
	return a >= 0x02000000 && a < 0x02040000;
}

/* 1: Final Fantasy, 2: Final Fantasy II, 0: neither (the cartridge's menus) */
static int ff_game(Emu* e) {
	const FfRegion* r = ff_r(e);
	if (ff_ram(emu_read32(e, r->game1))) return 1;
	if (ff_ram(emu_read32(e, r->game2))) return 2;
	return 0;
}

/* Final Fantasy's battle block (FF-13): kept from one look to the next,
 * looked for again when it no longer holds its own address. (The live
 * side's own: the composer never looks at it) */
static uint32_t ff1_block(Emu* e) {
	static uint32_t blk;
	const FfRegion* r = ff_r(e);
	if (blk && emu_read32(e, blk + r->blkSelf) == blk) return blk;
	blk = 0;
	for (uint32_t a = 0x02000000; a + r->blkSelf + 4 <= 0x02040000; a += 4) {
		if (emu_read32(e, a + r->blkSelf) != a) continue;
		bool ok = true;
		for (int c = 0; c < 4 && ok; ++c) ok = emu_read16(e, a + FF1_BLK_HP + 2 + c * r->blkStride) != 0; /* (max HP) */
		if (ok) return blk = a;
	}
	return 0;
}

/* the whole party down in a battle: every HP 0 (FF-13) */
static bool ff_defeated(Emu* e, int game) {
	if (emu_read8(e, FF_BATTLE) != 1) return false;
	uint32_t a, stride;
	if (game == 2) {
		uint32_t base = emu_read32(e, ff_r(e)->game2);
		a = base + ff_r(e)->ff2BatHp, stride = FF2_BAT_STRIDE;
	} else {
		if (!(a = ff1_block(e))) return false;
		a += FF1_BLK_HP, stride = ff_r(e)->blkStride;
	}
	for (int c = 0; c < 4; ++c) {
		if (emu_read16(e, a + c * stride)) return false;
	}
	return true;
}

static uint32_t ff_virt(Emu* e, uint32_t addr) {
	if (addr == FF_V_LOGO) {
		/* outside the games: the logo (FF-2); the party defeated: the
		 * logo (FF-13); other battles: captures, the composer shows the
		 * party kept (FF-8) */
		int g = ff_game(e);
		return !g || ff_defeated(e, g);
	}
	/* Final Fantasy's map number, Final Fantasy II's tile set (7 on the world map)
	 * (FF-5, FF-10) */
	if (addr == FF_V_MAP) {
		int g = ff_game(e);
		if (g == 1) return emu_read8(e, emu_read32(e, ff_r(e)->game1));
		if (g == 2) return emu_read8(e, emu_read32(e, ff_r(e)->game2) + FF2_WORLD);
		return 0xFF;
	}
	return 0;
}

static bool ff_is(uint32_t px, int rgb) {
	int d[3] = { (int) (px & 0xFF) - (rgb >> 16 & 0xFF), (int) (px >> 8 & 0xFF) - (rgb >> 8 & 0xFF),
	             (int) (px >> 16 & 0xFF) - (rgb & 0xFF) };
	for (int i = 0; i < 3; ++i) {
		if (d[i] > 16 || d[i] < -16) return false;
	}
	return true;
}

static bool ff_probes(Emu* s, const int (*p)[3], int n) {
	for (int i = 0; i < n; ++i) {
		if (!ff_is(emu_fb(s)[p[i][1] * GBA_W + p[i][0]], p[i][2])) return false;
	}
	return true;
}

static bool ff_map_up(Emu* s) {
	return ff_probes(s, ffMap, COUNT(ffMap));
}

/* START's menu up: its windows' frames where they are */
static bool ff_menu_up(Emu* s, int game) {
	return game == 2 ? ff_probes(s, ffMenu2, COUNT(ffMenu2)) : ff_probes(s, ffMenu1, COUNT(ffMenu1));
}

/* runs until the picture has been still for 3 looks 4 frames apart (at most
 * n frames); false if it never was */
static bool ff_settle(Emu* s, int n) {
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return false; /* (no memory for it: issue #140) */
	int still = 0;
	memset(last, 0, (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int f = 0; f < n && still < 3; f += 4) {
		aw_run(s, 0, 4);
		still = !memcmp(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H))) ? still + 1 : 0;
		memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	return still >= 3;
}

/* as ff_settle, looking only right of the map's parchment */
static bool ff_settle_right(Emu* s, int n) {
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return false; /* (no memory for it: issue #140) */
	int still = 0;
	memset(last, 0, (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int f = 0; f < n && still < 3; f += 4) {
		aw_run(s, 0, 4);
		bool same = true;
		for (int y = 0; y < GBA_H && same; ++y) same = !memcmp(&last[y * GBA_W + FF_MAP_W], &emu_fb(s)[y * GBA_W + FF_MAP_W], (GBA_W - FF_MAP_W) * 4);
		still = same ? still + 1 : 0;
		memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	return still >= 3;
}

/* a buffer for the composer's states */
static uint8_t* ff_tmp(Emu* s) {
	static uint8_t* tmp;
	static size_t tmpSize;
	size_t need = emu_state_size(s);
	if (need > tmpSize) {
		free(tmp);
		tmp = malloc(need);
		tmpSize = tmp ? need : 0;
	}
	return tmp;
}

/* the frame drawn again with only the given layers, then the state as it
 * was (the layers take effect as the display registers are written) */
static void ff_draw_layers(Emu* s, const uint8_t* tmp, unsigned layers, uint32_t* to) {
	emu_layers(s, layers);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	memcpy(to, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp);
}

/* a GBA-sized picture into a crop-sized one, black round it (every Final
 * Fantasy's pictures) */
static void views_put(uint32_t* out, int w, int h, const uint32_t* pic) {
	for (int y = 0; y < h; ++y) {
		for (int x = 0; x < w; ++x) out[y * w + x] = y < GBA_H && x < GBA_W ? pic[y * GBA_W + x] : 0xFF000000;
	}
}

/* START's menu brought up (from one of its screens, B first, as often as it
 * takes: FF-6) and settled, its hand hidden */
static const char* ff_open_menu(Emu* s, int game) {
	emu_hide_sprites(s, &ffMenuHand, 1);
	bool up = false;
	for (int tries = 0; tries < 3 && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
		}
		aw_run(s, K_START, 4);
		for (int f = 0; f < 90 && !up; f += 2) {
			aw_run(s, 0, 2);
			up = ff_menu_up(s, game);
		}
	}
	if (!up) return "the menu didn't open"; /* (FF-7) */
	if (!ff_settle(s, 120)) return "the menu didn't settle";
	if (!ff_menu_up(s, game)) return "the menu closed";
	if (emu_cancelled(s)) return "called off";
	return NULL;
}

/* which party Final Fantasy has: its characters' names and classes, which
 * a battle doesn't change (FF-12) */
static uint32_t ff_party_id(Emu* s, int game) {
	const FfRegion* r = ff_r(s);
	uint32_t h = 2166136261u ^ (uint32_t) game;
	if (game == 2) {
		uint32_t base = emu_read32(s, r->game2);
		for (int c = 0; c < 4; ++c) {
			for (int i = 0; i < 12; ++i) {
				uint8_t b = emu_read8(s, base + FF2_NAMES + c * FF2_STRIDE + i);
				h = (h ^ b) * 16777619u;
				if (!b) break;
			}
		}
		return h;
	}
	uint32_t base = emu_read32(s, r->game1);
	for (int c = 0; c < 4; ++c) {
		for (int i = 0; i < r->nameLen + 2; ++i) h = (h ^ emu_read8(s, base + FF_NAMES + c * r->stride + i)) * 16777619u;
	}
	return h;
}

/* the party kept for battles from START's menu, up: its top rows without
 * BG1 (the command window), the party window under it (FF-12) */
static bool ff_keep_party(Emu* s, int game) {
	BIG(uint32_t, keep, GBA_W * GBA_H);
	BIG(uint32_t, bg0, GBA_W * GBA_H);
	uint32_t* const ffParty = ffPartyGet();
	if (!keep || !bg0 || !ffParty) return false; /* (no memory for them: issue #140) */
	uint8_t* tmp = ff_tmp(s);
	if (!tmp || !emu_state_save(s, tmp)) return false;
	memcpy(keep, emu_fb(s), PICTURE_BYTES);
	ff_draw_layers(s, tmp, 0x11, bg0);
	memcpy(keep, bg0, (game == 2 ? FF2_CMD_ROWS : FF_CMD_ROWS) * GBA_W * sizeof(uint32_t));
	if (emu_cancelled(s)) return false;
	memcpy(ffParty, keep, PICTURE_BYTES);
	ffPartyId = ff_party_id(s, game);
	ffPartyOk = true;
	return true;
}

static bool ff_oam(Emu* s, int i, int* x, int* y, int* sz, int* prio) {
	uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000002 + i * 8);
	uint16_t a2 = emu_read16(s, 0x07000004 + i * 8);
	if ((a0 & 0x0300) == 0x0200) return false; /* (off) */
	*x = a1 & 0x1FF;
	*y = a0 & 0xFF;
	if (*x >= 256) *x -= 512;
	if (*y >= 160) *y -= 256;
	*sz = (a0 >> 14) * 4 + (a1 >> 14);
	*prio = a2 >> 10 & 3;
	return true;
}

/* the 8x8 mark (the party's, a vehicle's: not the scroll arrows, priority
 * 0) nearest (x, y), within r pixels; false if none */
static bool ff_mark_near(Emu* s, int x, int y, int r, int* mx, int* my) {
	int bestD = r * r + 1, sx, sy, sz, prio;
	for (int i = 0; i < 128; ++i) {
		if (!ff_oam(s, i, &sx, &sy, &sz, &prio) || sz != 0 || prio == 0) continue;
		int d = (sx - x) * (sx - x) + (sy - y) * (sy - y);
		if (d < bestD) bestD = d, *mx = sx, *my = sy;
	}
	return bestD <= r * r;
}

/* the party's mark on the Enlarged Map as it opens: the one the map's hand
 * cursor (16x16, priority 1; it opens on the party) points at, 15 pixels
 * right of the hand. (Scrolling moves the marks but not the hand, and the
 * game hands its sprites round as marks scroll in and out of view: the mark
 * is followed by where it is, not by the hand or a sprite slot.) */
static bool ff_party_mark(Emu* s, int game, int* mx, int* my) {
	int x, y, sz, prio;
	for (int i = 0; i < 128; ++i) {
		if (!ff_oam(s, i, &x, &y, &sz, &prio) || sz != 1) continue;
		/* (Final Fantasy: the map's hand at priority 1, the command list's
		 * at 0; Final Fantasy II draws both at 0: the one with a mark at
		 * its tip) */
		if (game == 1 && prio != 1) continue;
		if (ff_mark_near(s, x + 15, y + 1, 6, mx, my)) return true;
		if (game == 1) return false;
	}
	return false;
}

/* the tile the 8x8 mark at (x, y) shows (-1 if none there) */
static int ff_mark_tile(Emu* s, int x, int y) {
	int sx, sy, sz, prio;
	for (int i = 0; i < 128; ++i) {
		if (ff_oam(s, i, &sx, &sy, &sz, &prio) && sz == 0 && prio && sx == x && sy == y) return emu_read16(s, 0x07000004 + i * 8) & 0x3FF;
	}
	return -1;
}

/* the Enlarged Map up on the hidden copy (either game): BG2 reaches right
 * of the Full Map's parchment (the Full Map leaves it empty there) */
static bool ff_enlarged(Emu* s, int game, const uint8_t* tmp) {
	BIG(uint32_t, bg2, GBA_W * GBA_H);
	if (!bg2) return false; /* (no memory for it: issue #140) */
	ff_draw_layers(s, tmp, 0x04, bg2);
	int differ = 0;
	/* (Final Fantasy II's Full Map isn't on BG2 at all, and Japan's
	 * Enlarged Map stops at the command window's edge: any picture) */
	int x0 = game == 2 ? 0 : FF_MAP_W + 8;
	for (int y = 40; y < GBA_H; y += 8) {
		for (int x = x0; x < GBA_W; ++x) differ += bg2[y * GBA_W + x] != bg2[40 * GBA_W + GBA_W - 1];
	}
	return differ > 40;
}

/* where the game leaves BG2 empty under its windows (FF-11: Japan's
 * Final Fantasy II): columns gx.. and rows ..gy-1 one colour */
static void ff_gaps(const uint32_t* bg2, int* gx, int* gy) {
	uint32_t c = bg2[GBA_H / 2 * GBA_W + GBA_W - 1];
	*gx = GBA_W;
	while (*gx > GBA_W / 2) {
		bool same = true;
		for (int y = 0; y < GBA_H && same; ++y) same = bg2[y * GBA_W + *gx - 1] == c;
		if (!same) break;
		--*gx;
	}
	c = bg2[0];
	*gy = 0;
	while (*gy < 40) {
		bool same = true;
		for (int x = 0; x < *gx && same; ++x) same = bg2[*gy * GBA_W + x] == c;
		if (!same) break;
		++*gy;
	}
}

/* the map scrolled by (dx, dy) pixels (view right / down), the party's
 * mark followed from (*mx, *my) */
static void ff_scroll(Emu* s, int game, int dx, int dy, int* mx, int* my) {
	int step = game == 2 ? 2 : 1;
	while ((dx || dy) && !emu_cancelled(s)) {
		unsigned keys = 0;
		int ex = *mx, ey = *my;
		if (dx >= step) keys |= K_RIGHT, ex -= step, dx -= step;
		else if (dx <= -step) keys |= K_LEFT, ex += step, dx += step;
		else dx = 0;
		if (dy >= step) keys |= K_DOWN, ey -= step, dy -= step;
		else if (dy <= -step) keys |= K_UP, ey += step, dy += step;
		else dy = 0;
		if (!keys) break;
		aw_run(s, K_R | keys, 1);
		if (game == 2) aw_run(s, K_R, 1);
		if (!ff_mark_near(s, ex, ey, 3, mx, my)) *mx = ex, *my = ey;
	}
	aw_run(s, 0, 4);
	ff_mark_near(s, *mx, *my, 3, mx, my);
}

/* the map with its marks (BG2 and the marks alone): Final Fantasy's where
 * the party's is largest (it pulses); Final Fantasy II's at their step
 * with a one-pixel black outline (they blink: FF-11) */
static void ff_snap(Emu* s, int game, uint8_t* tmp, const uint32_t* bare, bool found, int mx, int my, uint32_t* pic) {
	emu_hide_sprites(s, ffEnlHide, 2);
	emu_layers(s, 0x14);
	emu_state_load(s, tmp);
	int best = -1;
	for (int k = 0; k < (game == 2 ? 40 : 24); ++k) {
		emu_frame(s, 0);
		int n = 0;
		if (game == 2) n = found && ff_mark_tile(s, mx, my) == FF2_MARK_TILE;
		else for (int i = 0; i < GBA_W * GBA_H; ++i) n += emu_fb(s)[i] != bare[i];
		if (n > best) {
			best = n;
			memcpy(pic, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
		}
		if (game == 2 && n) break;
	}
	emu_layers(s, 0x1F);
	emu_hide_sprites(s, NULL, 0);
	emu_state_load(s, tmp);
}

/* the world map: the Enlarged Map over the whole screen, the party's
 * marker in the middle (FF-4, FF-11); the map is up and settled */
static const char* ff_world(Emu* s, int game, uint32_t* out, int w, int h) {
	BIG(uint32_t, bare, GBA_W * GBA_H);
	BIG(uint32_t, pic, GBA_W * GBA_H);
	if (!bare || !pic) return "out of memory"; /* (no memory for it: issue #140) */
	uint8_t* tmp = ff_tmp(s);
	if (!tmp || !emu_state_save(s, tmp)) return "state save failed";
	/* the Enlarged Map (the game opens whichever was used last) */
	for (int tries = 0; tries < 2 && !ff_enlarged(s, game, tmp); ++tries) {
		if (tries) aw_run(s, K_UP, 4); /* (its command cursor elsewhere) */
		aw_run(s, K_A, 4);
		aw_run(s, 0, 30);
		if (!ff_settle_right(s, 120)) return "the map didn't settle";
		if (!emu_state_save(s, tmp)) return "state save failed";
	}
	if (!ff_enlarged(s, game, tmp)) return "no Enlarged Map";
	if (emu_cancelled(s)) return "called off";
	/* the marker to the middle, as a player scrolls it (R + pad) */
	int mx, my;
	bool found = ff_party_mark(s, game, &mx, &my);
	/* (Final Fantasy scrolls a pixel a frame; Final Fantasy II two, a
	 * frame after the press: it's let settle before each step) */
	int step = game == 2 ? 2 : 1;
	for (int f = 0; f < 240 && found; ++f) {
		unsigned keys = 0;
		int ex = mx, ey = my; /* (where it should be next) */
		if (mx < FF_ENL_X - step) keys |= K_LEFT, ex += step;
		if (mx > FF_ENL_X + step) keys |= K_RIGHT, ex -= step;
		if (my < FF_ENL_Y - step) keys |= K_UP, ey += step;
		if (my > FF_ENL_Y + step) keys |= K_DOWN, ey -= step;
		if (!keys) break;
		aw_run(s, K_R | keys, 1);
		if (game == 2) aw_run(s, K_R, 1);
		if (!ff_mark_near(s, ex, ey, 3, &mx, &my)) mx = ex, my = ey;
	}
	aw_run(s, 0, 4);
	if (emu_cancelled(s)) return "called off";
	if (!emu_state_save(s, tmp)) return "state save failed";
	/* BG2 alone, then with the marks */
	ff_draw_layers(s, tmp, 0x04, bare);
	ff_snap(s, game, tmp, bare, found, mx, my, pic);
	if (emu_cancelled(s)) return "called off";
	views_put(out, w, h, pic);
	/* where the game leaves BG2 empty under its windows (Japan's Final
	 * Fantasy II: right of x 128, above y 24), the map scrolled there and
	 * taken again, up to three times, each placed by how far the party's
	 * mark moved (FF-11) */
	int gx, gy;
	ff_gaps(bare, &gx, &gy);
	if (found && (gx < GBA_W || gy > 0)) {
		BIG(uint32_t, more, GBA_W * GBA_H);
		if (!more) return "out of memory"; /* (no memory for it: issue #140) */
		static bool done[GBA_W * GBA_H];
		for (int y = 0; y < GBA_H; ++y) {
			for (int x = 0; x < GBA_W; ++x) done[y * GBA_W + x] = x < gx && y >= gy;
		}
		int sx = gx < GBA_W ? (GBA_W - gx + 1) & ~1 : 0, sy = gy > 0 ? -((gy + 1) & ~1) : 0;
		const int at[3][2] = { { sx, 0 }, { sx, sy }, { 0, sy } };
		int cx = 0, cy = 0, kx = mx, ky = my;
		for (int k = 0; k < 3; ++k) {
			if ((!at[k][0] && !at[k][1]) || (k == 1 && (!sx || !sy))) continue;
			ff_scroll(s, game, at[k][0] - cx, at[k][1] - cy, &kx, &ky);
			cx = at[k][0], cy = at[k][1];
			if (emu_cancelled(s)) return "called off";
			if (!emu_state_save(s, tmp)) return "state save failed";
			ff_snap(s, game, tmp, bare, true, kx, ky, more);
			int ox = mx - kx, oy = my - ky; /* (how far the view moved) */
			for (int y = 0; y < GBA_H && y < h; ++y) {
				for (int x = 0; x < GBA_W && x < w; ++x) {
					int qx = x - ox, qy = y - oy;
					/* (not a scrolled picture's first 8 columns: a mark half off
					 * its edge is cut there; another picture has them) */
					if (done[y * GBA_W + x] || qx < (ox > 0 ? 8 : 0) || qx >= gx || qy < gy || qy >= GBA_H) continue;
					out[y * w + x] = more[qy * GBA_W + qx];
					done[y * GBA_W + x] = true;
				}
			}
		}
	}
	/* the party kept for battles, now and then (FF-12): the map closed,
	 * START's menu */
	if (!ffPartyOk || ffPartyId != ff_party_id(s, game) || ++ffWorldCaptures >= FF_PARTY_EVERY) {
		ffWorldCaptures = 0;
		aw_run(s, K_B, 4);
		aw_run(s, 0, 40);
		if (!ff_open_menu(s, game)) ff_keep_party(s, game);
	}
	return NULL;
}

/* HELD views (GEN-14): a game's picture is the map when it has one, and the
 * party screen it keeps for battles is the other view, handed over beside it
 * for the toggle (Final Fantasy I & II, V and VI) */
static bool ffMapShown;
static const char* ff_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	ffMapShown = false;
	const uint32_t* const ffParty = ffPartyGet();
	if (!ffParty) return "out of memory"; /* (issue #140) */
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int game = ff_game(s);
	if (!game) return "not in a game"; /* (FF-2) */
	if (emu_read8(s, FF_BATTLE) == 1) {
		/* the party kept, if it's this party (FF-8, FF-12); else the
		 * last picture */
		if (!ffPartyOk || ffPartyId != ff_party_id(s, game)) return "a battle: no picture of this party kept";
		views_put(out, w, h, ffParty);
		return NULL;
	}
	/* back to walking about from the menu or the map (FF-6) */
	for (int i = 0; i < 4; ++i) {
		bool map = ff_map_up(s);
		if (!map && !ff_menu_up(s, game)) break;
		aw_run(s, K_B, 4);
		aw_run(s, 0, 40);
	}
	if (emu_cancelled(s)) return "called off";

	/* the world map (FF-4, FF-11): hold B, then SELECT */
	if (ff_virt(s, FF_V_MAP) == (game == 1 ? 0u : (uint32_t) FF2_WORLD_SET)) {
		/* (a press mid-step can go unseen: tried again, up to three
		 * times) */
		bool map = false;
		for (int tries = 0; tries < 3 && !map; ++tries) {
			aw_run(s, K_B, 10);
			aw_run(s, K_B | K_SELECT, 6);
			for (int f = 0; f < 40 && !map; f += 2) {
				aw_run(s, 0, 2);
				map = ff_map_up(s);
			}
		}
		/* once the map has opened, the world map never shows the menu:
		 * the last picture stays instead (FF-4, FF-11). Final Fantasy II
		 * has no map early on: until it has opened for this party, the
		 * party screen (FF-11) */
		if (!map && (game == 1 || ffMapParty == ff_party_id(s, game))) return "the map didn't open";
		if (map) {
			if (game == 2) ffMapParty = ff_party_id(s, game);
			if (!ff_settle_right(s, 120)) return "the map didn't settle";
			if (emu_cancelled(s)) return "called off";
			{
				const char* werr = ff_world(s, game, out, w, h);
				ffMapShown = !werr;
				return werr;
			}
		}
		if (emu_cancelled(s)) return "called off";
	}

	/* START's menu (FF-5, FF-10) */
	const char* err = ff_open_menu(s, game);
	if (err) return err;
	/* the party screen, without the command window (FF-5, FF-10, FF-12) */
	if (!ff_keep_party(s, game)) return "called off";
	views_put(out, w, h, ffParty);
	return NULL;
}

static const char* ff_pages(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	*n = 1, *step = 1;
	const char* err = ff_compose(s, state, out[0], w, h);
	if (!err && ffMapShown && ffPartyOk) views_put(out[1], w, h, ffPartyGet()), *n = 2; /* (ffPartyOk: it's there) */
	return err;
}

/* ---------------------------------------------------------------- Final Fantasy IV Advance
 *
 * docs/games/final-fantasy-iv-advance.md. The overworld's map is the one
 * Sight opens, made on the hidden copy with Rosa put in the party (FF4-8,
 * ff4_map); elsewhere the second screen is START's menu as a party screen
 * (the party, the place, the play time and gil), taken on the hidden copy
 * without its command list (FF4-3); in a battle, scenes and conversations the last one stays
 * (FF4-4, FF4-5); the logo on the title (FF4-2). All three releases (BZ4E,
 * BZ4P, BZ4J in both revisions) draw the same windows in the same places.
 *   FF4_V_LOGO  1 while the title is up: the title is video mode 1, the
 *               game's other screens modes 0 and 2
 */
#define FF4_V_LOGO 0xF0000090
/* START's menu, faded in: the command window's lower frame and the party
 * window's right one (x, y, 0xRRGGBB); the Load Game screen has the same
 * windows, told apart by its title window's lower frame at ff4LoadFrame */
static const int ff4Menu[][3] = { { 200, 85, 0xFFFFFF }, { 200, 86, 0xCECECE }, { 200, 87, 0x212121 },
                                  { 200, 88, 0xFFFFFF }, { 200, 90, 0x212121 }, { 152, 40, 0xFFFFFF },
                                  { 153, 40, 0xCECECE }, { 154, 40, 0x212121 } };
static const int ff4LoadFrame[2] = { 225, 21 };
/* a battle: its bottom windows' frames */
static const int ff4Battle[][3] = { { 100, 112, 0xFFFFFF }, { 100, 113, 0xCECECE }, { 100, 114, 0x212121 },
                                    { 200, 112, 0xFFFFFF }, { 200, 113, 0xCECECE }, { 200, 114, 0x212121 } };
/* the hand at the menu's command list */
static const SpriteRule ff4MenuHand = { 136, -16, 200, 100, 0, 1023, -1, 0, 0, 0 };

static uint32_t ff4_virt(Emu* e, uint32_t addr) {
	if (addr == FF4_V_LOGO) return (emu_io16(e, 0) & 7) == 1; /* (FF4-2) */
	return 0;
}

static bool ff4_menu_up(Emu* s) {
	if (!ff_probes(s, ff4Menu, COUNT(ff4Menu))) return false;
	return !ff_is(emu_pixel(s, ff4LoadFrame[0], ff4LoadFrame[1]), 0xFFFFFF);
}

/* START's menu brought up on the hidden copy (B first, as often as it
 * takes to leave one of its screens, a dialogue: FF4-5) and settled, its
 * hand hidden */
static const char* ff4_open_menu(Emu* s) {
	emu_hide_sprites(s, &ff4MenuHand, 1);
	/* (already up, as in a state saved with the menu open: START would close it) */
	bool up = ff4_menu_up(s);
	for (int tries = 0; tries < 4 && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
		}
		aw_run(s, K_START, 4);
		for (int f = 0; f < 90 && !up; f += 2) {
			aw_run(s, 0, 2);
			up = ff4_menu_up(s);
		}
	}
	if (!up) return "the menu didn't open"; /* (FF4-5) */
	if (!ff_settle(s, 120)) return "the menu didn't settle";
	if (!ff4_menu_up(s)) return "the menu closed";
	if (emu_cancelled(s)) return "called off";
	return NULL;
}

/* Final Fantasy IV Advance in Europe: the language screen first (A:
 * English), then the health warning, both logos and the intro to skip with
 * START (FF4-1) */
static void ff4_eur(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 200 }, { K_A, 4 }, { 0, 146 }, { K_START, 4 }, { 0, 146 }, { K_START, 4 }, { 0, 146 },
	                                   { K_START, 4 }, { 0, 146 }, { K_START, 4 }, { 0, 400 } };
	SET_LOGO_STEPS(p, steps);
}

/* the "Switch Maps" screen Sight opens: its text window's lower frame at the
 * top left and the list window's left frame (x, y, 0xRRGGBB) */
static const int ff4MapUp[][3] = { { 128, 80, 0xFFFFFF }, { 129, 80, 0xCECECE }, { 130, 80, 0x212121 },
                                   { 60, 21, 0xFFFFFF }, { 60, 22, 0xCECECE }, { 60, 23, 0x212121 } };
/* its hand and its A / B prompts, right of the map (the map is 128 px wide) */
static const SpriteRule ff4MapUi = { 128, -16, 240, 160, 0, 1023, -1, 0, 0, 0 };
#define FF4_MAP_Y 27 /* the map's top row; it is 128 x 128 at x 0 */

/* the world map from Sight, on the hidden copy (FF4-8): Rosa first in the
 * party at level 99 with 800 MP (the party order table, and her record 0x12
 * after it: level +11, MP +4, maximum MP +6; the table's place depends on
 * the release), then START, Magic, Sight. Fills pic's 128 x 128 map at its
 * top left; NULL when the screen came up, else why not */
static const char* ff4_map(Emu* s, uint32_t* pic) {
	char region = (char) emu_read8(s, 0x080000AF);
	uint32_t table = region == 'E' ? 0x020069E6 : region == 'P' ? 0x02006066 : emu_read8(s, 0x080000BC) ? 0x0200634E : 0x020069F6;
	/* (the menu is up already: it reads the party when a character is picked) */
	emu_write8(s, table, 2);
	emu_write8(s, table + 0x12 + 0x48 * 2 + 11, 99);
	emu_write16(s, table + 0x12 + 0x48 * 2 + 4, 800);
	emu_write16(s, table + 0x12 + 0x48 * 2 + 6, 800);
	/* her white magic list in the order the game starts with (Cure, Hold,
	 * Scan, Slow, Sight), so that Sight is where the keys below land
	 * whatever order this save has it in: a save that never had Rosa set up
	 * (the hacked two-character one) lists the spells by number, with Sight
	 * near the end. The lists (24 bytes each, from table + 0x3DE) are set
	 * for every caster, as the one that is Rosa's isn't worked out */
	static const uint8_t sightFirst[5] = { 0x0E, 0x01, 0x0D, 0x07, 0x17 };
	for (int list = 0; list < 6; ++list) {
		for (int i = 0; i < 5; ++i) emu_write8(s, table + 0x3DE + 0x18 * list + i, sightFirst[i]);
	}
	emu_hide_sprites(s, &ff4MapUi, 1);
	static const struct { int key, wait; } path[] = { { K_DOWN, 16 }, { K_A, 26 }, { K_A, 26 }, { K_A, 26 }, { K_DOWN, 12 },
	                                                 { K_RIGHT, 12 }, { K_A, 26 }, { K_A, 0 } };
	for (size_t i = 0; i < COUNT(path); ++i) {
		aw_run(s, path[i].key, 8);
		if (path[i].wait) aw_run(s, 0, path[i].wait);
	}
	bool up = false;
	for (int f = 0; f < 150 && !up; f += 5) {
		aw_run(s, 0, 5);
		up = ff_probes(s, ff4MapUp, COUNT(ff4MapUp));
	}
	if (emu_cancelled(s)) return "called off";
	if (!up) return "no map"; /* Sight can't be cast here */
	aw_run(s, 0, 20);
	if (!ff_probes(s, ff4MapUp, COUNT(ff4MapUp))) return "the map closed";
	uint8_t* tmp = ff_tmp(s);
	if (!tmp || !emu_state_save(s, tmp)) return "called off";
	BIG(uint32_t, lay, GBA_W * GBA_H);
	if (!lay) return "out of memory"; /* (no memory for it: issue #140) */
	ff_draw_layers(s, tmp, 0x14, lay);
	if (emu_cancelled(s)) return "called off";
	for (int y = 0; y < 128; ++y) memcpy(&pic[y * 128], &lay[(y + FF4_MAP_Y) * GBA_W], 128 * sizeof(uint32_t));
	return NULL;
}

/* the party screen last taken: shown in a battle (FF4-4) */
BIG_FILE(uint32_t, ff4Party, GBA_W * GBA_H)
static bool ff4HaveParty;

/* the pictures (GEN-14, HELD views): the world map first when the overworld
 * gives it (FF4-8), the party screen (FF4-3) beside it for the toggle; else
 * the party screen alone */
static const char* ff4_compose(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	BIG(uint32_t, pic, GBA_W * GBA_H);
	uint32_t* const ff4Party = ff4PartyGet();
	if (!pic || !ff4Party) return "out of memory"; /* (no memory for them: issue #140) */
	*step = 1;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	/* a battle: the party from before it (FF4-4) */
	if (ff_probes(s, ff4Battle, COUNT(ff4Battle))) {
		if (!ff4HaveParty) return "a battle";
		views_put(out[0], w, h, ff4Party);
		*n = 1;
		return NULL;
	}
	const char* err = ff4_open_menu(s);
	if (err) return err;
	/* the party screen: the menu without the command list (BG1) (FF4-3),
	 * kept for the battles */
	uint8_t* tmp = ff_tmp(s);
	if (!tmp || !emu_state_save(s, tmp)) return "called off";
	ff_draw_layers(s, tmp, 0x11, pic);
	if (emu_cancelled(s)) return "called off";
	memcpy(ff4Party, pic, PICTURE_BYTES);
	ff4HaveParty = true;
	/* on the overworld, the map instead (FF4-8), from this same menu */
	static uint32_t map[128 * 128];
	if (!ff4_map(s, map)) {
		for (int y = 0; y < h; ++y) {
			for (int x = 0; x < w; ++x) {
				int mx = x - (w - 128) / 2, my = y - (h - 128) / 2;
				out[0][y * w + x] = mx >= 0 && mx < 128 && my >= 0 && my < 128 ? (map[my * 128 + mx] | 0xFF000000) : 0xFF000000;
			}
		}
		/* the party screen beside it, for the toggle */
		views_put(out[1], w, h, pic);
		*n = 2;
		return NULL;
	}
	if (emu_cancelled(s)) return "called off";
	views_put(out[0], w, h, pic);
	*n = 1;
	return NULL;
}

/* ---------------------------------------------------------------- Final Fantasy V Advance
 *
 * docs/games/final-fantasy-v-advance.md. The game has no map screen: the
 * second screen is the party screen, START's menu opened on the hidden copy
 * without its command windows (FV-3, FV-4), kept for battles (FV-6, FV-7),
 * the logo outside the game and after a game over (FV-2, FV-8). START's menu
 * draws every window on BG0; the command windows (the top right) are left
 * black in the picture. Words, in all three releases:
 *   FFV_LOADED  0x02000924: the first character's pointer, 0 until a game
 *               is loaded or started (title, Load Game screen)
 *   FFV_BATTLE  0x02000EC0: non-zero from a battle's first frame to the end
 *               of its results
 * Per release (FfvRegion): `screen`, what the game shows (5 walking about,
 * 7 START's menu, 0x0C the world map R opens, 0x0A a battle); the party's
 * records (character id, job at +8, +9, one every 0x64 bytes); the battle's
 * block of HP (HP, maximum HP, MP, maximum MP, 8 bytes a character); and
 * `room`, the place (a capture for each). */
typedef struct {
	const char* code;
	uint32_t party, hp, screen, room;
} FfvRegion;
static const FfvRegion ffvRegions[] = {
	{ "BZ5E", 0x0200DAB4, 0x0201E1A0, 0x020096E0, 0x0200E2AE },
	{ "BZ5P", 0x0200D868, 0x0201DF54, 0x02009464, 0x0200E062 },
	{ "BZ5J", 0x0200DAB4, 0x0201E1A0, 0x020096E0, 0x0200E2AE },
};
#define FFV_SCREEN_MAP 0x0C /* the byte at `screen`: 5 walking about, 7 START's menu, 0x0C the world map, 0x0A a battle */
#define FFV_LOADED 0x02000924
#define FFV_BATTLE 0x02000EC0
#define FFV_V_LOGO 0xF00000A0  /* outside the game (FV-2), or the party defeated (FV-8) */
#define FFV_V_MAP 0xF00000A4   /* the map (FV-3) */
#define FFV_V_BATTLE 0xF00000A8 /* a battle (FV-6) */
#define FFV_CMD_X 152 /* START's menu: the command windows' place, top right (FV-3) */
#define FFV_CMD_ROWS 88 /* (the rows above the location window) */
#define FFV_WIN_X0 152 /* the commands' place: its left column, and the right edge's (x 236..239) */
#define FFV_WIN_X1 239
/* START's menu, up: its windows' frames (x, y, 0xRRGGBB) */
static const int ffvMenu[][3] = { { 152, 10, 0xFFFFFF }, { 153, 10, 0xCECECE }, { 154, 10, 0x212121 },
                                  { 152, 50, 0xFFFFFF }, { 237, 10, 0xFFFFFF }, { 190, 85, 0xFFFFFF },
                                  { 190, 86, 0xCECECE }, { 152, 100, 0xFFFFFF }, { 237, 140, 0xFFFFFF },
                                  { 1, 80, 0xCECECE }, { 2, 80, 0x212121 } };
/* the hand cursor: tiles 900 and up */
static const SpriteRule ffvHand = { -16, -16, 255, 255, 900, 1023, -1, 0, 0, 0 };
BIG_FILE(uint32_t, ffvParty, GBA_W * GBA_H)
BIG_FILE(uint32_t, ffvMap, GBA_W * GBA_H)
static unsigned ffvTakes;
static bool ffvPartyOk;
static uint32_t ffvPartyId;

static const FfvRegion* ffv_r(Emu* e) {
	for (size_t i = 0; i < COUNT(ffvRegions); ++i) {
		if (!strncmp(e->gameCode, ffvRegions[i].code, 4)) return &ffvRegions[i];
	}
	return &ffvRegions[0];
}

/* the whole party down in a battle: every HP 0 (FV-8) */
static bool ffv_defeated(Emu* e) {
	if (!emu_read32(e, FFV_BATTLE)) return false;
	for (int c = 0; c < 4; ++c) {
		uint32_t a = ffv_r(e)->hp + c * 8;
		if (emu_read16(e, a) || !emu_read16(e, a + 2)) return false; /* (alive, or no character) */
	}
	return true;
}

static uint32_t ffv_virt(Emu* e, uint32_t addr) {
	if (addr == FFV_V_LOGO) return !emu_read32(e, FFV_LOADED) || ffv_defeated(e);
	if (addr == FFV_V_MAP) return emu_read16(e, ffv_r(e)->room);
	if (addr == FFV_V_BATTLE) return emu_read32(e, FFV_BATTLE) != 0;
	return 0;
}

static bool ffv_menu_up(Emu* s) {
	return ff_probes(s, ffvMenu, COUNT(ffvMenu));
}

/* which party: the characters' ids and jobs (FV-7) */
static uint32_t ffv_party_id(Emu* s) {
	uint32_t h = 2166136261u;
	for (int c = 0; c < 4; ++c) {
		uint32_t a = ffv_r(s)->party + c * 0x64 + 8;
		h = (h ^ emu_read8(s, a)) * 16777619u;
		h = (h ^ emu_read8(s, a + 1)) * 16777619u;
	}
	return h;
}

/* START's menu brought up (from one of its screens, B first, as often as it
 * takes: FV-4) and settled, its hand hidden */
static const char* ffv_open_menu(Emu* s) {
	emu_hide_sprites(s, &ffvHand, 1);
	bool up = false;
	for (int tries = 0; tries < 3 && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
		}
		aw_run(s, K_START, 4);
		for (int f = 0; f < 90 && !up; f += 2) {
			aw_run(s, 0, 2);
			up = ffv_menu_up(s);
		}
	}
	if (!up) return "the menu didn't open"; /* (FV-5) */
	if (!ff_settle(s, 120)) return "the menu didn't settle";
	if (!ffv_menu_up(s)) return "the menu closed";
	if (emu_cancelled(s)) return "called off";
	return NULL;
}

static uint8_t ffv_screen(Emu* s) { return emu_read8(s, ffv_r(s)->screen); }

/* the party screen out of START's menu, up: the commands' place isn't a
 * window of its own any more but the big party window going on (FV-10): its
 * top edge carried across from the left, its right edge straight down, and
 * the screen's own gradient inside (no frame between the party and the right) */
static void ffv_party_take(Emu* s) {
	uint32_t* const ffvParty = ffvPartyGet();
	if (!ffvParty) return; /* (no memory for it: issue #140) */
	for (int y = 0; y < GBA_H; ++y) {
		for (int x = 0; x < GBA_W; ++x) {
			uint32_t c = emu_fb(s)[y * GBA_W + x];
			if (x >= FFV_WIN_X0 && x <= FFV_WIN_X1 && y < FFV_CMD_ROWS) {
				bool corner = x > FFV_WIN_X1 - 4; /* the right edge: the game's own, straight down below its corner */
				if (y < 4) c = corner ? c : emu_fb(s)[y * GBA_W + FFV_WIN_X0 - 2];
				else c = corner ? emu_fb(s)[8 * GBA_W + x] : emu_fb(s)[y * GBA_W + 4];
			}
			ffvParty[y * GBA_W + x] = c | 0xFF000000;
		}
	}
	ffvPartyId = ffv_party_id(s);
	ffvPartyOk = true;
}

static bool ffvMapShown;
static const char* ffv_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	ffvMapShown = false;
	const uint32_t* const ffvParty = ffvPartyGet();
	uint32_t* const ffvMap = ffvMapGet();
	if (!ffvParty || !ffvMap) return "out of memory"; /* (issue #140) */
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (!emu_read32(s, FFV_LOADED)) return "not in a game"; /* (FV-2) */
	if (emu_read32(s, FFV_BATTLE)) {
		/* the party kept, if it's this party (FV-6, FV-7); else the last picture */
		if (!ffvPartyOk || ffvPartyId != ffv_party_id(s)) return "a battle: no picture of this party kept";
		views_put(out, w, h, ffvParty);
		return NULL;
	}
	/* back to walking about from the menu or the map (FV-4) */
	for (int i = 0; i < 4 && (ffv_menu_up(s) || ffv_screen(s) == FFV_SCREEN_MAP); ++i) {
		aw_run(s, K_B, 4);
		aw_run(s, 0, 40);
	}
	if (emu_cancelled(s)) return "called off";
	/* the world map, where R opens it (FV-3): the game's own picture of it */
	bool map = false;
	for (int tries = 0; tries < 2 && ffv_screen(s) != FFV_SCREEN_MAP; ++tries) {
		aw_run(s, 0, 30); /* (the menu or map just closed: the game takes a few frames to listen) */
		aw_run(s, K_R, 4);
		for (int f = 0; f < 60 && ffv_screen(s) != FFV_SCREEN_MAP; f += 2) aw_run(s, 0, 2);
	}
	if (ffv_screen(s) == FFV_SCREEN_MAP) {
		aw_run(s, 0, 90);
		if (ffv_screen(s) == FFV_SCREEN_MAP) {
			for (int i = 0; i < GBA_W * GBA_H; ++i) ffvMap[i] = emu_fb(s)[i] | 0xFF000000;
			map = true;
		}
		for (int i = 0; i < 3 && ffv_screen(s) == FFV_SCREEN_MAP; ++i) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
		}
	}
	if (emu_cancelled(s)) return "called off";
	/* the party screen: taken when it's what is shown, and for battles (FV-6)
	 * with the map: for a first capture, another party, and every fourth */
	if (!map || !ffvPartyOk || ffvPartyId != ffv_party_id(s) || ffvTakes % 4 == 0) {
		const char* err = ffv_open_menu(s);
		if (err) {
			if (!map) return err;
		} else {
			ffv_party_take(s);
		}
	}
	++ffvTakes;
	views_put(out, w, h, map ? ffvMap : ffvParty);
	ffvMapShown = map;
	return NULL;
}
static const char* ffv_pages(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	*n = 1, *step = 1;
	const char* err = ffv_compose(s, state, out[0], w, h);
	if (!err && ffvMapShown && ffvPartyOk) views_put(out[1], w, h, ffvPartyGet()), *n = 2; /* (HELD view: the party kept for battles) */
	return err;
}

/* ------------------------------------------------- Final Fantasy VI Advance
 *
 * docs/games/final-fantasy-vi-advance.md. The game keeps the SNES version's
 * memory layout in EWRAM (SNES WRAM address + 0x02000000), the same in all
 * three releases:
 *   0x1600  16 character records of 0x25 bytes: the character's number (0
 *           in the first record in a game), +2 the name (6 bytes), +8 the
 *           level, +9 HP, +0xB maximum HP (16 bits, the top two bits flags)
 *   0x1850  the party each character is in, by number (bits 0-2)
 *   0x82    the map's number (a halfword)
 *   0x02    a halfword: 0xFFFF outside battles, 0 in one
 *   0x3BF4  the party's HP in a battle, four halfwords, one a place; 0x3C1C
 *           their maximum HP (0: nobody there)
 * START's menu is told by the display registers' values it sets (DISPCNT
 * and the first three BG controls). */
#define FF6_ROSTER 0x02001600
#define FF6_REC 0x25
#define FF6_PARTY 0x02001850
#define FF6_MAP 0x02000082
#define FF6_BAT_HP 0x02003BF4
#define FF6_BAT_MAXHP 0x02003C1C
#define FF6_FLAGS 0x020011F6 /* bit 0: the corner minimap switched off (SELECT) */
#define FF6_V_LOGO 0xF0000090 /* outside the game (FF6-2) or the party defeated (FF6-9) */
#define FF6_V_BATTLE 0xF0000091 /* in a battle (FF6-7) */
/* the world map's minimap (FF6-10): sixteen 16x16 sprites, tiles 512 to 590
 * in palette 5, in a 64x64 square at 168, 92; the marker is tile 768 */
#define FF6_MM_X 168
#define FF6_MM_Y 92
#define FF6_MM_SIZE 64
#define FF6_MM_EVERY 4 /* on the world map, the party kept every 4th capture */
/* the command list's tiles on BG0 (FF6-4): columns and rows */
#define FF6_CMD_COL0 19
#define FF6_CMD_COL1 29
#define FF6_CMD_ROW1 9
static const SpriteRule ff6MenuHand = { 136, -16, 200, 100, 0, 1023, -1, 0, 0, 0 };
/* the minimap's sprites, off the game screen (FF6-11): the sixteen (16x16,
 * priority 3), and the marker (16x16, priority 0) */
#define FF6_HIDE_MINIMAP \
	{ FF6_MM_X, FF6_MM_Y, FF6_MM_X + 48, FF6_MM_Y + 48, 512, 591, 3, 1u << 5, 0, 1u << 1 }, \
	{ FF6_MM_X, FF6_MM_Y, FF6_MM_X + 48, FF6_MM_Y + 48, 768, 783, 0, 1u << 5, 0, 1u << 1 }
/* the party kept for battles (FF6-7), the composer's own */
BIG_FILE(uint32_t, ff6Party, GBA_W * GBA_H)
static bool ff6PartyOk;
static uint32_t ff6PartyId;
static int ff6WorldTakes;

/* in a game: the first character record is character 0, with a level
 * (0 before the title, 0xFF on it) */
static bool ff6_in_game(Emu* e) {
	return emu_read8(e, FF6_ROSTER) == 0 && emu_read8(e, FF6_ROSTER + 8) != 0;
}

/* in a battle: the display registers a battle sets (FF6-7). (The halfword at
 * 0x02000002 is 0 in battles, but stays 0 after the first one.) */
static bool ff6_battle(Emu* e) {
	return ff6_in_game(e) && emu_io16(e, 0x00) == 0x1600 && emu_io16(e, 0x08) == 0x560C &&
	       emu_io16(e, 0x0A) == 0x5408 && emu_io16(e, 0x0C) == 0x5A08;
}

/* the whole party down in a battle (FF6-9): every place that holds a
 * character at 0 HP */
static bool ff6_defeated(Emu* e) {
	if (!ff6_battle(e)) return false;
	bool any = false;
	for (int i = 0; i < 4; ++i) {
		if (!emu_read16(e, FF6_BAT_MAXHP + i * 2)) continue;
		any = true;
		if (emu_read16(e, FF6_BAT_HP + i * 2)) return false;
	}
	return any;
}

static uint32_t ff6_virt(Emu* e, uint32_t addr) {
	if (addr == FF6_V_LOGO) return !ff6_in_game(e) || ff6_defeated(e);
	if (addr == FF6_V_BATTLE) return ff6_battle(e);
	return 0;
}

/* START's menu up: the registers its screen sets */
static bool ff6_menu_up(Emu* s) {
	return emu_io16(s, 0x00) == 0x1540 && emu_io16(s, 0x08) == 0x0F49 && emu_io16(s, 0x0A) == 0x0E4E &&
	       emu_io16(s, 0x0C) == 0x0D43;
}

/* which party: the records' character numbers, names and parties, which a
 * battle doesn't change (FF6-7) */
static uint32_t ff6_party_id(Emu* s) {
	uint32_t h = 2166136261u;
	for (int c = 0; c < 16; ++c) {
		for (int i = 0; i < 8; ++i) h = (h ^ emu_read8(s, FF6_ROSTER + c * FF6_REC + i)) * 16777619u;
		h = (h ^ (emu_read8(s, FF6_PARTY + c) & 7)) * 16777619u;
	}
	return h;
}

/* the minimap's sprites all drawn (FF6-10) */
static bool ff6_minimap_up(Emu* s) {
	int n = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000002 + i * 8);
		uint16_t a2 = emu_read16(s, 0x07000004 + i * 8);
		if ((a0 & 0x0300) == 0x0200 || a2 >> 12 != 5 || (a2 & 0x3FF) < 512 || (a2 & 0x3FF) > 590) continue;
		int x = a1 & 0x1FF, y = a0 & 0xFF;
		if (x >= 256) x -= 512;
		if (y >= 160) y -= 256;
		if (x >= FF6_MM_X && x < FF6_MM_X + FF6_MM_SIZE && y >= FF6_MM_Y && y < FF6_MM_Y + FF6_MM_SIZE) ++n;
	}
	return n >= 16;
}

/* on the world maps (FF6-10) */
static bool ff6_world(Emu* s) {
	return emu_read16(s, FF6_MAP) <= 1;
}

/* the party kept for battles, taken on the hidden copy from the live state:
 * START's menu without its command list (FF6-4, FF6-7) */
static const char* ff6_party_take(Emu* s, const void* state) {
	uint32_t* const ff6Party = ff6PartyGet();
	if (!ff6Party) return "out of memory"; /* (issue #140) */
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	/* START's menu brought up; from one of its screens, B first, as often as
	 * it takes (FF6-5) */
	emu_hide_sprites(s, &ff6MenuHand, 1);
	bool up = ff6_menu_up(s);
	for (int tries = 0; tries < 6 && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
			if ((up = ff6_menu_up(s))) break;
		}
		aw_run(s, K_START, 4);
		for (int f = 0; f < 90 && !up; f += 2) {
			aw_run(s, 0, 2);
			up = ff6_menu_up(s);
		}
	}
	if (!up) return "the menu didn't open"; /* (FF6-6) */
	if (!ff_settle(s, 120)) return "the menu didn't settle";
	if (!ff6_menu_up(s)) return "the menu closed";
	if (emu_cancelled(s)) return "called off";
	/* the command list's tiles cleared on the hidden copy (FF6-4) */
	uint32_t map = 0x06000000 + ((emu_io16(s, 0x08) >> 8) & 31) * 0x800;
	for (int r = 0; r <= FF6_CMD_ROW1; ++r) {
		for (int c = FF6_CMD_COL0; c <= FF6_CMD_COL1; ++c) emu_write16(s, map + (r * 32 + c) * 2, 0);
	}
	emu_frame(s, 0);
	if (emu_cancelled(s)) return "called off";
	emu_fb_copy(s, ff6Party);
	ff6PartyId = ff6_party_id(s);
	ff6PartyOk = true;
	return NULL;
}

/* the world map's minimap, twice as big, in the middle of the second screen
 * on black (FF6-10): the game's sprites alone, with START's menu or a screen
 * closed first, and the corner minimap switched on if the player has it off */
static const char* ff6_minimap_take(Emu* s, const void* state, uint32_t* out, int w, int h) {
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x10); /* (sprites alone) */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	bool up = ff6_minimap_up(s);
	for (int tries = 0; tries < 6 && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
			if ((up = ff6_minimap_up(s))) break;
		}
		if (emu_read8(s, FF6_FLAGS) & 1) {
			aw_run(s, K_SELECT, 4);
			aw_run(s, 0, 20);
			up = ff6_minimap_up(s);
		}
		if (emu_cancelled(s)) return "called off";
	}
	if (!up) return "no minimap";
	aw_run(s, 0, 2);
	if (!ff6_minimap_up(s)) return "the minimap closed";
	if (emu_cancelled(s)) return "called off";
	int ox = (w - 2 * FF6_MM_SIZE) / 2, oy = (h - 2 * FF6_MM_SIZE) / 2;
	for (int y = 0; y < h; ++y) {
		for (int x = 0; x < w; ++x) {
			int sx = (x - ox) / 2 + FF6_MM_X, sy = (y - oy) / 2 + FF6_MM_Y;
			bool in = x >= ox && y >= oy && x < ox + 2 * FF6_MM_SIZE && y < oy + 2 * FF6_MM_SIZE;
			out[y * w + x] = in ? emu_fb(s)[sy * GBA_W + sx] : 0xFF000000;
		}
	}
	return NULL;
}

static bool ff6MapShown;
static const char* ff6_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	ff6MapShown = false;
	const uint32_t* const ff6Party = ff6PartyGet();
	if (!ff6Party) return "out of memory"; /* (issue #140) */
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (!ff6_in_game(s)) {
		ff6PartyOk = false;
		return "not in a game"; /* (FF6-2) */
	}
	if (ff6_battle(s)) {
		/* the party kept, if it's this party (FF6-7); else the last picture */
		if (!ff6PartyOk || ff6PartyId != ff6_party_id(s)) return "a battle: no picture of this party kept";
		views_put(out, w, h, ff6Party);
		return NULL;
	}
	if (ff6_world(s)) {
		/* the minimap (FF6-10), and now and then the party kept for
		 * battles (FF6-7); no minimap: the party screen */
		bool due = !ff6PartyOk || ff6PartyId != ff6_party_id(s) || ++ff6WorldTakes >= FF6_MM_EVERY;
		const char* err = ff6_minimap_take(s, state, out, w, h);
		if (!err) {
			if (due) {
				ff6WorldTakes = 0;
				ff6_party_take(s, state); /* (a failure keeps the one before) */
			}
			ff6MapShown = !emu_cancelled(s);
			return emu_cancelled(s) ? "called off" : NULL;
		}
		if (emu_cancelled(s)) return "called off";
	}
	const char* perr = ff6_party_take(s, state);
	if (perr) return perr;
	views_put(out, w, h, ff6Party);
	return NULL;
}
static const char* ff6_pages(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	*n = 1, *step = 1;
	const char* err = ff6_compose(s, state, out[0], w, h);
	if (!err && ff6MapShown && ff6PartyOk) views_put(out[1], w, h, ff6PartyGet()), *n = 2; /* (HELD view: the party kept for battles) */
	return err;
}

/* ---------------------------------------------------------------- Baldur's Gate: Dark Alliance
 *
 * docs/games/baldurs-gate-dark-alliance.md. The game has no map: GBA DS
 * makes one of each area (BGD-10, an exception), shown by bgd_live_view
 * at a quarter of its size around the hero, a red X where he is (BGD-11); the logo on the
 * title (BGD-5) and at GAME OVER (BGD-9). (Until Nov 13, 2026 START's
 * character tab instead, BGD-1 to BGD-4 and BGD-8, retired.) Both releases
 * use these addresses:
 *   BGD_DISPCNT the display: mode 0 in play (walking, fights, conversations,
 *               a save book: BG0-BG2 hold the area), 3 on the title, the
 *               language list, the class choice, the abilities screen and
 *               START's menu, 4 in black scenes and GAME OVER
 *   BGD_MENU    0x40 while START's menu is up: the title is mode 3 without it.
 *               (0x030077D8, 1 in a game started new, stays 0x14 all
 *               through one continued from a save)
 *   BGD_CONTROL 1 walking about (or in a conversation), 2 in a fight (or
 *               a scene in the world, or dying), 0 from START on, a
 *               black-screen scene, GAME OVER
 *   BGD_HP      health (0 from the hero's death on)
 *   BGD_HEROX/Y where the hero's feet are in the area (1/256 px): the follow
 *               routine keeps the camera 120 px left of and 100 px above
 *               them (his feet at 120, 100 on the game screen)
 *   BGD_CAMX/Y  the camera (words, pixels): the screen's top left in the area
 *   BGD_DX/DY   the camera's pending move (halves): each frame the game's
 *               scroll (0x086A1600) adds them to the camera, draws the 16-px
 *               strips of each layer newly shown (one a frame: 16 px a step
 *               at most) and clears them. The follow routine (0x08690E60)
 *               sets them from the hero, with the three stores in bgdFollow;
 *               another pushes the camera back toward him once he's off
 *               screen, after the scroll
 *   BGD_LEVEL   the area's header: per layer a rectangle in 16-px blocks at
 *               header + 2 + 4 * the half at header + 0x10 + 2 * layer. The
 *               camera goes from its top left to a pixel short of its size
 *               less the screen's (exactly there, the scroll stops for good)
 * A copy of the game (its own Emu, on its own thread; inline in exact runs
 * and where there are no threads) is given the live game's state once the
 * hero has been in a new area under his control for half a second, the
 * follow routine's stores blanked in it (its own copy of the ROM: mGBA
 * copies a core's ROM before its first write), and its camera moved over
 * the area a screen at a time (the hero's health kept as it was, so that
 * nothing kills him on the way); at each stop BG0-BG2 alone (floors and
 * walls, furniture and wall pieces in front, lamps, upper edges and raised
 * floors; no sprites) go into the area's picture where the camera is
 * (tools/scout/bgdpan.c, the experiment). */
#define BGD_DISPCNT 0x04000000
#define BGD_MENU 0x03004161
#define BGD_CONTROL 0x03002C02
#define BGD_HP 0x03000B54
#define BGD_HEROX 0x03001520   /* where his feet are (words, 1/256 px; the camera's target) */
#define BGD_HEROY 0x03001524
#define BGD_CAMX 0x030017D0
#define BGD_CAMY 0x030016B0
#define BGD_DX 0x03003538
#define BGD_DY 0x03002BF0
#define BGD_LEVEL 0x030035B4
#define BGD_V_LOGO 0xF0000090  /* not in a game (BGD-5), or GAME OVER (BGD-9) */
#define BGD_V_NEVER 0xF0000091 /* (no captures: the map is drawn live) */
#define BGD_SETTLE 30          /* frames under control in an area before it's mapped */
#define BGD_MAX 8192           /* the largest area mapped, each way (pixels) */
#define BGD_Z 4                /* the map's scale: a quarter (BGD-10) */
#define BGD_SLOT 0x0844E0CA    /* the empty quick slot: 16x16, 4 bpp (BGD-11) */
#define BGD_SLOT_PAL 0x0860900C /* its palette; the X is entry 2 */
static const uint32_t bgdFollow[] = { 0x08690FD2, 0x0869108A, 0x0869109C };

/* the title, the language list, the class choice, the abilities screen
 * (BGD-5): the display in mode 3 without START's menu */
static bool bgd_title(Emu* e) {
	return (emu_read16(e, BGD_DISPCNT) & 7) == 3 && emu_read8(e, BGD_MENU) != 0x40;
}

/* the game showing the area itself (BG0-BG2 hold it): mode 0 */
static bool bgd_area_shown(Emu* e) {
	return (emu_read16(e, BGD_DISPCNT) & 7) == 0;
}

static uint32_t bgd_virt(Emu* e, uint32_t addr) {
	if (addr == BGD_V_LOGO) {
		if (bgd_title(e)) return 1;
		/* GAME OVER: the screen gone black after the hero's fall */
		return emu_read16(e, BGD_HP) == 0 && emu_read8(e, BGD_CONTROL) == 0;
	}
	return 0;
}

/* the area: its header's address and its rectangle (pixels); false if none */
static bool bgd_level(Emu* e, uint32_t* hdr, int* x0, int* y0, int* x1, int* y1) {
	uint32_t h = emu_read32(e, BGD_LEVEL);
	if (h < 0x02000000 || h >= 0x0203FF00) return false;
	uint32_t r = h + 2 + 4 * emu_read16(e, h + 0x10);
	if (r < 0x02000000 || r >= 0x0203FFF8) return false;
	*hdr = h;
	*x0 = 16 * emu_read16(e, r), *y0 = 16 * emu_read16(e, r + 2);
	*x1 = 16 * emu_read16(e, r + 4), *y1 = 16 * emu_read16(e, r + 6);
	return *x1 - *x0 >= GBA_W && *y1 - *y0 >= GBA_H && *x1 - *x0 <= BGD_MAX && *y1 - *y0 <= BGD_MAX;
}

/* which area: its rectangle and its header's first bytes */
static uint32_t bgd_area_key(Emu* e) {
	uint32_t h;
	int x0, y0, x1, y1;
	if (!bgd_level(e, &h, &x0, &y0, &x1, &y1)) return 0;
	uint32_t k = 2166136261u ^ h;
	for (int i = 0; i < 0x20; i += 2) k = (k ^ emu_read16(e, h + i)) * 16777619u;
	return (k ^ (uint32_t) (x1 << 16 | y1)) | 1;
}

typedef struct {
	uint32_t key;
	bool done, failed;
	int x0, y0, w, h;         /* the area's top left (camera coordinates) and size */
	int ex0, ey0, ex1, ey1;   /* what's drawn on it: its edges (ex1 / ey1 past them) */
	int vw;                   /* done: px's rows' length (bgd_means) */
	uint32_t* px;             /* 0: nothing there; the picture while it's made, then bgd_means's pixels */
} BgdMap;
static BgdMap bgdMap;
static pthread_t bgdThread;
static WorkHandoff bgdWork;
static uint8_t* bgdJob;
static size_t bgdJobSize;
static char bgdRom[1024];
static Emu bgdEmu;
static bool bgdEmuOpen;

/* the copy's camera moved to x, y, a step at most each way a frame (the
 * hero's health kept at hp); false if it stops short */
static bool bgd_go(Emu* e, int x, int y, uint16_t hp) {
	int stuck = 0, lx = (int32_t) emu_read32(e, BGD_CAMX), ly = (int32_t) emu_read32(e, BGD_CAMY);
	for (int f = 0; f < 4000 && !work_stopping(&bgdWork); ++f) {
		int cx = (int32_t) emu_read32(e, BGD_CAMX), cy = (int32_t) emu_read32(e, BGD_CAMY);
		if (cx == x && cy == y) return true;
		if (cx != lx || cy != ly) stuck = 0;
		else if (++stuck > 30) return false;
		lx = cx, ly = cy;
		int dx = x - cx, dy = y - cy;
		dx = dx > 16 ? 16 : dx < -16 ? -16 : dx;
		dy = dy > 16 ? 16 : dy < -16 ? -16 : dy;
		/* (every frame: the push back toward the hero sets them after the scroll) */
		emu_write16(e, BGD_DX, (uint16_t) dx);
		emu_write16(e, BGD_DY, (uint16_t) dy);
		emu_write16(e, BGD_HP, hp);
		emu_frame_blind(e, 0);
	}
	return false;
}

/* where the view starts along one axis: around the hero (cam) within the area's edges, or an area no longer than it in its middle */
static int bgd_view_start(int e0, int e1, int cam, int span) {
	if (e1 - e0 <= span) return (e0 + e1) / 2 - span / 2;
	int v = cam - span / 2;
	return v < e0 ? e0 : v > e1 - span ? e1 - span : v;
}

/* The picture replaced by its 4x4 means as the view shows them, so a frame copies pixels instead of adding up 614,400 (22 ms on the
 * 3DS). An axis the area doesn't fill has the view's own, as the view never moves along it; the rest is made in the picture's memory. */
static bool bgd_means(BgdMap* m) {
	enum { Z = BGD_Z, SX = GBA_W * BGD_Z, SY = GBA_H * BGD_Z };
	bool fx = m->ex1 - m->ex0 <= SX, fy = m->ey1 - m->ey0 <= SY;
	int nx = fx ? GBA_W : m->ex1 - m->ex0 - (Z - 1), ny = fy ? GBA_H : m->ey1 - m->ey0 - (Z - 1);
	int x0 = fx ? bgd_view_start(m->ex0, m->ex1, 0, SX) : m->ex0, y0 = fy ? bgd_view_start(m->ey0, m->ey1, 0, SY) : m->ey0;
	int dx = fx ? Z : 1, dy = fy ? Z : 1, cols = dx * (nx - 1) + Z;
	/* (red and blue, then green, in 16 bits each so that 16 pixels' sums don't carry) */
	uint32_t* rb = calloc((size_t) cols * 2, 4);
	uint32_t* g = rb ? rb + cols : NULL;
	uint32_t* to = fx || fy ? malloc((size_t) nx * ny * 4) : m->px;
	if (!rb || !to) {
		free(rb);
		if (to != m->px) free(to);
		return false;
	}
	int c0 = x0 < 0 ? -x0 : 0, c1 = m->w - x0 < cols ? m->w - x0 : cols;
	for (int j = 0; j < ny; ++j) {
		memset(rb, 0, (size_t) cols * 8);
		for (int k = 0, y = y0 + dy * j; k < Z; ++k, ++y) {
			if (y < 0 || y >= m->h) continue;
			const uint32_t* row = m->px + (size_t) y * m->w + x0;
			for (int c = c0; c < c1; ++c) rb[c] += row[c] & 0x00FF00FF, g[c] += row[c] >> 8 & 0xFF;
		}
		/* (made in the picture's memory, a row of means lies behind the rows still to be read) */
		for (int i = 0; i < nx; ++i) {
			const uint32_t *r = rb + dx * i, *q = g + dx * i;
			uint32_t a = r[0] + r[1] + r[2] + r[3], b = q[0] + q[1] + q[2] + q[3];
			to[(size_t) j * nx + i] = 0xFF000000 | (a >> 4 & 0x00FF00FF) | (b >> 4) << 8;
		}
	}
	free(rb);
	if (to != m->px) free(m->px), m->px = to;
	m->vw = nx;
	return true;
}

static void* bgd_worker(void* arg) {
	(void) arg;
	Emu* e = &bgdEmu;
	BgdMap* m = &bgdMap;
	struct timespec t0;
	clock_gettime(CLOCK_MONOTONIC, &t0);
	const char* why = NULL;
	int stops = 0, missed = 0;
	void* st = NULL;
	if (!bgdEmuOpen) bgdEmuOpen = emu_open(e, bgdRom, NULL, false);
	if (!bgdEmuOpen && (why = "the ROM didn't open")) goto out;
	emu_layers(e, 0x1F);
	if (!emu_state_load(e, bgdJob) && (why = "the game's moment didn't load")) goto out;
	/* the camera held still: the follow routine's stores blanked (mov r8, r8) */
	for (size_t i = 0; i < COUNT(bgdFollow); ++i) emu_write16(e, bgdFollow[i], 0x46C0);
	uint16_t hp = emu_read16(e, BGD_HP);
	for (int i = 0; i < 2; ++i) emu_frame_blind(e, 0);
	int X1 = m->x0 + m->w - GBA_W - 1, Y1 = m->y0 + m->h - GBA_H - 1;
	st = malloc(emu_state_size(e));
	if (!st && (why = "out of memory")) goto out;
	/* a screen at a time, row by row, each row the other way */
	for (int y = m->y0, row = 0; !work_stopping(&bgdWork); y += GBA_H, ++row) {
		if (y > Y1) y = Y1;
		int n = (X1 - m->x0 + GBA_W - 1) / GBA_W + 1;
		for (int k = 0; k < n && !work_stopping(&bgdWork); ++k) {
			int x = m->x0 + (row & 1 ? n - 1 - k : k) * GBA_W;
			if (x > X1) x = X1;
			if (!bgd_go(e, x, y, hp)) {
				++missed;
				continue;
			}
			for (int i = 0; i < 2; ++i) emu_frame_blind(e, 0); /* (its last strips drawn) */
			int cx = (int32_t) emu_read32(e, BGD_CAMX), cy = (int32_t) emu_read32(e, BGD_CAMY);
			emu_state_save(e, st);
			emu_layers(e, 0x07);
			emu_state_load(e, st);
			emu_frame(e, 0);
			for (int r = 0; r < GBA_H; ++r) {
				int py = cy - m->y0 + r;
				if (py < 0 || py >= m->h) continue;
				for (int c = 0; c < GBA_W; ++c) {
					int qx = cx - m->x0 + c;
					if (qx >= 0 && qx < m->w) m->px[(size_t) py * m->w + qx] = emu_fb(e)[r * GBA_W + c] & 0xFFFFFF;
				}
			}
			emu_layers(e, 0x1F);
			emu_state_load(e, st);
			++stops;
		}
		if (y == Y1) break;
	}
	if (!stops && !work_stopping(&bgdWork) && (why = "the camera wouldn't move")) goto out;
	if (!work_stopping(&bgdWork)) {
		/* the area's edges: its last drawn pixels (the rest is black) */
		m->ex0 = m->w, m->ey0 = m->h, m->ex1 = m->ey1 = 0;
		for (int y = 0; y < m->h; ++y)
			for (int x = 0; x < m->w; ++x)
				if (m->px[(size_t) y * m->w + x]) {
					if (x < m->ex0) m->ex0 = x;
					if (x >= m->ex1) m->ex1 = x + 1;
					if (y < m->ey0) m->ey0 = y;
					if (y >= m->ey1) m->ey1 = y + 1;
				}
		if (m->ex1 <= m->ex0 && (why = "nothing drawn")) goto out;
		if (!bgd_means(m) && (why = "out of memory")) goto out;
		__atomic_store_n(&m->done, true, __ATOMIC_RELEASE); /* (the view reads px and vw once it sees this) */
		struct timespec t1;
		clock_gettime(CLOCK_MONOTONIC, &t1);
		fprintf(stderr, "Baldur's Gate: Dark Alliance: area mapped (%dx%d, %d screens%s, %ld ms)\n", m->w, m->h, stops,
		        missed ? ", some out of reach" : "", (long) ((t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000));
	}
out:
	free(st);
	if (why) {
		m->failed = true;
		__atomic_store_n(&m->done, true, __ATOMIC_RELEASE);
		fprintf(stderr, "Baldur's Gate: Dark Alliance: area not mapped: %s\n", why);
	}
	work_publish(&bgdWork, why ? WORK_FAILED : m->done ? WORK_READY : WORK_CANCELLED);
	return NULL;
}

/* The game's over: as MMBN's (profile_live_end). Kept, the copy held about 19 MiB of the heap and the ROM, and no
 * 32 MiB game could start after Baldur's Gate in the same run (2026-11-25). */
static void bgd_live_end(void) {
	work_stop(&bgdWork);
	if (bgdThread) pthread_join(bgdThread, NULL), bgdThread = 0;
	if (bgdEmuOpen) emu_close(&bgdEmu), bgdEmuOpen = false;
	free(bgdJob);
	bgdJob = NULL;
	bgdJobSize = 0;
	free(bgdMap.px);
	memset(&bgdMap, 0, sizeof(bgdMap));
	work_reset(&bgdWork);
}

/* the map dropped (called off first if it's still being made: false until it's stopped) */
static bool bgd_drop(void) {
	BgdMap* m = &bgdMap;
	if (work_busy(&bgdWork)) {
		work_stop(&bgdWork);
		return false;
	}
	if (bgdThread) pthread_join(bgdThread, NULL), bgdThread = 0;
	work_reset(&bgdWork);
	free(m->px);
	memset(m, 0, sizeof(*m));
	return true;
}

/* the marker (BGD-11): the empty quick slot's picture as the cartridge holds
 * it, its X (the entry-2 pixels joined to its middle) and the pixels of its
 * dark face touching the X; the rest transparent (0). Read once a game
 * (bgdXMade, reset by profiles_shutdown) */
static uint32_t bgdX[16 * 16];
static bool bgdXMade;
static const uint32_t* bgd_x(Emu* e) {
	uint32_t* x = bgdX;
	if (bgdXMade) return x;
	memset(bgdX, 0, sizeof(bgdX));
	uint8_t px[16 * 16];
	for (int t = 0; t < 4; ++t)
		for (int r = 0; r < 8; ++r)
			for (int c = 0; c < 8; ++c) {
				uint8_t b = emu_read8(e, BGD_SLOT + t * 32 + r * 4 + c / 2);
				px[((t >> 1) * 8 + r) * 16 + (t & 1) * 8 + c] = c & 1 ? b >> 4 : b & 15;
			}
	/* the X alone: the entry-2 pixels joined to its middle (the cartridge's
	 * last byte, a transparent corner on screen, holds an entry 2 too) */
	bool isx[16 * 16] = { false };
	int stack[16 * 16], n = 0;
	if (px[7 * 16 + 7] == 2) isx[7 * 16 + 7] = true, stack[n++] = 7 * 16 + 7;
	while (n) {
		int i = stack[--n], r = i / 16, c = i % 16;
		for (int dy = -1; dy <= 1; ++dy)
			for (int dx = -1; dx <= 1; ++dx) {
				int y = r + dy, x = c + dx;
				if (y >= 0 && y < 16 && x >= 0 && x < 16 && px[y * 16 + x] == 2 && !isx[y * 16 + x]) isx[y * 16 + x] = true, stack[n++] = y * 16 + x;
			}
	}
	for (int i = 0; i < 16 * 16; ++i) {
		int r = i / 16, c = i % 16;
		bool keep = isx[i];
		for (int dy = -1; dy <= 1 && !keep && px[i]; ++dy)
			for (int dx = -1; dx <= 1; ++dx)
				if (r + dy >= 0 && r + dy < 16 && c + dx >= 0 && c + dx < 16 && isx[(r + dy) * 16 + c + dx]) keep = true;
		if (!keep) continue;
		uint16_t v = emu_read16(e, BGD_SLOT_PAL + 2 * px[i]);
		uint32_t R = v & 31, G = (v >> 5) & 31, B = (v >> 10) & 31;
		x[i] = 0xFF000000 | (B << 3 | B >> 2) << 16 | (G << 3 | G >> 2) << 8 | (R << 3 | R >> 2);
	}
	bgdXMade = true;
	return x;
}

/* the area the game shows and for how many frames (a new area is mapped
 * after half a second of it): the frame thread's, reset by profiles_shutdown */
static uint32_t bgdSettledKey;
static int bgdSettledFor;
/* the view from left, top, out of bgd_means's pixels (every fourth along an axis the area fills) */
static void bgd_view(const BgdMap* m, int left, int top, uint32_t* out) {
	enum { Z = BGD_Z };
	bool fx = m->ex1 - m->ex0 <= GBA_W * Z, fy = m->ey1 - m->ey0 <= GBA_H * Z;
	for (int oy = 0; oy < GBA_H; ++oy) {
		const uint32_t* row = m->px + (size_t) (fy ? oy : top - m->ey0 + oy * Z) * m->vw;
		if (fx) {
			memcpy(out + oy * GBA_W, row, GBA_W * 4);
			continue;
		}
		row += left - m->ex0;
		for (int ox = 0; ox < GBA_W; ++ox) out[oy * GBA_W + ox] = row[ox * Z];
	}
}

/* the map around his feet (camx, camy) at a quarter of its size, a red X (x, BGD-11) at the game's size where he is */
static void bgd_compose(const BgdMap* m, int camx, int camy, const uint32_t* x, uint32_t* out) {
	enum { Z = BGD_Z };
	int left = bgd_view_start(m->ex0, m->ex1, camx, GBA_W * Z), top = bgd_view_start(m->ey0, m->ey1, camy, GBA_H * Z);
	bgd_view(m, left, top, out);
	int hx = (camx - left) / Z - 8, hy = (camy - top) / Z - 8;
	for (int r = 0; r < 16; ++r) {
		if (hy + r < 0 || hy + r >= GBA_H) continue;
		for (int c = 0; c < 16; ++c)
			if (x[r * 16 + c] && hx + c >= 0 && hx + c < GBA_W) out[(hy + r) * GBA_W + hx + c] = x[r * 16 + c];
	}
}

/* the area's map, at a quarter of its size around the hero, a red X where he
 * is (BGD-10, BGD-11); a new area's map made beside the game */
static const uint32_t* bgd_live_view(Emu* live, const char* rom) {
	BIG(uint32_t, out, GBA_W * GBA_H);
	if (!out) return NULL; /* (no memory for it: issue #140) */
	BgdMap* m = &bgdMap;
	/* the title (BGD-5; the map kept for when its area comes back), GAME
	 * OVER (BGD-9): the logo */
	if (bgd_virt(live, BGD_V_LOGO)) return NULL;
	/* a new area is mapped once the game has shown it for half a second,
	 * from a moment it shows it (in START's menu, BG0-BG2 hold the menu's
	 * pictures; a conversation's words are sprites) */
	uint32_t key = bgd_area_key(live);
	bool shown = bgd_area_shown(live);
	if (key != bgdSettledKey) bgdSettledKey = key, bgdSettledFor = 0;
	else if (shown) ++bgdSettledFor;
	bool busy = work_busy(&bgdWork);
	if ((m->px || busy) && m->key != key && key) {
		if (!bgd_drop()) return NULL;
	}
	if (!m->px) {
		if (!key || bgdSettledFor < BGD_SETTLE || !shown || busy) return NULL;
		if (bgdThread) pthread_join(bgdThread, NULL), bgdThread = 0;
		work_reset(&bgdWork);
		uint32_t h;
		int x0, y0, x1, y1;
		if (!bgd_level(live, &h, &x0, &y0, &x1, &y1)) return NULL;
		m->key = key;
		m->x0 = x0, m->y0 = y0, m->w = x1 - x0, m->h = y1 - y0;
		if (!(m->px = calloc((size_t) m->w * m->h, 4))) {
			memset(m, 0, sizeof(*m));
			return NULL;
		}
		size_t sz = emu_state_size(live);
		if (sz > bgdJobSize) free(bgdJob), bgdJob = malloc(sz), bgdJobSize = bgdJob ? sz : 0;
		if (!bgdJob || !emu_state_save(live, bgdJob)) {
			free(m->px);
			memset(m, 0, sizeof(*m));
			return NULL;
		}
		snprintf(bgdRom, sizeof(bgdRom), "%s", rom);
		work_begin(&bgdWork);
		/* in exact runs (the tests), and with no threads, made here */
		if (emu_sync_work() || pthread_create(&bgdThread, NULL, bgd_worker, NULL)) bgdThread = 0, bgd_worker(NULL);
	}
	/* (the logo meanwhile; the map's pixels and flags read once published) */
	if (work_busy(&bgdWork) || m->failed || !m->done) return NULL;
	/* a quarter of the size: each pixel the mean of 4x4 of the picture's,
	 * centred on his feet, kept within the area's edges; an area smaller
	 * than the screen in its middle */
	enum { Z = BGD_Z };
	int camx = (int32_t) emu_read32(live, BGD_HEROX) / 256 - m->x0, camy = (int32_t) emu_read32(live, BGD_HEROY) / 256 - m->y0;
	bgd_compose(m, camx, camy, bgd_x(live), out);
	return out;
}

/* ---------------------------------------------- James Bond 007: Everything or Nothing
 *
 * docs/games/007-everything-or-nothing.md. The game's screen (EON_SCREEN; Japan's IWRAM 0x30 lower, EON_J): 0x05
 * playing, 0x06 START's menu, 0x07 a conversation or prompt, 0x11 Objectives
 * (and Mission Complete!, Briefing), 0x1A Inventory, 0x1D Controls, 0x0E
 * Options (the main menu's too), 0x17 Mission Failed, 0x19 the mission's card,
 * 0x1C a film, 0x10 the world map, 0x12 Q-Lab, 0x0B / 0x0C the main menu; bit 7
 * while it fades in. A mission's level is loaded while EON_LEVEL (a pointer)
 * isn't 0; EON_WHO says who plays: 2 the player (play, START's menu), 0 the
 * game (conversations, prompts, a mission's end), 1 nobody (outside). */
#define EON_SCREEN 0x03005360u
#define EON_CURSOR 0x03003918u /* START's menu: 0 Continue, 1 Inventory, 2 Objectives... */
#define EON_LEVEL 0x03003498u
#define EON_WHO 0x0300334Au
#define EON_DRIVE 0x030037F8u /* a driving mission's data (a pointer), from its choice to its end */
#define EON_J(e) ((e)->gameCode[3] == 'J' ? 0x30u : 0u)
#define EON_PLAY 0x05
#define EON_PAUSE 0x06
#define EON_OBJ 0x11
#define EON_V_PLAY 0xF00000E0u    /* playing, faded in: the page can be taken (EON-6) */
#define EON_V_HUD 0xF00000E1u     /* playing (fading in too), talking: the HUD split (EON-2, EON-3, EON-4) */
#define EON_V_KEEP 0xF00000E2u    /* START's menu and its pages: the HUD kept (EON-5) */
#define EON_V_TALK 0xF00000E5u    /* a conversation, a prompt: the HUD held as it was (EON-4) */
#define EON_V_OUT 0xF00000E3u     /* between missions: the logo, the page forgotten (EON-7) */
#define EON_V_IDLE 0xF00000E4u    /* a level loaded, but not played, paused or talking: the logo (EON-7) */
/* the page's frame, top edge to bottom edge (its black lines: 31-32, 151-152), where the game draws it (EON-2) */
#define EON_PAGE_Y0 31
#define EON_PAGE_Y1 152

static int eon_screen(Emu* e) {
	return emu_read8(e, EON_SCREEN - EON_J(e));
}

static bool eon_loaded(Emu* e) {
	return emu_read32(e, EON_LEVEL - EON_J(e)) != 0;
}

enum { EON_C_OUT, EON_C_IDLE, EON_C_PLAY, EON_C_PAUSED, EON_C_TALK };
/* What the game shows, from its screen value (bit 7 off), who plays, and
 * whether a mission's data is loaded (the level, on foot; the vehicle data,
 * driving); every value seen is listed, anything else is idle: the logo
 * (EON-7) */
static int eon_class(int s7, int who, bool loaded) {
	switch (s7) {
	case 0x0B: case 0x0C:                      /* the main menu, a file's slots */
	case 0x0D:                                 /* Load Game's slots */
	case 0x10:                                 /* the world map */
	case 0x12:                                 /* Q-Lab */
	case 0x19:                                 /* a mission's card */
		return EON_C_OUT;                      /* between missions (EON-7) */
	}
	if (!loaded) return EON_C_OUT;
	switch (s7) {
	case EON_PLAY: return EON_C_PLAY;          /* on foot or driving (EON-2, EON-3; who 0 as a level starts, 1 driving) */
	case 0x07: return EON_C_TALK;              /* a conversation, a prompt, Objective Complete (EON-4) */
	case EON_PAUSE:                            /* START's menu, the Quit question */
	case 0x1A:                                 /* Inventory */
		return EON_C_PAUSED;                   /* (driving: who still 1 for its first 30 frames) */
	case EON_OBJ:                              /* Objectives; Mission Complete!, Briefing (who 0, 1) */
	case 0x1D:                                 /* Controls (the main menu's: who 1) */
	case 0x0E:                                 /* Options (EON-5; the main menu's: who 1) */
		return who == 2 ? EON_C_PAUSED : EON_C_OUT;
	}
	/* 0x17 Mission Failed, 0x1C a film (EON-7) */
	return EON_C_IDLE;
}

static uint32_t eon_virt(Emu* e, uint32_t addr) {
	int sc = eon_screen(e), who = emu_read8(e, EON_WHO - EON_J(e));
	bool fading = (sc & 0x80) != 0;
	bool loaded = eon_loaded(e) || emu_read32(e, EON_DRIVE - EON_J(e)) != 0;
	int cls = eon_class(sc & 0x7F, who, loaded);
	switch (addr) {
	case EON_V_PLAY: return cls == EON_C_PLAY && !fading && who != 0;
	case EON_V_HUD: return cls == EON_C_PLAY || cls == EON_C_TALK;
	case EON_V_TALK: return cls == EON_C_TALK;
	case EON_V_KEEP: return cls == EON_C_PAUSED;
	case EON_V_OUT: return cls == EON_C_OUT;
	case EON_V_IDLE: return cls == EON_C_IDLE;
	}
	return 0;
}

/* The Objectives page (EON-2, EON-6): START on the hidden copy, the cursor
 * moved to Objectives by reading it (the menu takes no input while it fades
 * in), A, and the page once its screen value is set and two frames in a row
 * are the same (it fades in after); its frame's rows on black. Checked
 * (GEN-3): the frame's black edges at its top and bottom, the grid between. */
static const char* eon_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "wrong size";
	if (!emu_state_load(s, state)) return "state load failed";
	uint32_t scr = EON_SCREEN - EON_J(s), cur = EON_CURSOR - EON_J(s);
	emu_frame(s, 0);
	if (eon_virt(s, EON_V_PLAY) != 1) return "not playing";
	/* START, again if the game let it pass (it takes none for a moment
	 * after a prompt, or while Bond acts), until the menu starts to open;
	 * a prompt coming up instead is no page */
	int f = 0;
	for (int t = 0; t < 4 && (emu_read8(s, scr) & 0x7F) != EON_PAUSE && !emu_cancelled(s); ++t) {
		aw_run(s, K_START, 4);
		for (f = 0; f < 20 && (emu_read8(s, scr) & 0x7F) != EON_PAUSE && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
		if ((emu_read8(s, scr) & 0x7F) == 0x07) return "a prompt came up";
	}
	for (f = 0; f < 90 && emu_read8(s, scr) != EON_PAUSE && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (emu_read8(s, scr) != EON_PAUSE) return "START didn't pause";
	for (f = 0; f < 40 && emu_read8(s, cur) != 2 && !emu_cancelled(s); ++f) {
		aw_run(s, emu_read8(s, cur) < 2 ? K_DOWN : K_UP, 4);
		aw_run(s, 0, 4);
	}
	if (emu_read8(s, cur) != 2 || emu_read8(s, scr) != EON_PAUSE) return "cursor not on Objectives";
	aw_run(s, K_A, 4);
	for (f = 0; f < 90 && emu_read8(s, scr) != EON_OBJ && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (emu_read8(s, scr) != EON_OBJ) return "Objectives didn't open";
	/* its fade in: the brightness (BLDCNT 0x00FF, darkening every layer)
	 * steps BLDY down from 16 once the screen is set; taken at 0, a frame
	 * after (the frame drawn with it) */
	for (f = 0; f < 60 && (emu_io16(s, 0x54) & 0x1F) && !emu_cancelled(s); ++f) emu_frame(s, 0);
	if (emu_io16(s, 0x54) & 0x1F) return "page still fading";
	emu_frame(s, 0);
	if (emu_read8(s, scr) != EON_OBJ) return "page closed";
	const uint32_t* fb = emu_fb(s);
#define EON_BLACK(x, y) ((fb[(y) * GBA_W + (x)] & 0xFFFFFF) == 0)
	for (int i = 0; i < 3; ++i) {
		int x = i == 0 ? 3 : i == 1 ? 120 : 236;
		if (!EON_BLACK(x, EON_PAGE_Y0) || !EON_BLACK(x, EON_PAGE_Y0 + 1) || !EON_BLACK(x, EON_PAGE_Y1 - 1) ||
		    !EON_BLACK(x, EON_PAGE_Y1) || EON_BLACK(x, EON_PAGE_Y0 + 2) || EON_BLACK(x, EON_PAGE_Y1 + 1))
			return "no page frame";
	}
#undef EON_BLACK
	/* the list inside the frame (rows 33-150), and the page's own grid
	 * carried on over the rest of the screen, behind the HUD and below
	 * (EON-2, the owner's request): the grid is BG2 alone (the heading, the
	 * list and its boxes are sprites), so a frame drawn with BG2 alone gives
	 * it without the text; its first row of 8 x 8 squares inside the frame
	 * repeated upwards and its last downwards keeps the lines in step and
	 * the shading going from each edge */
	int in0 = EON_PAGE_Y0 + 2, in1 = EON_PAGE_Y1 - 2;
	for (int y = in0; y <= in1; ++y)
		for (int x = 0; x < GBA_W; ++x) out[y * GBA_W + x] = fb[y * GBA_W + x] | 0xFF000000;
	size_t n = emu_state_size(s);
	void* tmp = malloc(n);
	if (!tmp || !emu_state_save(s, tmp)) {
		free(tmp);
		return "state save failed";
	}
	emu_layers(s, 0x04);
	emu_state_load(s, tmp);
	emu_frame(s, 0);
	const uint32_t* grid = emu_fb(s);
	for (int y = 0; y < GBA_H; ++y) {
		if (y >= in0 && y <= in1) continue;
		int src = y < in0 ? in0 + ((y - in0) % 8 + 8) % 8 : in1 - ((in1 - y) % 8 + 8) % 8;
		for (int x = 0; x < GBA_W; ++x) out[y * GBA_W + x] = grid[src * GBA_W + x] | 0xFF000000;
	}
	emu_layers(s, 0x1F);
	emu_state_load(s, tmp); /* every layer back on */
	free(tmp);
	return NULL;
}

/* ---------------------------------------------------------- Mario vs. Donkey Kong
 *
 * The game's state (decomp camthesaxman/mariovsdk,
 * gMainState; Europe's 0x40 lower: mvdk_eur): 0x0D a level (its opening pan
 * too), 0x0E a life lost, 0x0F the mute after, 0x10 paused, 0x11 a help
 * screen, 0x21 the level viewer (MVDK-2 to MVDK-7) */
#define MVDK_STATE 0x030009C0u
#define MVDK_PLAY 0x0D
#define MVDK_PAUSE 0x10
#define MVDK_HELP 0x11
#define MVDK_VIEWER 0x21
/* the HUD's sprite shapes: all but 32x32 (shape 0 size 2) and 8x32 (shape
 * 2 size 1) */
#define MVDK_HUD_SHAPES (0xFFFu & ~(1u << 2 | 1u << 9))
/* the HUD along the second screen's top, from row MVDK_HUD_TOP (the
 * game's from row 3); the pause box closed up (MVDK-9: its frame and LEVEL
 * and HI SCORE lines, 26 rows, and its bottom edge, 5) in the middle */
#define MVDK_HUD_TOP 6
#define MVDK_BOX_ROWS 31
#define MVDK_BOX_TOP ((GBA_H - MVDK_BOX_ROWS) / 2)
#define MVDK_LEVEL 0x0300010Cu /* the world, the level's kind, Plus (every release) */
#define MVDK_V_PLAY 0xF0000080u  /* a level played with its HUD up (mvdk_hud_up), not paused (the box can be taken) */
#define MVDK_V_LOGO 0xF0000081u  /* no level shown: the logo, the box forgotten */
#define MVDK_V_LEVEL 0xF0000082u /* the level (MVDK_LEVEL's word) */

/* the state's address in this release (Europe's 0x40 lower) */
static uint32_t mvdk_state(Emu* e) {
	return e->gameCode[3] == 'P' ? MVDK_STATE - 0x40 : MVDK_STATE;
}

/* the game's own "playing" flag: 0 through a level's opening pan and
 * HERE WE GO, TIME'S UP and a life lost, 1 from the frame the HUD appears
 * (and straight on as a help box closes, where the HUD's sprites come back
 * a few frames after the state does) */
static bool mvdk_hud_up(Emu* e) {
	char r = e->gameCode[3];
	return emu_read8(e, r == 'P' ? 0x030009ACu : r == 'J' ? 0x030009ECu : 0x030009E8u) != 0;
}

static uint32_t mvdk_virt(Emu* e, uint32_t addr) {
	int st = emu_read8(e, mvdk_state(e));
	if (addr == MVDK_V_LEVEL) return emu_read32(e, MVDK_LEVEL);
	bool shown = ((st == MVDK_PLAY || st == MVDK_PAUSE || st == MVDK_VIEWER) && mvdk_hud_up(e)) ||
	             (st > MVDK_PLAY && st <= MVDK_HELP && st != MVDK_PAUSE); /* (a life lost, a help screen: kept) */
	if (addr == MVDK_V_PLAY) return st == MVDK_PLAY && mvdk_hud_up(e);
	if (addr == MVDK_V_LOGO) return !shown;
	return 0;
}

static bool mvdk_rgb(uint32_t c, uint32_t rgb) {
	/* (framebuffer ABGR: R in the low byte) */
	return (c & 0xFF) == (rgb >> 16 & 0xFF) && (c >> 8 & 0xFF) == (rgb >> 8 & 0xFF) && (c >> 16 & 0xFF) == (rgb & 0xFF);
}

/* The level's box (MVDK-9): START on the hidden copy, the pause box's
 * priority-0 sprites alone (the level, and its things behind the box,
 * left out, and the star), its frame and LEVEL and HI SCORE lines and then
 * its bottom edge, in the middle of a black GBA screen. Checked as it's cut
 * (GEN-3): the frame's black top (a run of 60 or more) and bottom, the two
 * lines' grey bars 6 in from its side with lavender between and after. */
static const char* mvdk_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "wrong size";
	if (!emu_state_load(s, state)) return "state load failed";
	uint32_t sa = mvdk_state(s);
	emu_frame(s, 0);
	if (emu_read8(s, sa) != MVDK_PLAY) return "not playing";
	aw_run(s, K_START, 4);
	for (int f = 0; f < 40 && emu_read8(s, sa) != MVDK_PAUSE && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (emu_read8(s, sa) != MVDK_PAUSE) return "START didn't pause";
	aw_run(s, 0, 6);
	size_t sz = emu_state_size(s);
	void* paused = malloc(sz);
	uint32_t* spr = malloc(GBA_W * GBA_H * 4);
	uint32_t* back = malloc(GBA_W * GBA_H * 4);
	const char* err = NULL;
	if (!paused || !spr || !back || !emu_state_save(s, paused)) {
		err = "out of memory";
		goto done;
	}
	/* the box's sprites alone, then the backdrop alone (layer switches
	 * take effect as the registers are written: loading the state again) */
	/* (and the star beside LEVEL once its high score is beaten, palette 10:
	 * the box itself is palette 6) */
	static const SpriteRule behind[4] = { { -512, -256, 511, 255, 0, 1023, 1 }, { -512, -256, 511, 255, 0, 1023, 2 },
	                                      { -512, -256, 511, 255, 0, 1023, 3 },
	                                      { -512, -256, 511, 255, 0, 1023, 0, 1u << 10 } };
	emu_hide_sprites(s, behind, 4);
	emu_mark_backdrop(s, true);
	emu_layers(s, 0x10);
	emu_state_load(s, paused);
	emu_frame(s, 0);
	memcpy(spr, emu_fb(s), GBA_W * GBA_H * 4);
	emu_layers(s, 0);
	emu_state_load(s, paused);
	emu_frame(s, 0);
	memcpy(back, emu_fb(s), GBA_W * GBA_H * 4);
	emu_mark_backdrop(s, false);
	emu_layers(s, 0x1F);
	emu_hide_sprites(s, NULL, 0);
	{
#define MVDK_SPR(x, y) (spr[(y) * GBA_W + (x)] != back[(y) * GBA_W + (x)])
#define MVDK_IS(x, y, rgb) (MVDK_SPR(x, y) && mvdk_rgb(spr[(y) * GBA_W + (x)], rgb))
		/* the frame's top: a row of 60 or more black pixels (82 in the
		 * box; it's centred, or in a Mini-Mario level more to the side) */
		int top = -1, bottom = -1, x0 = 0, x1 = 0;
		for (int y = 0; y < GBA_H - 60 && top < 0; ++y) {
			int run = 0;
			for (int x = 0; x <= GBA_W && top < 0; ++x) {
				if (x < GBA_W && MVDK_IS(x, y, 0x000000)) {
					++run;
					continue;
				}
				if (run >= 60) top = y, x0 = x - run - 5, x1 = x - 1 + 5;
				run = 0;
			}
		}
		int cx = (x0 + x1) / 2;
		for (int y = top + 40; top >= 0 && y < GBA_H - 1 && bottom < 0; ++y)
			if (MVDK_IS(cx, y, 0x000000) && !MVDK_SPR(cx, y + 1)) bottom = y;
		/* the two bars, 6 in from the box's side: grey, lavender, grey,
		 * lavender */
		int edges[4], n = 0;
		const uint32_t want[4] = { 0xC6C6C6, 0xE7CEFF, 0xC6C6C6, 0xE7CEFF };
		for (int y = top + 1; top >= 0 && x0 >= 0 && y < top + 30 && n < 4; ++y)
			if (MVDK_IS(x0 + 6, y, want[n])) edges[n++] = y;
		if (top < 0 || bottom < 0 || n < 4 || x0 < 0 || x1 >= GBA_W) {
			err = "no pause box";
			goto done;
		}
		/* down to the lavender row after HI SCORE and one more, then the
		 * box's bottom edge (its last 5 rows); centred */
		int upper = edges[3] + 2 - top;
		if (upper + 5 != MVDK_BOX_ROWS) {
			err = "pause box of another size";
			goto done;
		}
		int dx = (GBA_W - (x1 - x0 + 1)) / 2 - x0;
		for (int i = 0; i < w * h; ++i) out[i] = 0xFF000000;
		for (int r = 0; r < MVDK_BOX_ROWS; ++r) {
			int sy = r < upper ? top + r : bottom - (MVDK_BOX_ROWS - 1 - r);
			for (int x = x0; x <= x1; ++x)
				if (MVDK_SPR(x, sy)) out[(MVDK_BOX_TOP + r) * GBA_W + x + dx] = spr[sy * GBA_W + x] | 0xFF000000;
		}
#undef MVDK_SPR
#undef MVDK_IS
	}
done:
	free(paused);
	free(spr);
	free(back);
	return err;
}

/* ---------------------------------------------------------- Pokémon (preliminary: FireRed / LeafGreen, Ruby / Sapphire / Emerald)
 *
 * Experiment for the branch pokemon-preliminary (docs/pokemon-ideas.md). The
 * second screen is the game's own Party screen and region map (the Pokénav's
 * in Ruby / Sapphire / Emerald, the Town Map from the Bag in FireRed /
 * LeafGreen), opened on the shadow core through the START menu and shown in
 * turn. Nothing here is the game's data: no tables, no
 * addresses of a particular ROM, so a romhack built on the same engine
 * needs no work of its own.
 *
 *  - Where things are is found on the screen, not in memory: START is
 *    pressed on the hidden copy and the menu's panel looked for; the START
 *    menu remembers its cursor, so the cursor is first put on the first
 *    entry (DOWN until it wraps to the top: a cursor that moves up the
 *    panel's rows only changes pixels in two bands, far apart when it
 *    wraps), then moved by counting: POKéMON is the first or second entry
 *    (tried in turn; the screen that comes up is checked), BAG / POKéNAV
 *    are found by trying each row (a romhack drops SAVE or EXIT). FireRed / LeafGreen's Town
 *    Map is a key item whose row depends on what the player owns: each row
 *    of the Key Items pocket is tried (USE) until the map's registers come
 *    up, and the row that worked is tried first the next time.
 *  - Which screen came up is told by the display registers (DISPCNT and
 *    BG0-3CNT), which belong to the engine, not to a romhack's changes
 *    (three engines: FireRed / LeafGreen, Ruby / Sapphire, Emerald).
 *  - When to look again: pk_virt finds the party in RAM (records of 100
 *    bytes whose checksum is right: nothing to configure) and gives a value
 *    that changes with anyone's HP, status, level or species.
 */
typedef struct { uint16_t r[5]; } PkSig; /* DISPCNT, BG0CNT ... BG3CNT; r[0] 0: none */
typedef struct {
	PkSig party, nav, map, bag;
	/* the Party's message box and CANCEL: rows from here down are the
	 * background's, taken from the left edge */
	/* the START menu's panel ends here (FireRed has a description box below it) */
	int menuBottom;
	int partyClean, partyFrom;
	int partySide; /* a row above that where the box's bottom edge is: only the left of the boxes is cleaned (the stub of the message box), 0: none */
	/* the map's button prompts: each is a box x0 to x1, y0 to y1, filled row
	 * by row from the pixel at column fx of that row */
	int mapClean[4][5];
} PkFam;
static const PkFam pkFrlg = {
	.party = { { 0x1740, 0x1F01, 0x1E02, 0x5C00, 0x0000 } },
	.bag = { { 0x3340, 0x1F00, 0x1E0D, 0x0000, 0x0000 } },
	.map = { { 0x3B40, 0x1E02, 0x0F07, 0x0000, 0x1F0C } }, /* the Town Map */
	.partyClean = 130, .partyFrom = 182, .menuBottom = 112,
	.mapClean = { { 130, 239, 0, 10, 100 },     /* the move prompt on the blue strip (longer in other languages), and the end of its GUIDE text on the right */
	              { 130, 205, 11, 14, 100 },
	              { 206, 239, 11, 11, 100 },
	              { 194, 214, 131, 149, 192 } }, /* the exit button */
};
static const PkFam pkRs = {
	.party = { { 0x1F40, 0x1E06, 0x0703, 0x0F08, 0x0602 } },
	.nav = { { 0x3F40, 0x1F01, 0x1B0C, 0x1D0A, 0x1C0B } },
	.map = { { 0x1741, 0x1F01, 0x1B0C, 0xBC8A, 0x1C0B } },
	.partyClean = 129, .partyFrom = 193, .partySide = 128, .menuBottom = 158,
	.mapClean = { { 0, 118, 144, 159, 122 } },
};
/* Emerald: the Party is FireRed's screen, the Pokénav its own */
static const PkFam pkEm = {
	.party = { { 0x1740, 0x1F01, 0x1E02, 0x5C00, 0x0000 } },
	.nav = { { 0x3F40, 0x0500, 0x0F05, 0x170A, 0x1F0F } },
	.map = { { 0x1741, 0x0500, 0x1F05, 0xA68A, 0x1F0F } },
	.partyClean = 128, .partyFrom = 183, .menuBottom = 158,
	.mapClean = { { 0, 112, 144, 159, 118 } },
};
static const PkFam* pk_fam(const Emu* e) {
	const char* c = e->gameCode;
	if (!strncmp(c, "BPR", 3) || !strncmp(c, "BPG", 3)) return &pkFrlg;
	if (!strncmp(c, "AXP", 3) || !strncmp(c, "AXV", 3)) return &pkRs;
	if (!strncmp(c, "BPE", 3)) return &pkEm;
	return NULL;
}
static bool pk_is(Emu* s, const PkSig* g) {
	if (!g->r[0]) return false;
	/* (DISPCNT without the window bits: the Town Map turns window 1 on for the
	 * name of a place it labels, as Cinnabar's Pokémon Mansion) */
	return (emu_io16(s, 0x00) & 0x1FFF) == (g->r[0] & 0x1FFF) && emu_io16(s, 0x08) == g->r[1] && emu_io16(s, 0x0A) == g->r[2] &&
	       emu_io16(s, 0x0C) == g->r[3] && emu_io16(s, 0x0E) == g->r[4];
}
static bool pk_wait(Emu* s, const PkSig* g, int frames) {
	for (int i = 0; i < frames; ++i) {
		if (pk_is(s, g)) {
			aw_run(s, 0, 2);
			return true;
		}
		emu_frame_blind(s, 0);
	}
	return false;
}
/* the white where the START menu's panel goes (right side): 1200 or more
 * pixels of it when the panel is up */
static int pk_white(Emu* s) {
	int white = 0;
	for (int y = 4; y < 100; ++y) {
		for (int x = 172; x < 236; ++x) {
			uint32_t c = emu_fb(s)[y * GBA_W + x];
			white += (c & 0xFF) >= 0xF0 && ((c >> 8) & 0xFF) >= 0xF0 && ((c >> 16) & 0xFF) >= 0xF0;
		}
	}
	return white;
}
/* the START menu's white panel is up: lots of white there and the picture
 * differs from before */
static bool pk_panel(Emu* s, const uint32_t* before) {
	int changed = 0;
	for (int y = 4; y < 100; ++y) {
		for (int x = 172; x < 236; ++x) changed += emu_pixel(s, x, y) != before[y * GBA_W + x];
	}
	return pk_white(s) >= 1200 && changed >= 400;
}
/* After a DOWN on the menu: 0 nothing moved in the panel, 1 the cursor went
 * down a row (its old and new places are bands side by side), 2 it went from
 * the last entry to the first (bands far apart) */
static int pk_moved(Emu* s, const uint32_t* before, int bottom) {
	int first = -1, gap = 0, run = 0;
	for (int y = 0; y < bottom; ++y) {
		bool ch = false;
		for (int x = 172; x < 236 && !ch; ++x) ch = emu_fb(s)[y * GBA_W + x] != before[y * GBA_W + x];
		if (ch) {
			if (first < 0) first = y;
			else if (run > gap) gap = run;
			run = 0;
		} else if (first >= 0) {
			++run;
		}
	}
	if (first < 0) return 0;
	return gap >= 18 ? 2 : 1;
}
/* The same for a bar of icons along the bottom (Unbound's START menu): RIGHT
 * moves along it, the picture changes only in that strip; 2 when the cursor
 * went from the last icon back to the first (the changes far apart).
 * The bar's width depends on how many entries the game is showing, so a
 * short bar's wrap can stay under the absolute span: pk_menu_try also
 * compares each step's span with the steps it has already seen in the same
 * learning run (pkGapH keeps the last span measured here). */
static int pkGapH;
static int pk_moved_h(Emu* s, const uint32_t* before) {
	int first = -1, gap = 0, run = 0;
	for (int x = 0; x < GBA_W; ++x) {
		bool ch = false;
		for (int y = 112; y < GBA_H && !ch; ++y) ch = emu_fb(s)[y * GBA_W + x] != before[y * GBA_W + x];
		if (ch) {
			if (first < 0) first = x;
			else if (run > gap) gap = run;
			run = 0;
		} else if (first >= 0) {
			++run;
		}
	}
	pkGapH = gap;
	if (first < 0) return 0;
	return gap >= 100 ? 2 : 1;
}
static uint32_t pkNext = K_DOWN; /* the key to the next entry: DOWN, or RIGHT along a bar */
/* a press these menus take every time: 3 frames down, 9 up (the last two drawn) */
static void pk_tap(Emu* s, uint32_t key) {
	aw_run(s, key, 3);
	aw_run(s, 0, 9);
}
static void pk_keep(Emu* s, uint32_t* to) { memcpy(to, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t)); }
/* START pressed on the hidden copy, the menu up, its cursor on the first entry */
static const char* pk_menu_try(Emu* s, const PkFam* f) {
	BIG(uint32_t, before, GBA_W * GBA_H);
	if (!before) return "out of memory"; /* (no memory for it: issue #140) */
	/* the player's START menu already up (its panel's white): B puts it away */
	if (pk_white(s) >= 1200) {
		pk_tap(s, K_B);
		aw_run(s, 0, 24);
	}
	pk_keep(s, before);
	pk_tap(s, K_START);
	bool up = false;
	for (int i = 0; i < 24 && !(up = pk_panel(s, before)); ++i) emu_frame(s, 0);
	bool bar = false;
	if (!up) { /* a bar of icons along the bottom instead of a panel? */
		int changed = 0;
		for (int y = 112; y < GBA_H; ++y)
			for (int x = 0; x < GBA_W; ++x) changed += emu_fb(s)[y * GBA_W + x] != before[y * GBA_W + x];
		bar = changed >= 3000;
	}
	pkNext = bar ? K_RIGHT : K_DOWN;
	if (!up && !bar) return "map button did nothing"; /* a scene, a conversation, a menu, a battle: quick */
	aw_run(s, 0, 24); /* (the menu takes no input just as it opens) */
	int stepGap = 0; /* (a bar's widest single step so far in this run) */
	for (int i = 0; i < 12; ++i) {
		pk_keep(s, before);
		pk_tap(s, pkNext);
		int m = bar ? pk_moved_h(s, before) : pk_moved(s, before, f->menuBottom);
		if (bar && m == 1 && stepGap > 0 && pkGapH >= 24 && pkGapH >= stepGap * 2 + 8) m = 2; /* (a jump back far wider than every step along the bar: it wrapped, on a bar too short for the absolute span) */
		if (bar && pkGapH > stepGap) stepGap = pkGapH;
		if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: next %d -> %d (io %04X %04X)\n", i, m, emu_io16(s, 0), emu_io16(s, 8));
		if (m == 2) return NULL;
		if (m == 0) return "map button did nothing (the menu's cursor didn't move)"; /* (quick to retry: game.c) */
	}
	return "map button did nothing (the menu's cursor never wrapped)";
}
/* the player's own Party screen or START menu may be up: the hidden copy
 * backs out of it (B) and opens its own (PK-6) */
static const char* pk_menu_top(Emu* s, const PkFam* f, const void* state) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	for (int i = 0; i < 4 && pk_is(s, &f->party); ++i) {
		pk_tap(s, K_B);
		aw_run(s, 0, 24);
	}
	const char* err = pk_menu_try(s, f);
	if (err && strstr(err, "cursor didn't move")) {
		/* (START closed a menu that was already up) */
		for (int i = 0; i < 2; ++i) {
			pk_tap(s, K_B);
			aw_run(s, 0, 20);
		}
		err = pk_menu_try(s, f);
	}
	return err;
}
/* from the first entry: n entries down (n > 0), or from the end up (n < 0:
 * -1 is the last) */
static void pk_go(Emu* s, int n) {
	for (int i = 0; i < (n < 0 ? -n : n); ++i) pk_tap(s, n < 0 ? K_UP : pkNext);
}
/* What the capture has learned about the game it is running (the START menu's
 * rows, where the Town Map is, the last map taken). All of it belongs to one
 * game: pk_pages starts it again when another ROM's capture arrives, and
 * composers_forget at every game's start and end, or a map from the game
 * played before (another ROM, or the same one from another save) would be
 * shown (and a search that found no Town Map there would be believed here). */
static struct {
	uint32_t rom;
	bool known;
	int partyRow, navGood, first, goodBag, tick, wait;
	bool noMapKnown, have, partySent, keyTabKnown;
	uint32_t noMapHash, keyTab;
	uint32_t keep[GBA_W * GBA_H];
} pkMem;
static const char* pk_party(Emu* s, const PkFam* f, const void* state, uint32_t* out, int w, int h) {
	int* const prow = &pkMem.partyRow; /* POKéMON is the second entry once there's a Pokédex */
	for (int t = 0; t < 2; ++t, *prow ^= 1) {
		int row = *prow;
		const char* err = pk_menu_top(s, f, state);
		if (err) return err;
		pk_go(s, row);
		pk_tap(s, K_A);
		if (!pk_wait(s, &f->party, 90)) continue;
		aw_run(s, 0, 60); /* (the screen builds itself and takes no input for a while) */
		/* UP from the first slot: the cursor goes to CANCEL (left out below),
		 * no Pokémon is lit */
		pk_tap(s, K_UP);
		aw_run(s, 0, 8);
		for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
		if (f->partySide) {
			for (int x = 0; x < 80 && x < w; ++x) out[f->partySide * w + x] = emu_fb(s)[f->partySide * GBA_W + 40];
		}
		/* the message box and CANCEL: the background's, taken from beside them */
		for (int y = f->partyClean; y < h && y < GBA_H; ++y) {
			for (int x = 0; x < w && x < GBA_W; ++x) out[y * w + x] = emu_fb(s)[y * GBA_W + f->partyFrom];
		}
		return NULL;
	}
	return "the Party didn't open";
}
/* A menu entry that opens the screen `sig` (the Bag, the Pokénav): its row
 * isn't counted from the end (a romhack drops SAVE or EXIT, adds a clock or
 * its own entries), each row is tried from the top, the screen that comes up
 * told by the registers, and the row that worked tried first next time.
 * Returns the row, or -1 (err says why); the screen is up when it returns. */
static int pk_open(Emu* s, const PkFam* f, const void* state, const PkSig* sig, int* good, int frames, const char** err) {
	enum { ROWS = 9 };
	for (int t = 0; t < ROWS; ++t) {
		int k = (*good + t) % ROWS;
		*err = pk_menu_top(s, f, state);
		if (*err) return -1;
		pk_go(s, k);
		pk_tap(s, K_A);
		if (pk_wait(s, sig, frames)) {
			*good = k;
			if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: row %d opened the screen\n", k);
			return k;
		}
		if (emu_cancelled(s)) break;
	}
	*err = "the menu has no such entry";
	return -1;
}
/* the clean-ups, then the picture */
static void pk_map_clean(Emu* s, const PkFam* f, uint32_t* out, int w, int h) {
	for (int k = 0; k < 4; ++k) {
		const int* c = f->mapClean[k];
		for (int y = c[2]; y <= c[3] && y < h; ++y) {
			for (int x = c[0]; x <= c[1] && x < w; ++x) out[y * w + x] = emu_fb(s)[y * GBA_W + c[4]];
		}
	}
}
static void pk_map_copy(Emu* s, const PkFam* f, uint32_t* out, int w, int h) {
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	pk_map_clean(s, f, out, w, h);
}
/* Ruby / Sapphire / Emerald: POKéNAV, whose first entry is the region map */
static const char* pk_nav_map(Emu* s, const PkFam* f, const void* state, uint32_t* out, int w, int h) {
	int* const good = &pkMem.navGood;
	const char* err;
	if (pk_open(s, f, state, &f->nav, good, 60, &err) < 0) return err;
	aw_run(s, 0, 30);
	pk_tap(s, K_A); /* its first entry, the region map */
	if (!pk_wait(s, &f->map, 120)) return "the map didn't open";
	aw_run(s, 0, 40);
	/* The map opens in the view the player left it in; the zoom view (BG2's
	 * scale, 0x80 against the full view's 0x100) is switched to the full
	 * view with A, which shows the whole region (PK-3). */
	if (emu_io16(s, 0x20) < 0x100) {
		pk_tap(s, K_A);
		aw_run(s, 0, 60);
		if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: zoom view -> full view: scale %04X\n", emu_io16(s, 0x20));
	}
	pk_map_copy(s, f, out, w, h);
	return NULL;
}
/* FireRed / LeafGreen: the Town Map is a key item. BAG (its row found by trying them),
 * the Key Items pocket (the pockets are in a row: all the way left, then
 * once right), the cursor to the top, then down row by row, USE on each
 * until the map's registers come up (the copy is loaded afresh each time,
 * so whatever another item does is gone). The row that worked is the first
 * to try next time. */
/* In a battle the game draws with the sprite window (DISPCNT bit 15), which
 * nothing else in these games does: the Party stays up (PK-4) */
static int pk_hold_page(Emu* live) {
	return (emu_io16(live, 0) & 0x8000) ? 0 : -1;
}
/* a hash of the Bag's list (the right of the screen: the bag's own picture
 * on the left moves) */
static uint32_t pk_list_hash(Emu* s) {
	uint32_t h = 2166136261u;
	for (int y = 0; y < 120; ++y)
		for (int x = 96; x < 232; ++x) h = (h ^ (emu_fb(s)[y * GBA_W + x] & 0xFFFFFF)) * 16777619u;
	return h;
}
#define PK_KEY_ROWS 30 /* the Key Items pocket's most (FireRed, LeafGreen) */
#define PK_MAP_EVERY 5 /* captures (about 15 s) between the map's */
/* a hash of the Bag's description box (the bottom of the screen): it changes
 * with the item the cursor is on */
static uint32_t pk_desc_hash(Emu* s) {
	uint32_t h = 2166136261u;
	for (int y = 118; y < GBA_H; ++y)
		for (int x = 0; x < GBA_W; ++x) h = (h ^ (emu_fb(s)[y * GBA_W + x] & 0xFFFFFF)) * 16777619u;
	return h;
}
/* how many rows the Key Items list has: the cursor's moved down until the
 * description stops changing (the list doesn't wrap). It's left on the last */
static int pk_key_rows(Emu* s) {
	int n = 1;
	uint32_t prev = pk_desc_hash(s);
	for (; n < PK_KEY_ROWS; ++n) {
		pk_tap(s, K_DOWN);
		uint32_t d = pk_desc_hash(s);
		if (d == prev) break;
		prev = d;
	}
	return n;
}
/* Where the Town Map is in the Key Items list, from the game's own memory
 * rather than a row-by-row search of the Bag (seconds of frames on a slow
 * device, and the second screen shows only the logo meanwhile): the pocket is
 * 30 slots of (item, quantity) halfwords, the Town Map is item 361, and what
 * follows it is the Poké Balls pocket. A guess only (a romhack may keep its
 * Bag otherwise): the search starts at this row and goes on from there if the
 * screen that opens isn't the map. -1: not found. */
static uint32_t pk_rd32(const uint8_t* m, size_t i);
static int pk_key_hint(Emu* s) {
	size_t size = 0;
	const uint8_t* m = emu_memory(s, 2, &size);
	if (!m) return -1;
	for (size_t i = 0; i + 4 <= size; i += 4) {
		if ((pk_rd32(m, i) & 0xFFFF) != 361) continue; /* (the quantities are scrambled with a key: only the item ids are read) */
		for (int k = 0; k < 30 && (size_t) k * 4 <= i; ++k) {
			size_t base = i - (size_t) k * 4;
			if (base + 43 * 4 > size) continue;
			bool ok = true, gap = false;
			for (int j = 0; j < 30 && ok; ++j) { /* a run of items, then empty slots */
				unsigned id = pk_rd32(m, base + j * 4) & 0xFFFF;
				if (!id) gap = true;
				else if (gap || id > 0x1FF) ok = false;
			}
			bool gapB = false;
			for (int j = 30; j < 43 && ok; ++j) { /* the Poké Balls: ids 1 to 12, then empty */
				unsigned id = pk_rd32(m, base + j * 4) & 0xFFFF;
				if (!id) gapB = true;
				else if (gapB || id > 12) ok = false;
			}
			if (ok && (pk_rd32(m, base + k * 4) & 0xFFFF) == 361) return k;
		}
	}
	return -1;
}
/* The Bag's tab (its pocket's name, top left): told apart from the next
 * pocket's, it says which pocket is up */
static uint32_t pk_tab_hash(Emu* s) {
	uint32_t h = 2166136261u;
	for (int y = 0; y < 16; ++y)
		for (int x = 0; x < 76; ++x) h = (h ^ (emu_fb(s)[y * GBA_W + x] & 0xFFFFFF)) * 16777619u;
	return h;
}
#define PK_POCKETS 8 /* the most pockets looked at when a Bag wraps round */
/* A Bag whose pockets wrap round (FRLG+: RIGHT from the last pocket comes
 * back to the first, so "all the way left, then once right" lands on
 * whatever is next to the pocket the player left it on): RIGHT is pressed
 * until a tab comes back. Returns how many pockets there are, with each one's
 * tab in tabs[] (in the order RIGHT goes, the first being the pocket that's
 * up) and the Bag left on the first again; 0 when the Bag stops at its ends
 * (FireRed and LeafGreen's own: it is left on its last pocket). */
static int pk_pocket_cycle(Emu* s, uint32_t* tabs) {
	tabs[0] = pk_tab_hash(s);
	for (int k = 1; k <= PK_POCKETS; ++k) {
		pk_tap(s, K_RIGHT);
		aw_run(s, 0, 12);
		uint32_t h = pk_tab_hash(s);
		if (h == tabs[0]) return k;
		if (k < PK_POCKETS) tabs[k] = h;
		else break;
	}
	return 0;
}
static const char* pk_town_map(Emu* s, const PkFam* f, const void* state, uint32_t* out, int w, int h) {
	uint32_t listHash = 0, tabs[PK_POCKETS];
	int hint = pk_key_hint(s);
	if (hint >= 0) pkMem.first = hint;
	if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: Town Map row from memory: %d\n", hint);
	/* the pockets to look in: for a Bag that stops at its ends, the Key Items
	 * pocket (all the way left, once right: order[0] -1); for one that wraps,
	 * the pocket whose tab the map was found under last time, else each in turn */
	int order[PK_POCKETS], npock = 1, cycle = -1;
	order[0] = -1;
	for (int pi = 0; pi < npock; ++pi) {
		int rows = PK_KEY_ROWS;
		for (int t = 0; t < rows; ++t) {
			const char* err;
			if (pk_open(s, f, state, &f->bag, &pkMem.goodBag, 60, &err) < 0) return err;
			aw_run(s, 0, 90); /* (a romhack's Bag can take longer to take input) */
			bool scanned = false;
			if (cycle < 0) {
				scanned = true;
				cycle = pk_pocket_cycle(s, tabs);
				if (cycle > 1) {
					npock = 0;
					for (int q = 0; q < cycle; ++q)
						if (pkMem.keyTabKnown && tabs[q] == pkMem.keyTab) order[npock++] = q;
					if (!npock) { /* (not seen yet, or the tab's gone: each pocket) */
						pkMem.keyTabKnown = false;
						for (int q = 0; q < cycle; ++q) order[npock++] = q;
					}
					if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: the Bag wraps: %d pockets, trying %d\n", cycle, npock);
				} else {
					cycle = 0;
				}
			}
			if (order[pi] < 0) {
				/* (all the way left: from where the scan left it, the last pocket, that's further) */
				for (int i = 0; i < (scanned ? PK_POCKETS : 5); ++i) pk_tap(s, K_LEFT);
				pk_tap(s, K_RIGHT);
			} else {
				if (!cycle || cycle < 0) return "no Town Map in the Bag"; /* (not reached) */
				for (int i = 0; i < order[pi]; ++i) pk_tap(s, K_RIGHT);
			}
			aw_run(s, 0, 10);
			for (int i = 0; i < (t == 0 ? PK_KEY_ROWS : rows) + 2; ++i) pk_tap(s, K_UP);
			if (t == 0) {
				/* the Key Items list as it is: the same as when no Town Map was
				 * found last time means still none, without the row-by-row
				 * search (seconds of frames, taken again and again until the
				 * player has it) */
				aw_run(s, 0, 20);
				listHash = (listHash ^ pk_list_hash(s)) * 16777619u; /* (every pocket's list, when there is more than one to look in) */
				if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: key items list %08X (last none: %d %08X)\n", listHash, pkMem.noMapKnown, pkMem.noMapHash);
				if (cycle == 0 && pkMem.noMapKnown && listHash == pkMem.noMapHash) return "no Town Map in the Bag";
				rows = pk_key_rows(s);
				if (rows < 2) {
					if (cycle > 0) break; /* (an empty pocket: only CANCEL) */
					rows = 10; /* (no change seen: an empty pocket, or a Bag drawn another way: as before) */
				}
				if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: key items: %d rows\n", rows);
				for (int i = 0; i < rows + 1; ++i) pk_tap(s, K_UP);
			}
			int row = (pkMem.first + t) % rows;
			for (int i = 0; i < row; ++i) pk_tap(s, K_DOWN);
			pk_tap(s, K_A); /* its menu: USE first */
			aw_run(s, 0, 10);
			pk_tap(s, K_A);
			if (getenv("GBADS_PKDBG")) fprintf(stderr, "pk: key row %d, io %04X %04X %04X %04X %04X\n", row, emu_io16(s, 0), emu_io16(s, 8), emu_io16(s, 10), emu_io16(s, 12), emu_io16(s, 14));
			if (!pk_wait(s, &f->map, 150)) continue;
			aw_run(s, 0, 110); /* (the registers are right while it's still fading in from white) */
			if (!pk_is(s, &f->map)) continue;
			pkMem.first = row;
			pkMem.noMapKnown = false;
			if (order[pi] >= 0) pkMem.keyTab = tabs[order[pi]], pkMem.keyTabKnown = true;
			pk_map_copy(s, f, out, w, h);
			return NULL;
		}
		/* a pocket remembered from last time that didn't have it: every pocket */
		if (pkMem.keyTabKnown && pi == npock - 1 && cycle > 1 && npock == 1) {
			pkMem.keyTabKnown = false;
			npock = 0;
			for (int q = 0; q < cycle; ++q) order[npock++] = q;
			pi = -1;
		}
	}
	if (!emu_cancelled(s)) pkMem.noMapKnown = true, pkMem.noMapHash = listHash;
	return "no Town Map in the Bag";
}
static const char* pk_map(Emu* s, const PkFam* f, const void* state, uint32_t* out, int w, int h) {
	return f->bag.r[0] ? pk_town_map(s, f, state, out, w, h) : pk_nav_map(s, f, state, out, w, h);
}
static const char* pk_pages(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	/* The Party is taken every time (it's what changes). The map costs a
	 * menu's worth of frames or several (the Bag: a row at a time), so it's
	 * kept and taken again only now and then (where the player is changes
	 * slowly); when there's none (before the Pokénav or the Town Map, or a
	 * game that has none) it's not tried for a while. */
	const PkFam* f = pk_fam(s);
	if (!f) return "not a Pokémon game this knows";
	if (!pkMem.known || pkMem.rom != s->romCrc) {
		memset(&pkMem, 0, sizeof(pkMem));
		pkMem.partyRow = 1;
		pkMem.known = true;
		pkMem.rom = s->romCrc;
	}
	uint32_t* const keep = pkMem.keep;
	bool* const have = &pkMem.have;
	int* const tick = &pkMem.tick;
	int* const wait = &pkMem.wait;
	*step = 300; /* 5 seconds a page */
	const char* err = pk_party(s, f, state, out[0], w, h);
	if (err) return err; /* (no Party: no second screen to keep) */
	int n = 1;
	if (!pkMem.partySent) {
		/* the Party first, at once: the map's first look can take a Bag's worth
		 * of searching, and the second screen would be the logo till it's done */
		pkMem.partySent = true;
		*nOut = 1;
		return NULL;
	}
	if ((*tick)++ % (*have ? PK_MAP_EVERY : 3) == 0) *wait = 0; /* (looking for one is cheap now: the Key Items list is compared first) */
	if (!*wait && (*tick % PK_MAP_EVERY == 1 || !*have) && w == GBA_W && h == GBA_H) {
		if (!pk_map(s, f, state, keep, GBA_W, GBA_H)) *have = true;
		else if (!emu_cancelled(s)) *have = false, *wait = 1; /* (a capture called off says nothing about the map) */
	}
	if (*have && *nOut >= 2 && w == GBA_W && h == GBA_H) memcpy(out[n++], keep, sizeof(pkMem.keep));
	*nOut = n;
	return NULL;
}

/* Where the party is: 100-byte records (a Pokémon in a party: the personality
 * value and trainer ID, 48 bytes of data encrypted with their xor and summed
 * into a checksum) that check out, at 4-byte steps through EWRAM and IWRAM.
 * Each Gen 3 game and romhack keeps its party somewhere (and the enemy's
 * during a battle); the records are found whichever it is, once, and the
 * value pk_virt returns changes when any of them changes (HP, status, level,
 * species): the second screen's "look again". */
#define PK_VIRT 0xF0000010
#define PK_MAX 24
static struct { uint32_t addr[PK_MAX]; int n; unsigned long scanned; bool have; } pkLoc;
static uint32_t pk_rd32(const uint8_t* m, size_t i) { uint32_t v; memcpy(&v, m + i, 4); return v; }
static bool pk_record(const uint8_t* r) {
	uint32_t pers = pk_rd32(r, 0), key = pers ^ pk_rd32(r, 4);
	if (!pers && !pk_rd32(r, 4)) return false;
	unsigned sum = 0;
	for (int i = 0; i < 12; ++i) {
		uint32_t w = pk_rd32(r, 0x20 + i * 4) ^ key;
		sum += (w & 0xFFFF) + (w >> 16);
	}
	if ((sum & 0xFFFF) != (unsigned) (r[0x1C] | r[0x1D] << 8)) return false;
	unsigned lv = r[0x54], hp = r[0x56] | r[0x57] << 8, mhp = r[0x58] | r[0x59] << 8;
	return lv >= 1 && lv <= 100 && mhp > 0 && mhp < 1000 && hp <= mhp;
}
static void pk_scan(Emu* e) {
	pkLoc.n = 0;
	for (int region = 2; region <= 3; ++region) {
		size_t size = 0;
		const uint8_t* m = emu_memory(e, region, &size);
		if (!m) continue;
		for (size_t i = 0; i + 100 <= size && pkLoc.n < PK_MAX; i += 4) {
			if (pk_record(m + i)) pkLoc.addr[pkLoc.n++] = ((uint32_t) region << 24) + (uint32_t) i;
		}
	}
	pkLoc.scanned = e->frames;
	pkLoc.have = true;
	if (getenv("GBADS_PKDBG")) {
		fprintf(stderr, "pk: party scan found %d records:", pkLoc.n);
		for (int i = 0; i < pkLoc.n; ++i) fprintf(stderr, " %08X", pkLoc.addr[i]);
		fprintf(stderr, "\n");
	}
}
static uint32_t pk_virt(Emu* e, uint32_t addr) {
	if (addr != PK_VIRT) return 0;
	static uint32_t locRom;
	if (locRom != e->romCrc) memset(&pkLoc, 0, sizeof(pkLoc)), locRom = e->romCrc; /* (another game: its party is elsewhere) */
	/* (a record that stops checking out, or none yet: look again, at most
	 * once a second) */
	bool ok = pkLoc.have && pkLoc.n > 0;
	for (int i = 0; ok && i < pkLoc.n; ++i) {
		size_t size = 0;
		const uint8_t* m = emu_memory(e, pkLoc.addr[i] >> 24, &size);
		ok = m && pk_record(m + (pkLoc.addr[i] & 0xFFFFFF));
	}
	if (!ok && (!pkLoc.have || e->frames - pkLoc.scanned >= 60)) pk_scan(e);
	uint32_t h = 2166136261u;
	for (int i = 0; i < pkLoc.n; ++i) {
		size_t size = 0;
		const uint8_t* m = emu_memory(e, pkLoc.addr[i] >> 24, &size);
		if (!m) continue;
		const uint8_t* r = m + (pkLoc.addr[i] & 0xFFFFFF);
		/* species is encrypted; the party's stats outside it say as much */
		for (int b = 0x50; b < 0x5A; ++b) h = (h ^ r[b]) * 16777619u;
		h = (h ^ r[0x1C]) * 16777619u;
		h = (h ^ r[0x1D]) * 16777619u;
	}
	return h;
}

/* The title screen's logo (every release and romhack has its own, so the
 * logo is per ROM file: logoPerRom): START every 100 frames skips the intros
 * (some titles need it a number of times), then the title is up and holds
 * until START; the logo is BG0 in FireRed / LeafGreen (the version's name is
 * in it), BG2 and the sprites above row 100 in Ruby / Sapphire / Emerald
 * (the version's name is a sprite; PRESS START and the copyright line,
 * below, are left out). A romhack with a title of its own way gets a line in
 * pkLogos (by its ROM file's CRC32) */
#define PK_S3 { { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 } }
#define PK_S4 { { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 } }
#define PK_LOGO_FRLG { .steps = PK_S3, .wait = 100, .layer = 0, .rev = 1 }
#define PK_LOGO_RSE3 { .steps = PK_S3, .wait = 100, .layers = 0x14, .maxY = 100, .rev = 1 }
#define PK_LOGO_RS4 { .steps = PK_S4, .wait = 100, .layers = 0x14, .maxY = 100, .rev = 1 }
static const LogoFor pkLogos[] = {
	/* Pokémon Emerald Rogue EX: a splash and a logo screen before its title (six STARTs) */
	{ 0x4CC15B8D, "Pokemon Emerald Rogue EX v2.1.1", { .steps = { { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 }, { 0, 100 }, { K_START, 3 } }, .wait = 100, .layers = 0x14, .maxY = 100, .rev = 1 } },
	/* Saiph: one START, then its title fades in for about 400 frames */
	{ 0x32B2929C, "Pokemon Saiph", { .steps = { { 0, 100 }, { K_START, 3 } }, .wait = 450, .layer = 0, .rev = 1 } },
	/* Light Platinum: its subtitle sits lower */
	{ 0x41D07817, "Pokemon Light Platinum", { .steps = PK_S4, .wait = 100, .layers = 0x14, .maxY = 118, .rev = 1 } },
};

/* ---------------------------------------------- Boktai: The Sun Is in Your Hand
 *
 * Boktai's second screen (docs/games/boktai-the-sun-is-in-your-hand.md): the
 * Map page of SELECT's menu, opened on the shadow core from the live state at
 * every capture. The addresses (the USA release's):
 *   BT_MENU (byte) 0 while playing, 1 while SELECT's menu is up, 2 while
 *              START's pause menu is
 *   BT_PAGE (byte) the menu's page: 0 Item, 1 Weapon, 2 Map (the menu opens
 *              on the page last used, so the copy turns to the Map with L / R)
 * The Map page's sprites: the L and R ends of its title and the A + up /
 * down glyph beside the floor are button prompts, and the little arrows at
 * the map's edges say it scrolls: all left out (BT-2).
 */
#define BT_MENU 0x02001B3A
#define BT_PAGE 0x020034DC
static const SpriteRule btPrompts[] = {
	/* (by place and shape: the tiles and palette differ from area to area) */
	/* the title bar, its L and R ends and tabs, all sprites over the Map's own
	 * picture (BT-2): everything whose corner is in the top left */
	{ 0, 0, 116, 12, 0, 1023, -1, 0, 0, 0 },
	{ 188, 134, 196, 138, 0, 1023, -1, 0, 0, 0x2 },  /* the A + up / down glyph, its top (16x16) */
	{ 188, 150, 196, 154, 0, 1023, -1, 0, 0, 0x10 }, /* and its foot (16x8) */
	/* the arrows at the map's edges, which say it scrolls (8x8) */
	{ 0, 64, 12, 80, 0, 1023, -1, 0, 0, 0x1 },
	{ 216, 64, 232, 80, 0, 1023, -1, 0, 0, 0x1 },
	{ 112, 4, 128, 16, 0, 1023, -1, 0, 0, 0x1 },
	{ 112, 124, 128, 140, 0, 1023, -1, 0, 0, 0x1 },
};
static bool bt_map_up(Emu* s) {
	return emu_read8(s, BT_MENU) == 1 && emu_read8(s, BT_PAGE) == 2;
}
/* BT-8. The ITEM page is page 0; its clock, and with START the sunrise and
 * the sunset, are sprites in two colours only: the digits' and letters'
 * brown and their pale yellow outline (nothing else in their band is
 * either). */
static bool bt_item_up(Emu* s) { return emu_read8(s, BT_MENU) == 1 && emu_read8(s, BT_PAGE) == 0; }
#define BT_RGB(r, g, b) ((uint32_t) (b) << 16 | (uint32_t) (g) << 8 | (uint32_t) (r))
#define BT_BAND_X0 0
#define BT_BAND_X1 100 /* (the text box's ")" is beyond it) */
#define BT_BAND_Y0 119
#define BT_BAND_Y1 128
#define BT_PAD 4 /* the space round the lines on the second screen */
#define BT_REFRESH_MS 30000
typedef struct BtCut {
	int w, h;
	uint32_t c[(BT_BAND_X1 - BT_BAND_X0 + 1) * (BT_BAND_Y1 - BT_BAND_Y0 + 1)];
	uint8_t on[(BT_BAND_X1 - BT_BAND_X0 + 1) * (BT_BAND_Y1 - BT_BAND_Y0 + 1)];
} BtCut;
/* (kept from capture to capture: they change by the minute, so the hidden
 * copy visits the ITEM page every BT_REFRESH_MS, not with every Map; reset
 * by composers_forget, so another save's sunrise isn't shown for 30 s) */
static BtCut btClock, btRise, btSet;
static long btCutAt = -1;
static long bt_ms(void) {
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (long) (ts.tv_sec * 1000L + ts.tv_nsec / 1000000L);
}
/* The glyph pixels in the band: false if there are fewer than minPix or
 * they are narrower than minW (the clock is 39 wide, the others 88). */
static bool bt_cut(const Emu* s, BtCut* o, int minPix, int minW) {
	const uint32_t brown = BT_RGB(156, 66, 24), edge = BT_RGB(255, 255, 140);
	int x0 = GBA_W, x1 = -1, y0 = GBA_H, y1 = -1, n = 0;
	for (int y = BT_BAND_Y0; y <= BT_BAND_Y1; ++y) {
		for (int x = BT_BAND_X0; x <= BT_BAND_X1; ++x) {
			uint32_t c = emu_fb((Emu*) s)[y * GBA_W + x] & 0xFFFFFF; /* (the fourth byte is unused) */
			if (c != brown && c != edge) continue;
			++n;
			if (x < x0) x0 = x;
			if (x > x1) x1 = x;
			if (y < y0) y0 = y;
			if (y > y1) y1 = y;
		}
	}
	if (n < minPix || x1 - x0 + 1 < minW) return false;
	o->w = x1 - x0 + 1;
	o->h = y1 - y0 + 1;
	memset(o->on, 0, sizeof(o->on));
	for (int y = y0; y <= y1; ++y) {
		for (int x = x0; x <= x1; ++x) {
			uint32_t c = emu_fb((Emu*) s)[y * GBA_W + x], k = c & 0xFFFFFF;
			if (k == brown || k == edge) {
				o->c[(y - y0) * o->w + (x - x0)] = c;
				o->on[(y - y0) * o->w + (x - x0)] = 1;
			}
		}
	}
	return true;
}
static void bt_lay(const BtCut* o, uint32_t* out, int w, int h, int X, int Y) {
	if (o->w <= 0) return;
	for (int y = 0; y < o->h; ++y) {
		for (int x = 0; x < o->w; ++x) {
			int dx = X + x, dy = Y + y;
			if (o->on[y * o->w + x] && dx >= 0 && dx < w && dy >= 0 && dy < h) out[dy * w + dx] = o->c[y * o->w + x];
		}
	}
}
/* The clock at the top left, the sunrise and the sunset stacked at the top
 * right: BT_PAD from the left, the right and the top; the clock on the
 * sunrise's line (the bottoms of their digits level). */
static void bt_lines(uint32_t* out, int w, int h) {
	int lineH = btRise.w > 0 ? btRise.h : btClock.h;
	/* (the sunrise and the sunset keep the game's own columns: left-aligned
	 * with each other, the wider one BT_PAD from the right edge) */
	int blockW = btRise.w > btSet.w ? btRise.w : btSet.w;
	bt_lay(&btClock, out, w, h, BT_PAD, BT_PAD + (lineH > btClock.h ? lineH - btClock.h : 0));
	bt_lay(&btRise, out, w, h, w - BT_PAD - blockW, BT_PAD);
	bt_lay(&btSet, out, w, h, w - BT_PAD - blockW, BT_PAD + (btRise.w > 0 ? btRise.h : btSet.h) + 1);
}
/* From the ITEM page's picture, then START (the sunrise), START (the sunset). */
static void bt_visit_item(Emu* s) {
	for (int tries = 0; tries < 2 && emu_read8(s, BT_PAGE) != 0; ++tries) {
		aw_run(s, K_R, 3);
		for (int f = 0; f < 30 && emu_read8(s, BT_PAGE) != 0; ++f) emu_frame_blind(s, 0);
	}
	if (!aw_settle(s, bt_item_up, 240)) return;
	BtCut c;
	if (bt_cut(s, &c, 40, 30) && c.w < 60) btClock = c;
	/* (the two lines have a label as well: far more pixels than the clock) */
	BtCut* to[2] = { &btRise, &btSet };
	for (int i = 0; i < 2; ++i) {
		aw_run(s, K_START, 3);
		bool got = false;
		for (int f = 0; f < 8 && !got; ++f) {
			emu_frame(s, 0);
			got = bt_cut(s, &c, 150, 70);
		}
		if (!got) return;
		*to[i] = c;
	}
	btCutAt = bt_ms();
}
static const char* bt_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (emu_read8(s, BT_MENU) != 0) return "not playing";
	emu_hide_sprites(s, btPrompts, COUNT(btPrompts));
	const char* err = NULL;
	aw_run(s, K_SELECT, 3);
	for (int f = 0; f < 60 && emu_read8(s, BT_MENU) != 1; ++f) emu_frame_blind(s, 0);
	if (emu_read8(s, BT_MENU) != 1) {
		err = "SELECT opened no menu";
	} else {
		/* (Item: L is the Map; Weapon: R is) */
		for (int tries = 0; tries < 3 && emu_read8(s, BT_PAGE) != 2; ++tries) {
			aw_run(s, emu_read8(s, BT_PAGE) == 0 ? K_L : K_R, 3);
			for (int f = 0; f < 30 && emu_read8(s, BT_PAGE) != 2; ++f) emu_frame_blind(s, 0);
		}
		if (!aw_settle(s, bt_map_up, 240)) err = "the Map did not open";
	}
	if (err) {
		emu_hide_sprites(s, NULL, 0);
		return err;
	}
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	/* BT-8: the lines from the ITEM page beside the Map, now and then (the
	 * prompts' rules off for it) */
	emu_hide_sprites(s, NULL, 0);
	if (btCutAt < 0 || bt_ms() - btCutAt >= BT_REFRESH_MS) bt_visit_item(s);
	bt_lines(out, w, h);
	return NULL;
}

/* ---------------------------------------------------------- Rebelstar: Tactical Command
 *
 * In a battle, with the field cursor free (the player's turn, no menu), the
 * second screen shows the Status screen of the soldier under the cursor, its
 * three pages in turn (RS-3), or, on anything else, the mission's Objectives
 * (RS-4); both opened on the hidden copy from the field (A, Status; START,
 * Objectives). Everything the game does goes through a state object: the
 * word at `top` points to the one running, whose first word is its class
 * (a table of functions, copied to EWRAM: the same address in every
 * battle). The battle's own object keeps its class while the field is up
 * and changes it for the action menu, moving, aiming, the START menu, the
 * enemy's turn...; the screens opened from it (a Status, the Objectives,
 * help, options) are objects of their own pushed over it. The battle
 * object is told by its action list (the halfwords 3, 4 at +0x0C). On it:
 * +0x28 the unit under the field cursor (0xFF none, or one the player
 * can't see), +0x5C the action menu, +0x60 the START menu: a menu's
 * visible items at +0x0C, its cursor at +0x10 (START's: End Turn, Quit
 * Mission, Save Game, Options, Objectives, then Cancel in the story; the
 * action menu's Status always the last but one, before Cancel). Units:
 * 0x48 bytes each from `units`, the side at +0x1C (0 the player's).
 * Europe's release is the same game, its code and data moved (the classes
 * by 0x8E0-0x960, the variables by 0x960 or so) and its menus' labels
 * longer and in five languages, so nothing is looked up by its text.
 * Addresses found with the harness and tools/romxref.py
 * (docs/games/rebelstar-tactical-command.md, "Finding the game's state"). */
typedef struct {
	uint32_t top;    /* the running object */
	uint32_t cursor; /* the field cursor's object (0 outside battles and their deployment) */
	uint32_t units;
	/* classes: the field (the cursor free), a unit's action menu, START's
	 * menu, the enemy's turn, placing soldiers before a battle, a side's
	 * turn banner; pushed over the battle: a Status, the Objectives,
	 * SELECT's help, Options, Quit Mission's QUIT GAME */
	uint32_t field, action, start, enemy, deploy, banner, status, objectives, help, options, quit;
} RsRelease;
static const RsRelease rsUsa = { 0x02013368, 0x02002008, 0x0200F434, 0x02004EF0, 0x02005180, 0x02005F08, 0x02004C20,
                                 0x02004AE8, 0x02003934, 0x02003A78, 0x02005540, 0x020049E8, 0x02005580, 0x02003E38 };
static const RsRelease rsEur = { 0x02013CC8, 0x02001F8C, 0x0200FD94, 0x02005810, 0x02005AA0, 0x02006868, 0x02005540,
                                 0x02005408, 0x02004214, 0x02004358, 0x02005EA0, 0x02005308, 0x02005EE0, 0x02004718 };
#define RS_UNIT_SIZE 0x48
#define RS_OBJECTIVES_ITEM 4 /* START's menu: End Turn, Quit Mission, Save Game, Options, Objectives */
/* virtual addresses (rs_virt) */
#define RS_V_MODE 0xF00000A0  /* RS_OUT, RS_FIELD, RS_BUSY or RS_IDLE */
#define RS_V_KEY 0xF00000A1   /* what the second screen is about (the room key) */
#define RS_V_TUTOR 0xF00000A2 /* 1 while a training mission's green box is up */
enum { RS_OUT, RS_FIELD, RS_BUSY, RS_IDLE };
#define RS_OBJ_KEY 0xFE /* rs_subject: no soldier of the player's under the cursor */

static bool rs_ewram(uint32_t p) {
	return p >= 0x02000000 && p < 0x0203FF00;
}
static uint32_t rs_vt(const RsRelease* r, Emu* e) {
	uint32_t p = emu_read32(e, r->top);
	return rs_ewram(p) ? emu_read32(e, p) : 0;
}
static int rs_mode(const RsRelease* r, Emu* e) {
	uint32_t p = emu_read32(e, r->top);
	if (!rs_ewram(p)) return RS_OUT;
	uint32_t vt = emu_read32(e, p);
	/* the enemy's turn and the turn banners: the logo, the pictures kept
	 * for the player's turn (RS-6) */
	if (vt == r->enemy || vt == r->banner) return RS_IDLE;
	if (emu_read32(e, p + 0x0C) == 0x00040003) {
		if (vt == r->field) return RS_FIELD;
		return vt == r->deploy ? RS_OUT : RS_BUSY;
	}
	/* screens opened over the battle: the last pictures stay (RS-5) */
	if ((vt == r->status || vt == r->objectives || vt == r->help || vt == r->options || vt == r->quit) &&
	    rs_ewram(emu_read32(e, r->cursor)))
		return RS_BUSY;
	return RS_OUT;
}
/* the unit under the field cursor if it's one of the player's soldiers,
 * else RS_OBJ_KEY (an empty square, an enemy) */
static int rs_subject(const RsRelease* r, Emu* e) {
	uint32_t p = emu_read32(e, r->top);
	if (!rs_ewram(p)) return RS_OBJ_KEY;
	uint8_t u = emu_read8(e, p + 0x28);
	if (u >= 16) return RS_OBJ_KEY;
	return emu_read8(e, r->units + u * RS_UNIT_SIZE + 0x1C) == 0 ? u : RS_OBJ_KEY;
}
/* A training mission's instructions: a green box on BG1, its inside tiles
 * all colour 4 of palette 8 (green; the unit and menu boxes on the same
 * layer and palette are filled with colour 1, blue). Their tiles are
 * wherever the game puts them, so the tiles themselves are looked at. */
static bool rs_green_box(Emu* e) {
	if (!(emu_io16(e, 0x00) & 0x0200)) return false;
	uint16_t cnt = emu_io16(e, 0x0A);
	if (cnt & 0x80) return false; /* (256 colours: not the battle's boxes) */
	uint16_t green = emu_read16(e, 0x05000000 + (8 * 16 + 4) * 2);
	int r = green & 31, g = (green >> 5) & 31, b = (green >> 10) & 31;
	if (!(g > r + 4 && g > b + 4)) return false;
	uint32_t map = 0x06000000 + ((cnt >> 8) & 0x1F) * 0x800, chr = 0x06000000 + ((cnt >> 2) & 3) * 0x4000;
	int n = 0;
	for (int i = 0; i < 32 * 20; ++i) {
		uint16_t m = emu_read16(e, map + i * 2);
		if (m >> 12 != 8 || !(m & 0x3FF)) continue;
		uint32_t t = chr + (m & 0x3FF) * 32;
		bool fill = true;
		for (int k = 0; k < 32 && fill; k += 4) fill = emu_read32(e, t + k) == 0x44444444u;
		if (fill && ++n >= 4) return true;
	}
	return false;
}
static uint32_t rs_virt_for(const RsRelease* r, Emu* e, uint32_t addr) {
	if (addr == RS_V_MODE) return rs_mode(r, e);
	if (addr == RS_V_TUTOR) return rs_mode(r, e) == RS_FIELD && rs_green_box(e);
	if (addr == RS_V_KEY) {
		int m = rs_mode(r, e);
		return m == RS_FIELD ? (uint32_t) rs_subject(r, e) : 0x100u + m;
	}
	return 0;
}
static uint32_t rs_virt(Emu* e, uint32_t addr) {
	return rs_virt_for(&rsUsa, e, addr);
}
static uint32_t rs_virt_eur(Emu* e, uint32_t addr) {
	return rs_virt_for(&rsEur, e, addr);
}

static void rs_tap(Emu* s, uint32_t keys) {
	aw_run(s, keys, 2);
	aw_run(s, 0, 4);
}
/* up to n frames until the running object's class is vt */
static bool rs_wait_vt(const RsRelease* r, Emu* s, uint32_t vt, int n) {
	for (int f = 0; f < n && rs_vt(r, s) != vt; ++f) emu_frame_blind(s, 0);
	return rs_vt(r, s) == vt;
}
/* up to n frames until the picture has held still for 3 frames (a screen
 * fades in over a few): the same picture 4 times running */
static bool rs_settle(Emu* s, int n) {
	int still = 0;
	emu_frame(s, 0);
	held_still(s, true, &still, 4);
	for (int f = 0; f < n; ++f) {
		emu_frame(s, 0);
		if (held_still(s, true, &still, 4)) return true;
	}
	return false;
}
/* a menu (`m`, read from the battle object's +0x5C or +0x60) moved to item
 * `want` */
static bool rs_menu_to(Emu* s, uint32_t m, int want) {
	for (int i = 0; i < 16 && emu_read16(s, m + 0x10) != want; ++i) {
		rs_tap(s, emu_read16(s, m + 0x10) < want ? K_DOWN : K_UP);
		if (emu_cancelled(s)) return false;
	}
	return emu_read16(s, m + 0x10) == want;
}
static void rs_copy(Emu* s, uint32_t* out, int w, int h) {
	for (int y = 0; y < h && y < GBA_H; ++y)
		for (int x = 0; x < w && x < GBA_W; ++x) out[y * w + x] = emu_fb(s)[y * GBA_W + x] | 0xFF000000;
}
/* the page as drawn, without BG1: the D-pad marks in its top corners that
 * turn the pages (RS-3), BG1's only tiles there. */
static void rs_copy_page(Emu* s, uint32_t* out, int w, int h) {
	/* (the renderer takes the layers on as the display registers are
	 * written: a state saved and loaded again writes them all) */
	size_t sz = emu_state_size(s);
	void* st = malloc(sz);
	if (!st || !emu_state_save(s, st)) {
		free(st);
		rs_copy(s, out, w, h);
		return;
	}
	emu_layers(s, 0x1D);
	emu_state_load(s, st);
	emu_frame(s, 0);
	rs_copy(s, out, w, h);
	emu_layers(s, 0x1F);
	emu_state_load(s, st);
	free(st);
}
/* RS-3: A on the soldier, Status (the action menu's last item but one),
 * then its pages: Equipment, Attributes (RIGHT), Skills (RIGHT) */
static const char* rs_status(const RsRelease* r, Emu* s, uint32_t* const* out, int max, int* nOut, int w, int h) {
	aw_run(s, K_A, 2);
	if (!rs_wait_vt(r, s, r->action, 30)) return "the action menu didn't open";
	/* (the menu's own object is set up a frame or two after the class
	 * changes) */
	uint32_t m = 0;
	int n = 0;
	for (int f = 0; f < 20; ++f) {
		m = emu_read32(s, emu_read32(s, r->top) + 0x5C);
		n = rs_ewram(m) ? emu_read16(s, m + 0x0C) : 0;
		if (n >= 3 && n <= 16) break;
		emu_frame_blind(s, 0);
	}
	if (!rs_ewram(m)) return "no action menu";
	if (n < 3 || n > 16) return "not an action menu";
	if (!rs_menu_to(s, m, n - 2)) return "the menu's cursor didn't move";
	aw_run(s, K_A, 2);
	if (!rs_wait_vt(r, s, r->status, 30)) return "the Status didn't open";
	if (!rs_settle(s, 40)) return "the Status didn't settle";
	if (emu_cancelled(s)) return "called off";
	int pages = max < 3 ? max : 3;
	rs_copy_page(s, out[0], w, h);
	for (int k = 1; k < pages; ++k) {
		aw_run(s, K_RIGHT, 2);
		aw_run(s, 0, 4);
		if (!rs_settle(s, 40)) return "a page didn't settle";
		if (rs_vt(r, s) != r->status) return "the Status closed";
		if (emu_cancelled(s)) return "called off";
		rs_copy_page(s, out[k], w, h);
	}
	*nOut = pages;
	return NULL;
}
/* RS-4: START, Objectives (its fifth item, in every language; the class
 * of the screen it opens says it was) */
static const char* rs_objectives(const RsRelease* r, Emu* s, uint32_t* out, int w, int h) {
	aw_run(s, K_START, 2);
	if (!rs_wait_vt(r, s, r->start, 30)) return "START's menu didn't open";
	uint32_t m = 0;
	for (int f = 0; f < 20; ++f) {
		m = emu_read32(s, emu_read32(s, r->top) + 0x60);
		if (rs_ewram(m) && emu_read16(s, m + 0x0C) > RS_OBJECTIVES_ITEM && emu_read16(s, m + 0x0C) <= 8) break;
		emu_frame_blind(s, 0);
	}
	if (!rs_ewram(m)) return "no START menu";
	if (emu_read16(s, m + 0x0C) <= RS_OBJECTIVES_ITEM) return "no Objectives in START's menu";
	if (!rs_menu_to(s, m, RS_OBJECTIVES_ITEM)) return "the menu's cursor didn't move";
	aw_run(s, K_A, 2);
	if (!rs_wait_vt(r, s, r->objectives, 30)) return "the Objectives didn't open";
	if (!rs_settle(s, 40)) return "the Objectives didn't settle";
	if (emu_cancelled(s)) return "called off";
	rs_copy(s, out, w, h);
	return NULL;
}
static const char* rs_compose_for(const RsRelease* r, Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	int max = *nOut;
	*nOut = 1;
	*step = 150; /* 2.5 seconds a page */
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (rs_mode(r, s) != RS_FIELD) return "not the field";
	/* (a training mission's instructions: the game waits for what they
	 * ask, RS-7) */
	if (rs_green_box(s)) return "a training box is up";
	return rs_subject(r, s) == RS_OBJ_KEY ? rs_objectives(r, s, out[0], w, h) : rs_status(r, s, out, max, nOut, w, h);
}
static const char* rs_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	return rs_compose_for(&rsUsa, s, state, out, nOut, step, w, h);
}
static const char* rs_compose_eur(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	return rs_compose_for(&rsEur, s, state, out, nOut, step, w, h);
}

/* ---------------------------------------------------------- Shin Megami Tensei I and II
 *
 * docs/games/shin-megami-tensei.md, docs/games/shin-megami-tensei-2.md.
 * Walking about, the second screen is the automap, taller than the game's
 * window of it (SMT-8; below).
 *
 * Shin Megami Tensei (Japan, and Gymzatan's translation of it): the game's
 * mode byte (0 title and file lists, 1 walking, 0xA the command bar and START
 * menu, 0x10 the map, 0x15 a fight, 0x19 the name entry), the party's place
 * (x, y; the facing 0 N, 1 E, 2 S, 3 W) and the area's number */
#define SMT_MODE   0x03004470
#define SMT_FACING 0x03004472
#define SMT_X      0x03004482
#define SMT_Y      0x03004484
#define SMT_AREA   0x030044EC
/* the automap's scroll: steps from where it opened (UP +1, DOWN -1, 8 rows
 * each; signed, 32 bits) */
#define SMT_SCROLL 0x0200BFCC
/* Shin Megami Tensei II: the same engine, its state 0xE0 bytes further on
 * (the area 0x128) and the scroll 0x2000 */
#define SMT2_MODE   0x03004550
#define SMT2_FACING 0x03004552
#define SMT2_X      0x03004562
#define SMT2_Y      0x03004564
#define SMT2_AREA   0x03004614
#define SMT2_SCROLL 0x0200DFCC

/* the addresses the automap's code reads, per game of this engine, and the
 * sprites left out of its pictures */
typedef struct {
	uint32_t mode, facing, x, y, scroll;
	SpriteRule hide[1];
	int nHide;
} SmtGame;
static const SmtGame smt1 = { .mode = SMT_MODE, .facing = SMT_FACING, .x = SMT_X, .y = SMT_Y, .scroll = SMT_SCROLL };
/* the second game draws a scroll arrow above and below the compass's column
 * while the floor is taller than the window (8x8 sprites, tiles 79 and 80, at
 * (200, 48) and (200, 72)): prompts for the game's own window, put twice and
 * in the wrong places on a map taller than it, so left out (SMT2-3) */
static const SmtGame smt2 = { .mode = SMT2_MODE, .facing = SMT2_FACING, .x = SMT2_X, .y = SMT2_Y, .scroll = SMT2_SCROLL,
                              .hide = { { 196, 40, 204, 80, 79, 80, -1, 0x1, 0, 0 } }, .nHide = 1 };

/* The second screen is the automap taller than the game's window of it: its view
 * (rows 0-87 of the screen, between the side bars) scrolled with the game's
 * own UP and DOWN on the hidden copy, the pieces put together by the
 * counter above, over the game's own backdrop (SMT-8).
 *
 * The screen's layers: BG3 the backdrop (blue grid, side bars, the party's
 * panels), BG2 the map itself, BG1 the compass's box, BG0 the floor's name
 * bar, sprites the map's markers (the party, the doors...) and all the text.
 * So a view with the layers BG2, BG3 and sprites on, minus the backdrop
 * (BG3 alone), is the map and its markers, nothing else. */
#define SMT_H      160  /* the picture's rows: a GBA screen, as the overlay's window is */
#define SMT_VIEW   88   /* the game's view: rows 0..87 */
#define SMT_AREA_H 145  /* the picture's map part; the floor's name bar (15 rows) under it */
#define SMT_ABOVE  29   /* rows above the game's own view (57 more to share with below) */
#define SMT_STEPS  4

static int32_t smt_scroll(Emu* s, const SmtGame* g) { return (int32_t)emu_read32(s, g->scroll); }

/* the pixel at (x, y) is this colour (0xRRGGBB), give or take */
static bool smt_px(const uint32_t* fb, int x, int y, uint32_t rgb) {
	uint32_t c = fb[y * GBA_W + x];
	int r = c & 0xFF, g = (c >> 8) & 0xFF, b = (c >> 16) & 0xFF;
	return abs(r - (int)((rgb >> 16) & 0xFF)) <= 8 && abs(g - (int)((rgb >> 8) & 0xFF)) <= 8 && abs(b - (int)(rgb & 0xFF)) <= 8;
}

static void smt_layers(Emu* s, void* st, unsigned mask, uint32_t* dst);

/* the picture's view (map, markers and backdrop) the same twice running,
 * `gap` frames apart, after `wait` frames in which it can't be done yet:
 * drawn to the end, the markers at their places (they lagged a step behind
 * the map when a press came in mid-step) */
static bool smt_settle(Emu* s, void* st, uint32_t* a, uint32_t* b, int wait, int gap) {
	int same = 0;
	for (int i = 0; i < wait; ++i) emu_frame_blind(s, 0);
	for (int f = 0; f < 40 && same < 2; ++f) {
		if (f) for (int i = 0; i < gap; ++i) emu_frame_blind(s, 0);
		smt_layers(s, st, 0x1C, f & 1 ? a : b);
		if (f > 0 && !memcmp(a, b, (size_t)SMT_VIEW * GBA_W * sizeof(uint32_t))) ++same;
		else same = 0;
	}
	return same >= 2;
}

/* L from the first-person view, and the map drawn to its last tile: the map
 * layer (and the backdrop) the same twice running, 8 frames apart. (The game
 * draws it over about 52 frames, later when the press came in mid-step, so a
 * fixed wait gave half-drawn maps.) `st` is the state buffer, `a` and `b`
 * two spare frames. */
static const char* smt_open(Emu* s, const SmtGame* g, const void* state, void* st, uint32_t* a, uint32_t* b) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame_blind(s, 0);
	if (emu_read8(s, g->mode) != 0x01) return "not walking";
	/* a step or a turn still going on is let finish first (the copy gets no
	 * keys): the position and facing the same for 20 frames. Opened mid-step
	 * the markers moved between one piece and the next. */
	{
		uint32_t at = 0;
		int still = 0;
		for (int f = 0; f < 90 && still < 20; ++f) {
			emu_frame_blind(s, 0);
			uint32_t now = emu_read16(s, g->x) | (uint32_t)emu_read16(s, g->y) << 16 | (uint32_t)emu_read8(s, g->facing) << 8;
			still = f > 0 && now == at ? still + 1 : 0;
			at = now;
		}
		if (still < 20 || emu_read8(s, g->mode) != 0x01) return "not standing still";
	}
	for (int i = 0; i < 4; ++i) emu_frame_blind(s, K_L);
	/* nothing by 20 frames: no automap here (the first dungeon, before the
	 * app; a town): a quick failure (SMT-4) */
	int f = 0;
	while (f < 20 && emu_read8(s, g->mode) != 0x10) emu_frame_blind(s, 0), ++f;
	if (emu_read8(s, g->mode) != 0x10) return "map button did nothing";
	if (!smt_settle(s, st, a, b, 36, 4)) return "map did not finish drawing";
	emu_frame(s, 0);
	if (!smt_px(emu_fb(s), 216, 98, 0x73738C)) return "map screen did not appear";
	return NULL;
}

/* one step of the scroll, key UP or DOWN: pressed until the game's counter
 * moves (a press during the last step's slide is lost), then 12 frames for
 * the slide to end; false at the end of the map's scroll */
static bool smt_step(Emu* s, const SmtGame* g, uint32_t key, void* st, uint32_t* a, uint32_t* b) {
	int32_t before = smt_scroll(s, g);
	for (int tries = 0; tries < 3; ++tries) {
		for (int i = 0; i < 4; ++i) emu_frame_blind(s, key);
		for (int i = 0; i < 24 && smt_scroll(s, g) == before; ++i) emu_frame_blind(s, 0);
		if (smt_scroll(s, g) != before) return smt_settle(s, st, a, b, 10, 3);
	}
	return false;
}

/* what the screen shows with only the layers in `mask` drawn, from the state
 * as it is (taken and put back) */
static void smt_layers(Emu* s, void* st, unsigned mask, uint32_t* dst) {
	emu_state_save(s, st);
	emu_layers(s, mask);
	emu_state_load(s, st);
	emu_frame(s, 0);
	memcpy(dst, emu_fb(s), (size_t)GBA_W * GBA_H * sizeof(uint32_t));
	emu_layers(s, 0x1F);
	emu_state_load(s, st);
}

static const char* smt_compose_for(const SmtGame* g, Emu* s, const void* state, uint32_t* out, int w, int h) {
	const size_t n = (size_t)GBA_W * GBA_H;
	if (w != GBA_W || h != SMT_H) return "wrong picture size";
	void* st = malloc(emu_state_size(s)), *opened = malloc(emu_state_size(s));
	uint32_t* fr = malloc((2 + 1 + 2 * SMT_STEPS + 2) * n * sizeof(uint32_t));
	if (!st || !opened || !fr) { free(st); free(opened); free(fr); return "out of memory"; }
	uint32_t *full = fr, *back = fr + n, *views = fr + 2 * n; /* views[k]: shift[k] rows */
	uint32_t *sa = fr + (3 + 2 * SMT_STEPS) * n, *sb = sa + n; /* spare */
	int shift[1 + 2 * SMT_STEPS], nv = 0;
	if (g->nHide) emu_hide_sprites(s, g->hide, g->nHide);
	const char* err = smt_open(s, g, state, st, sa, sb);
	if (!err) {
		int32_t c0 = smt_scroll(s, g);
		emu_state_save(s, opened); /* the map as it opened, for the way down */
		smt_layers(s, st, 0x1F, full);
		smt_layers(s, st, 0x08, back);
		smt_layers(s, st, 0x1C, views), shift[nv++] = 0;
		for (int k = 1; k <= SMT_STEPS && smt_step(s, g, K_UP, st, sa, sb); ++k) {
			smt_layers(s, st, 0x1C, views + (size_t)nv * n);
			shift[nv++] = 8 * (smt_scroll(s, g) - c0);
		}
		/* back to the start, and as far down */
		if (!emu_state_load(s, opened)) err = "state load failed";
		for (int k = 1; !err && k <= SMT_STEPS && smt_step(s, g, K_DOWN, st, sa, sb); ++k) {
			smt_layers(s, st, 0x1C, views + (size_t)nv * n);
			shift[nv++] = 8 * (smt_scroll(s, g) - c0);
		}
	}
	if (!err && emu_cancelled(s)) err = "cancelled";
	if (!err) {
		/* the backdrop: the game's own rows 0-87, and past them its top band
		 * (rows 0-7, the grid's cells are 8 rows) repeated above and its
		 * bottom band (rows 80-87) repeated below */
		for (int t = 0; t < SMT_AREA_H; ++t) {
			int r = t - SMT_ABOVE;
			if (r < 0) r = ((r % 8) + 8) % 8;
			else if (r >= SMT_VIEW) r = 80 + (r - SMT_VIEW) % 8;
			memcpy(&out[t * w], &back[r * GBA_W], GBA_W * sizeof(uint32_t));
		}
		/* the map, and its markers: the 8x8 tiles of each view with a pixel
		 * that isn't blue-dominant (the map's greens and teals, the markers),
		 * where they differ from the backdrop. The map layer's empty tiles are
		 * the backdrop's own grid, wrapped round from other rows, in shades
		 * all blue-dominant. The compass's corner is left to the compass. */
		for (int k = 0; k < nv; ++k) {
			const uint32_t* v = views + (size_t)k * n;
			for (int cy = 0; cy < SMT_VIEW / 8; ++cy) {
				for (int cx = 0; cx < GBA_W / 8; ++cx) {
					bool map = false;
					for (int y = 0; y < 8 && !map; ++y) {
						for (int x = 0; x < 8; ++x) {
							uint32_t c = v[(cy * 8 + y) * GBA_W + cx * 8 + x];
							if (((c >> 8) & 0xFF) >= ((c >> 16) & 0xFF) && c != back[(cy * 8 + y) * GBA_W + cx * 8 + x]) { map = true; break; }
						}
					}
					if (!map) continue;
					for (int y = 0; y < 8; ++y) {
						int r = cy * 8 + y, t = r - shift[k] + SMT_ABOVE;
						if (t < 0 || t >= SMT_AREA_H) continue;
						for (int x = cx * 8; x < cx * 8 + 8; ++x) {
							if (x >= 182 && x < 223 && r >= 3 && r < 42) continue;
							uint32_t c = v[r * GBA_W + x];
							if (c != back[r * GBA_W + x]) out[t * w + x] = c;
						}
					}
				}
			}
		}
		/* the compass, at the top; the floor's name under the map */
		for (int r = 4; r <= 40; ++r) memcpy(&out[r * w + 183], &full[r * GBA_W + 183], 39 * sizeof(uint32_t)); /* its box, exactly */
		for (int r = 0; r < SMT_H - SMT_AREA_H; ++r) memcpy(&out[(SMT_AREA_H + r) * w], &full[(SMT_VIEW + 2 + r) * GBA_W], GBA_W * sizeof(uint32_t));
	}
	if (g->nHide) emu_hide_sprites(s, NULL, 0);
	free(st);
	free(opened);
	free(fr);
	return err;
}
static const char* smt_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	return smt_compose_for(&smt1, s, state, out, w, h);
}
static const char* smt2_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	return smt_compose_for(&smt2, s, state, out, w, h);
}

/* ---------------------------------------------------------------- Breath of Fire
 *
 * docs/games/breath-of-fire.md. On the overworld the second screen is the
 * world map START opens there (BOF-3); everywhere else it's SELECT's menu
 * as a party overview, without its command list (BOF-4); both opened on the
 * hidden copy at every refresh. Battles, the title and its intro: the logo
 * (BOF-2, BOF-5); where neither key opens anything the last picture stays
 * (BOF-6). All four releases (ABFE, ABFP, ABFJ, ABFX) draw the same
 * screens in the same places, so nothing here reads the game's memory:
 * what the game is showing comes from the display's registers.
 *   display (DISPCNT)  0x1200 the intro and title (BG1 and sprites), 0x1F00
 *                      walking about and the menus, 0x3F00 a battle (window 0
 *                      on too), 0x1401 the map (mode 1)
 *   BG0CNT             0x4405 walking about, 0x0008 the menus (SELECT's
 *                      pages, the file menu, shops)
 */
#define BOF_DISP_TITLE 0x1200
#define BOF_DISP_FIELD 0x1F00
#define BOF_DISP_BATTLE 0x3F00
#define BOF_DISP_MAP 0x1401
#define BOF_BG0_FIELD 0x4405
#define BOF_BG0_MENU 0x0008
/* 1 on the title and its intro and in a battle: the logo (BOF-2, BOF-5) */
#define BOF_V_LOGO 0xF0000090
/* which screen it is, for a quick refresh when it changes: 1 walking about,
 * 2 a menu, 3 the map, 4 the title or a battle, 0 anything else (fades) */
#define BOF_V_SCREEN 0xF0000091
/* the party overview, faded in: the white of the frame between the place's
 * window and the gold's (only the first page of SELECT's menu has it), and
 * the frames of the command window and the top (x, y, 0xRRGGBB) */
static const int bofParty[][3] = { { 160, 2, 0xFFF9E7 }, { 160, 4, 0xFFFFE7 }, { 160, 8, 0xFFFFEA },
                                   { 159, 4, 0xF0D2AC }, { 48, 60, 0xFFF9E7 }, { 120, 0, 0xFFFFED } };
/* the party window's left edge (the command list is to its left) */
#define BOF_PARTY_X 47

/* The last party overview taken (BOF-5; Breath of Fire II's, BOF2-4): a
 * battle shows it, as the overview can't be opened there, and the map's
 * capture takes one too. Forgotten on the title (the live side's probe) and
 * as a game starts or ends (composers_forget). */
typedef struct {
	uint32_t* px;
	int w, h;
	volatile bool ok;
} BofKept;
static BofKept bofKept;
static void bof_keep(BofKept* k, const uint32_t* out, int w, int h) {
	if (!k->px || k->w != w || k->h != h) {
		k->ok = false;
		free(k->px);
		k->px = malloc((size_t)w * h * sizeof(uint32_t));
		k->w = w, k->h = h;
	}
	if (!k->px) return;
	memcpy(k->px, out, (size_t)w * h * sizeof(uint32_t));
	k->ok = true;
}
/* the kept overview into out, if there is one of this size */
static bool bof_kept(const BofKept* k, uint32_t* out, int w, int h) {
	if (!k->ok || k->w != w || k->h != h) return false;
	memcpy(out, k->px, (size_t)w * h * sizeof(uint32_t));
	return true;
}
/* the party window (from x0 to the screen's right edge: the command list,
 * left of it, left out) in the middle of out, black round it (BOF-4,
 * BOF2-3) */
static void bof_window(Emu* s, int x0, uint32_t* out, int w, int h) {
	const uint32_t* fb = emu_fb(s);
	int cw = GBA_W - x0, left = (w - cw) / 2;
	for (int y = 0; y < h; ++y)
		for (int x = 0; x < w; ++x) out[y * w + x] = y < GBA_H && x >= left && x < left + cw ? fb[y * GBA_W + x0 + x - left] : 0xFF000000;
}
/* a picture's worth of scratch, for the overview the map's capture takes
 * after it (both games: captures run one at a time) */
static uint32_t* bof_scratch(int w, int h) {
	static uint32_t* scratch;
	static int scratchN;
	if (scratchN < w * h) {
		free(scratch);
		scratch = malloc((size_t)w * h * sizeof(uint32_t));
		scratchN = scratch ? w * h : 0;
	}
	return scratch;
}

static uint32_t bof_virt(Emu* e, uint32_t addr) {
	uint16_t disp = emu_io16(e, 0x00);
	/* the logo on the title, which also forgets the party overview kept for battles
	 * (BOF-5); a battle is taken like the field (the kept overview) */
	if (addr == BOF_V_LOGO) {
		if (disp == BOF_DISP_TITLE) bofKept.ok = false;
		return disp == BOF_DISP_TITLE;
	}
	if (addr != BOF_V_SCREEN) return 0;
	if (disp == BOF_DISP_FIELD) return emu_io16(e, 0x08) == BOF_BG0_MENU ? 2 : emu_io16(e, 0x08) == BOF_BG0_FIELD ? 1 : 0;
	return disp == BOF_DISP_MAP ? 3 : disp == BOF_DISP_TITLE || disp == BOF_DISP_BATTLE ? 4 : 0;
}

static bool bof_bright(Emu* s) {
	const uint32_t* fb = emu_fb(s);
	for (int i = 0; i < GBA_W * GBA_H; ++i) {
		uint32_t c = fb[i];
		if ((c & 0xFF) > 0xC0 || ((c >> 8) & 0xFF) > 0xC0 || ((c >> 16) & 0xFF) > 0xC0) return true;
	}
	return false;
}

static bool bof_party_up(Emu* s) {
	return emu_io16(s, 0x00) == BOF_DISP_FIELD && ff_probes(s, bofParty, COUNT(bofParty));
}

/* runs until the picture has been still for 3 looks 4 frames apart (the
 * same at 4 looks running), up on the screen asked for (the map, or the
 * party overview) and not black (the map fades out and in again as it
 * opens); false if it never was */
static bool bof_settled(Emu* s, bool map, int n) {
	int still = 0;
	for (int f = 0; f < n; f += 4) {
		aw_run(s, 0, 4);
		if (emu_cancelled(s)) return false;
		bool up = map ? emu_io16(s, 0x00) == BOF_DISP_MAP : bof_party_up(s);
		if (held_still(s, up && bof_bright(s), &still, 4)) return true;
	}
	return false;
}

/* the party overview, from SELECT's menu (B first, as often as it takes to leave one
 * of its pages or a conversation: BOF-6, BOF-7) */
static const char* bof_party(Emu* s, bool menuOpen, uint32_t* out, int w, int h) {
	bool up = bof_party_up(s);
	if (!up && menuOpen) {
		for (int f = 0; f < 150 && !up; f += 2) aw_run(s, 0, 2), up = bof_party_up(s);
	}
	for (int tries = 0, n = menuOpen ? 3 : 2; tries < n && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
			up = bof_party_up(s);
			if (up) break;
		}
		aw_run(s, K_SELECT, 4);
		for (int f = 0; f < 150 && !up; f += 2) aw_run(s, 0, 2), up = bof_party_up(s);
		if (emu_cancelled(s)) return "called off";
	}
	if (!up) return "the menu didn't open"; /* (BOF-6) */
	if (!bof_settled(s, false, 120)) return "the menu didn't settle";
	if (!bof_party_up(s)) return "the menu closed";
	bof_window(s, BOF_PARTY_X, out, w, h);
	bof_keep(&bofKept, out, w, h);
	return NULL;
}


static bool bofMapShown;
static const char* bof_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	bofMapShown = false;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	uint16_t disp = emu_io16(s, 0x00);
	if (disp == BOF_DISP_TITLE) return "not walking about";
	/* a battle: the overview kept from before it (BOF-5) */
	if (disp == BOF_DISP_BATTLE) return bof_kept(&bofKept, out, w, h) ? NULL : "no party overview yet";
	/* the map open in the game: back to the field with B (BOF-7), which
	 * fades out and in again */
	bool wasMap = disp == BOF_DISP_MAP;
	if (wasMap) {
		aw_run(s, K_B, 4);
		for (int f = 0; f < 240 && !(emu_io16(s, 0x00) == BOF_DISP_FIELD && emu_io16(s, 0x08) == BOF_BG0_FIELD); f += 2) aw_run(s, 0, 2);
		if (emu_io16(s, 0x00) != BOF_DISP_FIELD) return "the map didn't close";
		aw_run(s, 0, 10);
	}
	bool menuOpen = emu_io16(s, 0x00) == BOF_DISP_FIELD && emu_io16(s, 0x08) == BOF_BG0_MENU;
	/* the world map: START, on the overworld (BOF-3); not with the map or
	 * a menu open in the game (BOF-7) */
	if (!wasMap && !menuOpen) {
		aw_run(s, K_START, 4);
		for (int f = 0; f < 90 && emu_io16(s, 0x00) != BOF_DISP_MAP; f += 2) aw_run(s, 0, 2);
		if (emu_io16(s, 0x00) == BOF_DISP_MAP) {
			if (!bof_settled(s, true, 300)) return "the map didn't settle";
			for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
			/* and the overview, for a battle that starts while the map is up
			 * (BOF-5): B, then SELECT; the map stays as it is if it fails */
			uint32_t* scratch = bof_scratch(w, h);
			aw_run(s, K_B, 4);
			for (int f = 0; f < 240 && !(emu_io16(s, 0x00) == BOF_DISP_FIELD && emu_io16(s, 0x08) == BOF_BG0_FIELD); f += 2) aw_run(s, 0, 2);
			if (scratch && !emu_cancelled(s) && emu_io16(s, 0x00) == BOF_DISP_FIELD) {
				aw_run(s, 0, 10);
				bof_party(s, false, scratch, w, h);
			}
			bofMapShown = !emu_cancelled(s);
			return NULL;
		}
	}
	if (emu_cancelled(s)) return "called off";
	return bof_party(s, menuOpen, out, w, h);
}
static const char* bof_pages(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	*n = 1, *step = 1;
	const char* err = bof_compose(s, state, out[0], w, h);
	if (!err && bofMapShown && bof_kept(&bofKept, out[1], w, h)) *n = 2; /* (HELD view: the overview kept for battles) */
	return err;
}

/* ---------------------------------------------------------------- Breath of Fire II
 *
 * docs/games/breath-of-fire-ii.md. The second screen is SELECT's menu as a
 * party overview, without its command list (BOF2-3), opened on the hidden copy at
 * every refresh. Battles: the last overview taken (BOF2-4); the title and its intro:
 * the logo (BOF2-2); where SELECT opens nothing the last picture stays (BOF2-5).
 * The three releases (AB2E, AB2P, AB2J) draw the same screens in the same places,
 * so nothing here reads the game's memory: what the game is showing comes from the
 * background layers' control registers (the display register changes with the map).
 *   BG0CNT  0x1C03 the title, its demo and the intro's story text, 0x4405 walking
 *           about (and a conversation, and START's world map), 0x4205 the overworld, 0x0008 the camp menu and its pages (and
 *           the file menu and the set-up screens), 0x020C a battle
 */
#define BOF2_BG0_TITLE 0x1C03
#define BOF2_BG0_FIELD 0x4405
/* the overworld: the same menu opens there (BOF2-3) */
#define BOF2_BG0_WORLD 0x4205
#define BOF2_BG0_MENU 0x0008
#define BOF2_BG0_BATTLE 0x020C
/* BG3CNT: the world map START opens (BOF2-3); walking about has 0x4207 */
#define BOF2_BG3_MAP 0x4204
/* 1 on the title (BOF2-2) */
#define BOF2_V_LOGO 0xF0000090
/* which screen it is, for a quick refresh when it changes: 1 walking about, 2 a menu,
 * 3 a battle, 4 the title, 5 the overworld, 6 the world map
 * open in the game, 0 anything else (fades, the intro) */
#define BOF2_V_SCREEN 0xF0000091
/* the party overview, faded in: the frame of the zenny's window at the top (x, y,
 * 0xRRGGBB), which only the first page of the menu has */
static const int bof2Party[][3] = { { 159, 4, 0xB7A5B9 }, { 159, 8, 0xD0B0B4 }, { 159, 12, 0xD0B0B4 },
                                    { 160, 4, 0xF5F2F6 }, { 160, 8, 0xFFFEF5 }, { 160, 10, 0xFFFFFB } };
/* the party window's left edge (the command list is to its left) */
#define BOF2_PARTY_X 48

/* the last party overview taken (BOF2-4; Breath of Fire's BofKept) */
static BofKept bof2Kept;

static uint32_t bof2_virt(Emu* e, uint32_t addr) {
	uint16_t bg0 = emu_io16(e, 0x08);
	/* the logo on the title, which also forgets the party overview kept for battles
	 * (BOF2-4) */
	if (addr == BOF2_V_LOGO) {
		if (bg0 == BOF2_BG0_TITLE) bof2Kept.ok = false;
		return bg0 == BOF2_BG0_TITLE;
	}
	if (addr != BOF2_V_SCREEN) return 0;
	if (bg0 == BOF2_BG0_FIELD) return emu_io16(e, 0x0E) == BOF2_BG3_MAP ? 6 : 1;
	return bg0 == BOF2_BG0_WORLD ? 5 : bg0 == BOF2_BG0_MENU ? 2 : bg0 == BOF2_BG0_BATTLE ? 3 : bg0 == BOF2_BG0_TITLE ? 4 : 0;
}

static bool bof2_party_up(Emu* s) {
	return emu_io16(s, 0x08) == BOF2_BG0_MENU && ff_probes(s, bof2Party, COUNT(bof2Party));
}

/* runs until the picture has been still for 3 looks 4 frames apart, with the overview up
 * and not black (the menu fades in); false if it never was */
static bool bof2_settled(Emu* s, int n) {
	/* only the party window is compared: the icon above the command list moves */
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return false; /* (no memory for it: issue #140) */
	int still = 0;
	memset(last, 0, (sizeof(uint32_t) * (GBA_W * GBA_H)));
	for (int f = 0; f < n && still < 3; f += 4) {
		aw_run(s, 0, 4);
		if (emu_cancelled(s)) return false;
		bool same = true;
		for (int y = 0; y < GBA_H && same; ++y) same = !memcmp(last + y * GBA_W + BOF2_PARTY_X, emu_fb(s) + y * GBA_W + BOF2_PARTY_X, (GBA_W - BOF2_PARTY_X) * sizeof(uint32_t));
		still = bof2_party_up(s) && same && bof_bright(s) ? still + 1 : 0;
		memcpy(last, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	return still >= 3;
}

/* the world map START opens on the overworld: up when BG3 has the map's setup; it fades in
 * (the top left corner, sea, stops changing) and then only its marker pulses and the towns
 * twinkle */
static bool bof2_map_up(Emu* s) {
	return emu_io16(s, 0x0E) == BOF2_BG3_MAP;
}

/* the marker (a dark disc) grows and shrinks over about 24 frames; its pixels are the
 * darker ones the map otherwise has none of */
static int bof2_dark(const uint32_t* fb) {
	int n = 0;
	for (int i = 0; i < GBA_W * GBA_H; ++i) {
		uint32_t c = fb[i];
		uint32_t a = c & 0xFF, b = (c >> 8) & 0xFF, d = (c >> 16) & 0xFF;
		uint32_t mx = a > b ? a : b;
		if (d > mx) mx = d;
		n += mx < 0x80 && mx > 0x20;
	}
	return n;
}

/* the map once faded in, with the marker at its largest over a cycle (BOF2-3): into out
 * (w by h, the game's 240 by 160); false if it never faded in */
static bool bof2_map_take(Emu* s, uint32_t* out, int w, int h) {
	BIG(uint32_t, best, GBA_W * GBA_H);
	if (!best) return false; /* (no memory for it: issue #140) */
	uint32_t corner = 0;
	int still = 0;
	for (int f = 0; f < 300 && still < 3; f += 4) {
		aw_run(s, 0, 4);
		if (emu_cancelled(s)) return false;
		still = bof2_map_up(s) && emu_fb(s)[0] == corner && corner != 0xFF000000 ? still + 1 : 0;
		corner = emu_fb(s)[0];
	}
	if (still < 3) return false;
	int bestDark = -1;
	for (int f = 0; f < 40; f += 4) {
		aw_run(s, 0, 4);
		if (emu_cancelled(s) || !bof2_map_up(s)) return false;
		int d = bof2_dark(emu_fb(s));
		if (d > bestDark) bestDark = d, memcpy(best, emu_fb(s), (sizeof(uint32_t) * (GBA_W * GBA_H)));
	}
	for (int y = 0; y < h; ++y) {
		for (int x = 0; x < w; ++x) out[y * w + x] = y < GBA_H && x < GBA_W ? best[y * GBA_W + x] : 0xFF000000;
	}
	return true;
}

/* the party overview, from SELECT's menu (B first, as often as it takes to leave one of its
 * pages or a conversation: BOF2-5, BOF2-6) */
static const char* bof2_party(Emu* s, bool menuOpen, uint32_t* out, int w, int h) {
	bool up = bof2_party_up(s);
	if (!up && menuOpen) {
		for (int f = 0; f < 150 && !up; f += 2) aw_run(s, 0, 2), up = bof2_party_up(s);
	}
	for (int tries = 0, n = menuOpen ? 3 : 2; tries < n && !up; ++tries) {
		if (tries) {
			aw_run(s, K_B, 4);
			aw_run(s, 0, 40);
			up = bof2_party_up(s);
			if (up) break;
		}
		aw_run(s, K_SELECT, 4);
		for (int f = 0; f < 150 && !up; f += 2) aw_run(s, 0, 2), up = bof2_party_up(s);
		if (emu_cancelled(s)) return "called off";
	}
	if (!up) return "the menu didn't open"; /* (BOF2-5) */
	if (!bof2_settled(s, 120)) return "the menu didn't settle";
	if (!bof2_party_up(s)) return "the menu closed";
	bof_window(s, BOF2_PARTY_X, out, w, h);
	bof_keep(&bof2Kept, out, w, h);
	return NULL;
}

static bool bof2MapShown;
static const char* bof2_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	bof2MapShown = false;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	uint16_t bg0 = emu_io16(s, 0x08);
	/* a battle: the overview kept from before it (BOF2-4) */
	if (bg0 == BOF2_BG0_BATTLE) return bof_kept(&bof2Kept, out, w, h) ? NULL : "no party overview yet";
	/* the title, the intro and the like (BOF2-2) press nothing */
	if (bg0 != BOF2_BG0_FIELD && bg0 != BOF2_BG0_WORLD && bg0 != BOF2_BG0_MENU) return "not walking about";
	/* the world map open in the game: back to the field with B (BOF2-6), which fades out
	 * and in again, then the overview as for a menu */
	if (bg0 == BOF2_BG0_FIELD && bof2_map_up(s)) {
		aw_run(s, K_B, 4);
		for (int f = 0; f < 240 && bof2_map_up(s); f += 2) aw_run(s, 0, 2);
		if (bof2_map_up(s)) return "the map didn't close";
		for (int f = 0; f < 240 && emu_io16(s, 0x08) != BOF2_BG0_FIELD && emu_io16(s, 0x08) != BOF2_BG0_WORLD; f += 2) aw_run(s, 0, 2);
		aw_run(s, 0, 10);
		return bof2_party(s, false, out, w, h);
	}
	/* the overworld: the world map, START (BOF2-3), where the game opens it; where it opens
	 * nothing, or in the camp menu, the overview */
	if (bg0 == BOF2_BG0_WORLD) {
		/* the game ignores START between two steps of the party's walk: the copy gets no
		 * keys, so it finishes the step first */
		aw_run(s, 0, 24);
		aw_run(s, K_START, 4);
		for (int f = 0; f < 150 && !bof2_map_up(s); f += 2) aw_run(s, 0, 2);
		if (bof2_map_up(s)) {
			if (!bof2_map_take(s, out, w, h)) return emu_cancelled(s) ? "called off" : "the map didn't settle";
			/* and the overview, for a battle that starts while the map is up (BOF2-4): B,
			 * then SELECT; the map stays as it is if it fails */
			uint32_t* scratch = bof_scratch(w, h);
			aw_run(s, K_B, 4);
			for (int f = 0; f < 240 && bof2_map_up(s); f += 2) aw_run(s, 0, 2);
			for (int f = 0; f < 240 && emu_io16(s, 0x08) != BOF2_BG0_WORLD; f += 2) aw_run(s, 0, 2);
			if (scratch && !emu_cancelled(s) && emu_io16(s, 0x08) == BOF2_BG0_WORLD) {
				aw_run(s, 0, 10);
				bof2_party(s, false, scratch, w, h);
			}
			bof2MapShown = !emu_cancelled(s);
			return NULL;
		}
		if (emu_cancelled(s)) return "called off";
	}
	return bof2_party(s, bg0 == BOF2_BG0_MENU, out, w, h);
}
static const char* bof2_pages(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	*n = 1, *step = 1;
	const char* err = bof2_compose(s, state, out[0], w, h);
	if (!err && bof2MapShown && bof_kept(&bof2Kept, out[1], w, h)) *n = 2; /* (HELD view: the overview kept for battles) */
	return err;
}

/* ------------------------------------------- The Legend of Zelda: The Minish Cap
 *
 * docs/games/zelda-the-minish-cap.md. The second screen is the game's Map
 * tab (START's menu, R twice from Items): the map of Hyrule, or a dungeon's
 * map in a dungeon (TMC-1, TMC-2). The same addresses in all three releases
 * (the decompilation's linker script, github.com/zeldaret/tmc):
 *   TMC_TASK  gMain's task: 0 the title, 1 the file select, 2 the game, 3 a
 *             game over, 4 the credits
 *   TMC_SUB   its substate in the game: 2 walking about, 7 a menu open (the
 *             menu is a subtask), 1 a room being loaded
 *   TMC_TAB   the menu's tab, the one last used (kept between openings, so
 *             it's set to the map before START): 1 Items, 2 Quest Status,
 *             4 the map of Hyrule, 5 a dungeon's map
 *   TMC_STEP  the menu's step: 2 open and idle (its fade-in done)
 *   TMC_META  the area's flags: bit 0 the overworld, bit 2 a dungeon
 *   TMC_MAPX / TMC_MAPY  Link's place on the map of Hyrule (pixels), only
 *             updated outdoors; the region the map marks is a box of
 *             gOverworldLocations on x >> 4, y >> 4
 *   TMC_ITEM_MAP  ITEM_MAP, bits 6-7 of this inventory byte: no Map tab
 *             without it */
#define TMC_TASK 0x03001002
#define TMC_SUB 0x03001004
#define TMC_TAB 0x02034491
#define TMC_STEP 0x020344A1
#define TMC_AREA 0x03000BF4 /* area, room (bytes) */
#define TMC_META 0x02033A90
#define TMC_MAPX 0x030010C0
#define TMC_MAPY 0x030010C2
#define TMC_ITEM_MAP 0x02002B43
#define TMC_V_LOGO 0xF00000C0  /* not in the game: the title, the file select, a game over, the credits (TMC-9) */
#define TMC_V_PLACE 0xF00000C1 /* the region of Hyrule, or a dungeon's room (TMC-6) */
#define TMC_FRAMES 16 /* the loop of frames recorded (the longest blink cycle is ~60 frames) */
#define TMC_FRAME_STEP 4

/* gOverworldLocations: the 17 regions of the map (the game takes the first
 * box a place is in; x and y in 16-pixel units) */
static const struct { uint8_t x0, y0, x1, y1; } tmc_regions[17] = {
	{ 0, 0, 62, 74 },    { 0, 75, 62, 104 },   { 0, 105, 62, 164 },  { 0, 165, 62, 197 },
	{ 63, 0, 92, 74 },   { 63, 75, 92, 134 },  { 63, 135, 92, 197 },
	{ 93, 0, 155, 44 },  { 93, 45, 155, 94 },  { 93, 95, 155, 154 }, { 93, 155, 155, 197 },
	{ 156, 0, 185, 74 }, { 156, 75, 200, 134 }, { 156, 135, 185, 197 },
	{ 186, 0, 248, 62 }, { 186, 63, 248, 134 }, { 186, 135, 248, 197 },
};

static uint32_t tmc_virt(Emu* e, uint32_t addr) {
	if (addr == TMC_V_LOGO) return emu_read8(e, TMC_TASK) != 2;
	if (addr != TMC_V_PLACE) return 0;
	/* before the map (TMC-4) the key says so: getting it takes a new picture */
	uint32_t noMap = ((emu_read8(e, TMC_ITEM_MAP) >> 6) & 3) == 0 ? 0x20000 : 0;
	/* a dungeon: its room (the floors are rooms too) */
	if (emu_read8(e, TMC_META) & 4) return noMap | 0x10000 | emu_read16(e, TMC_AREA);
	/* Hyrule: the region Link is in */
	unsigned x = emu_read16(e, TMC_MAPX) >> 4, y = emu_read16(e, TMC_MAPY) >> 4;
	for (size_t i = 0; i < COUNT(tmc_regions); ++i) {
		if (x >= tmc_regions[i].x0 && x <= tmc_regions[i].x1 && y >= tmc_regions[i].y0 && y <= tmc_regions[i].y1) return noMap | (uint32_t) i;
	}
	return noMap | 0xFF;
}

/* the menu open on the wanted tab (a map's, or Quest Status before the
 * map) and idle (its fade-in over) */
static bool tmc_tab_up(Emu* s, bool quest) {
	uint8_t tab = emu_read8(s, TMC_TAB);
	return emu_read8(s, TMC_SUB) == 7 && emu_read8(s, TMC_STEP) == 2 && (quest ? tab == 2 : (tab == 4 || tab == 5));
}

/* Link's head on the map blinks in the game; on the second screen it stays on
 * (TMC-7). The game builds its sprite table in RAM (0x03000020, 128 entries:
 * the table the next frame is drawn from, one frame ahead of the hardware's
 * OAM); the head is tile 576 on the map of Hyrule, 544 on a dungeon's, palette
 * 7. Called with the table as it is: if the head is in it, remember it (its
 * place in the table and its attributes); if it's out and was seen, put it
 * back there, the entries after it moved down one. */
#define TMC_OAM_BUF 0x03000020
typedef struct { bool seen; int idx; uint16_t a[3]; } TmcHead;
static bool tmc_head_fix(Emu* s, TmcHead* h) {
	uint16_t e[3];
	int last = -1;
	for (int i = 0; i < 128; ++i) {
		const uint32_t at = TMC_OAM_BUF + (uint32_t) i * 8;
		e[0] = emu_read16(s, at);
		e[1] = emu_read16(s, at + 2);
		e[2] = emu_read16(s, at + 4);
		const unsigned tile = e[2] & 0x3FF, pal = e[2] >> 12;
		if ((e[0] & 0x300) != 0x200) last = i;
		if ((tile == 576 || tile == 544) && pal == 7 && (e[0] & 0x300) != 0x200) {
			h->seen = true; h->idx = i; memcpy(h->a, e, sizeof e);
			return true;
		}
	}
	if (!h->seen || last < 0 || last >= 127) return false;
	for (int i = last; i >= h->idx; --i) { /* make room, from the end */
		const uint32_t from = TMC_OAM_BUF + (uint32_t) i * 8;
		for (int k = 0; k < 4; ++k) emu_write16(s, from + 8 + (uint32_t) k * 2, emu_read16(s, from + (uint32_t) k * 2));
	}
	const uint32_t at = TMC_OAM_BUF + (uint32_t) h->idx * 8;
	for (int k = 0; k < 3; ++k) emu_write16(s, at + (uint32_t) k * 2, h->a[k]);
	return true;
}

/* n frames, the last one drawn; on a map the head's put back before it */
static void tmc_run(Emu* s, int n, bool map, TmcHead* h) {
	if (n > 1) aw_run(s, 0, n - 1);
	if (map) tmc_head_fix(s, h);
	emu_frame(s, 0);
}

static const char* tmc_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	/* L and R's arrows (tiles 32 and 16, priority 1, at the sides, around
	 * y 56); "Choose" and its button (tiles 256-300, priority 0, top right) */
	static const SpriteRule hide[] = {
		{ 0, 48, 239, 72, 16, 32, 1 },
		{ 160, -16, 239, 24, 250, 300, 0 }, /* it bobs, partly above the screen */
		/* Quest Status only (TMC-4): the cursor's corners (tile 15) and
		 * the SLEEP and SAVE buttons (tiles 704-752, along y 111) */
		{ 30, 36, 80, 80, 15, 15, 2 },
		{ 115, 108, 236, 134, 704, 752, 2 },
	};
	int max = *nOut < TMC_FRAMES ? *nOut : TMC_FRAMES;
	*nOut = 1;
	*step = TMC_FRAME_STEP;
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (emu_read8(s, TMC_TASK) != 2 || emu_read8(s, TMC_SUB) != 2) return "map button did nothing";
	/* no Map tab without the map: Quest Status instead (TMC-4) */
	const bool quest = ((emu_read8(s, TMC_ITEM_MAP) >> 6) & 3) == 0 || mapcap_alt_view(); /* (or the toggle's other view, TMC-4) */
	/* START, until the menu is up: it isn't taken during a fade or a
	 * message, which may pass in a few frames */
	for (int tries = 0; tries < 4 && !tmc_tab_up(s, quest); ++tries) {
		emu_write8(s, TMC_TAB, quest ? 2 : 4);
		aw_run(s, K_START, 4);
		aw_run(s, 0, 4);
		for (int f = 0; f < 50 && !tmc_tab_up(s, quest); ++f) emu_frame_blind(s, 0);
	}
	if (!tmc_tab_up(s, quest)) return "map button did nothing";
	if (emu_cancelled(s)) return "called off";
	emu_hide_sprites(s, hide, quest ? 4 : 2);
	/* Quest Status: BG0 holds only the name bar (of the item the cursor was
	 * left on); without it the scroll drawn behind shows, whole (TMC-5) */
	if (quest) emu_layers(s, 0x1E);
	TmcHead head = { false, 0, { 0, 0, 0 } };
	/* the head blinks: run until it's been seen, to know where it goes */
	for (int f = 0; f < 90 && !quest && !head.seen; ++f) {
		emu_frame_blind(s, 0);
		tmc_head_fix(s, &head);
	}
	tmc_run(s, 4, !quest, &head);
	int cw = w < GBA_W ? w : GBA_W, ch = h < GBA_H ? h : GBA_H;
	for (int y = 0; y < ch; ++y) memcpy(&out[0][y * w], &emu_fb(s)[y * GBA_W], (size_t) cw * 4);
	bool animated = false;
	for (int i = 1; i < max; ++i) {
		tmc_run(s, TMC_FRAME_STEP, !quest, &head);
		if (!tmc_tab_up(s, quest)) break;
		for (int y = 0; y < ch; ++y) memcpy(&out[i][y * w], &emu_fb(s)[y * GBA_W], (size_t) cw * 4);
		if (memcmp(out[i], out[0], (size_t) w * h * 4)) animated = true;
		*nOut = i + 1;
	}
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (emu_cancelled(s)) return "called off";
	if (!animated) *nOut = 1;
	return NULL;
}

/* the toggle's other view (Quest Status) is there when the map is: without the Map tab Quest Status is the picture already */
static bool tmc_alt_here(Emu* live) {
	return ((emu_read8(live, TMC_ITEM_MAP) >> 6) & 3) != 0;
}

/* The Minish Cap in Japan: the lettering runs lower (the subtitle is
 * Japanese, under the title), and there's no sword's pommel to cut away */
static void tmc_jpn(MapProfile* p) {
	p->listName = "Zelda no Densetsu - Fushigi no Boushi (Japan)";
	p->logo.layers = 0x12; /* the lettering is on BG1, the subtitle and the bird sprites */
	p->logo.maxY = 122;
}

/* ---------------------------------------- Mario Golf: Advance Tour
 *
 * docs/games/mario-golf-advance.md. Its profile (the HUD split, MGA-2 to MGA-4) is in the table;
 * here its virtual probe and the hole's layout, taken on the hidden copy (MGA-7). */

/* Mario Golf: Advance Tour's virtual probe 0xF0000054: BLDY, which the game raises to fade its
 * picture (the sprites too) between views; write-only, so mGBA's copy of it (MGA-2) */
static uint32_t mga_virt(Emu* e, uint32_t addr) {
	return addr == 0xF0000054u ? emu_io16(e, 0x54) & 0x1F : 0;
}

/* Mario Golf: Advance Tour's hole layout (MGA-7), on the hidden copy: SELECT (camera mode),
 * SELECT again (View Hole Layout), its zoom out waited for, then the course's layers (BG2, BG3:
 * captureLayers) with one thing of the game's over them, the ball's mark: two 8x8 sprites of
 * priority 2 at one place, tiles t and t + 2 (the tiles move after the pause menu; the aim
 * line's dots are single 8x8s of one tile, so a pair is the mark). No mark found: no sprites. */
static bool mga_layout_up(Emu* s) {
	return (emu_io16(s, 0x00) & 0x2C07) == 0x2C02;
}

static int mga_ball_tile(Emu* s) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000002 + i * 8), a2 = emu_read16(s, 0x07000004 + i * 8);
		if ((a0 & 0x300) == 0x200 || (a0 >> 14) || (a1 >> 14) || ((a2 >> 10) & 3) != 2) continue;
		for (int j = i + 1; j < 128; ++j) {
			uint16_t b0 = emu_read16(s, 0x07000000 + j * 8), b1 = emu_read16(s, 0x07000002 + j * 8), b2 = emu_read16(s, 0x07000004 + j * 8);
			if ((b0 & 0x300) == 0x200 || (b0 >> 14) || (b1 >> 14) || ((b2 >> 10) & 3) != 2) continue;
			if ((b0 & 0xFF) != (a0 & 0xFF) || (b1 & 0x1FF) != (a1 & 0x1FF)) continue;
			int t = a2 & 0x3FF, u = b2 & 0x3FF;
			if (u == t + 2) return t;
			if (t == u + 2) return u;
		}
	}
	return -1;
}

static const char* mga_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	aw_run(s, K_SELECT, 4);
	aw_run(s, 0, 40);
	aw_run(s, K_SELECT, 4);
	/* the layout up and its zoom out over: each frame against the one two before (the game
	 * alternates two halves of its course picture), still (MGA_STILL pixels or fewer apart) for
	 * 4 frames, at most 150 */
	enum { MGA_STILL = 2000 };
	BIG2(uint32_t, back, 2, GBA_W * GBA_H);
	if (!back) return "out of memory"; /* (no memory for it: issue #140) */
	int still = 0, f;
	for (f = 0; f < 150 && still < 4 && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		if (!mga_layout_up(s)) {
			still = 0;
			continue;
		}
		uint32_t* prev2 = back[f & 1];
		const uint32_t* fb = emu_fb(s);
		int d = 0;
		for (int i = 0; i < GBA_W * GBA_H; ++i) d += prev2[i] != fb[i];
		still = f >= 2 && d <= MGA_STILL ? still + 1 : 0;
		memcpy(prev2, fb, sizeof(back[0]));
	}
	if (emu_cancelled(s)) return "called off";
	if (still < 4) return "the hole's layout did not open";
	int t = mga_ball_tile(s);
	SpriteRule ball = t >= 0 ? (SpriteRule) { -64, -64, 304, 224, t, t + 2, 2, 0, 0, 1u << 0 }
	                         : (SpriteRule) { -64, -64, 304, 224, 1023, 1023, 3, 0, 0, 1u << 15 };
	emu_keep_sprites(s, &ball, 1);
	emu_frame(s, 0);
	for (int y = 0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (w < GBA_W ? w : GBA_W) * sizeof(uint32_t));
	/* every sprite back for the next capture's wait (the layout's zoom watched whole, as at the first) */
	emu_keep_sprites(s, NULL, 0);
	return NULL;
}

/* ---------------------------------------- Mario Party Advance
 *
 * Shroom City's board (docs/games/mario-party-advance.md): the second screen takes turns
 * between the game's own Map (R opens a look-around, A the Map) and its Quest Data page
 * (L's menu, A on its first line), each opened on the hidden copy from the board as it is.
 *   MPA_MODE   0x03002D74: 4 at a turn's start, 2 walking, 0x80 in a dialog, a menu or the
 *              look-around, 0 on the title, the main menu and the Map
 *   MPA_SCENE  0x030029CD: 0 on the board, 1 in the look-around and Map, 2 on Quest Data,
 *              5 on the main menu
 */
#define MPA_MODE 0x03002D74
#define MPA_SCENE 0x030029CD
#define MPA_MAP_STEP 300 /* 5 seconds a page */

static bool mpa_free(Emu* s) {
	uint8_t mode = emu_read8(s, MPA_MODE);
	return (mode == 2 || mode == 4) && (emu_read16(s, 0x04000000) & 0x1F07) == 0x1D00;
}

/* (BLDY is left at 0x10 with the blend off through a dialog: only a blend on fades) */
static bool mpa_fading(Emu* s) {
	unsigned blend = emu_io16(s, 0x50);
	return (blend & 0xC0) >= 0x80 && (blend & 0x3F) && emu_io16(s, 0x54);
}

/* One of the game's own pages, its fade done: DISPCNT (layers on) and BG0CNT tell them apart */
static bool mpa_page_up(Emu* s, unsigned layers, unsigned bg0) {
	return (emu_read16(s, 0x04000000) & 0x1F07) == layers && emu_read16(s, 0x04000008) == bg0 && !mpa_fading(s);
}

static const char* mpa_page(Emu* s, const void* state, bool quest, uint32_t* out, int w, int h) {
	/* the hints, the cursor and the scroll arrows (prompts and a cursor are left off the second screen). The
	 * Map's tiles move with the area label's text (Japan's are 22 lower), so its rules name the palette, the
	 * shape and the place: the hints' row, the cursor ring (the only 32x32 sprite in palette 1) and the
	 * arrows (palette 0, 8x16 or 16x8, on the bar below the parchment, where the car never goes) */
	static const SpriteRule mapHide[] = { { 0, 112, 255, 112, 0, 1023, 3, 1u << 3, 0, 0 },
	                                      { -32, -32, 255, 175, 0, 1023, 3, 1u << 1, 0, 1u << 2 },
	                                      { -16, 124, 255, 175, 0, 1023, 3, 1u << 0, 0, (1u << 4) | (1u << 8) } };
	static const SpriteRule questHide[] = { { 0, 142, 255, 142, 16, 168, 1, 1u << 2 }, { -16, -16, 255, 175, 312, 312, 1, 1u << 0 } };
	emu_layers(s, quest ? 0x1F : 0x1B); /* (the Map without BG2: the name of what the cursor is on) */
	emu_hide_sprites(s, quest ? questHide : mapHide, quest ? 2 : 3);
	const char* err = NULL;
	if (!emu_state_load(s, state)) err = "state load failed";
	if (!err) emu_frame(s, 0);
	if (!err && !mpa_free(s)) err = "not on the board";
	if (!err) {
		aw_run(s, quest ? K_L : K_R, 3);
		/* A is pressed as the game takes it: in the look-around or the menu, not mid-fade, and again
		 * through a first-use dialog's boxes (never on the Map, where it would plant a flag) */
		bool up = false;
		for (int f = 0; f < 400 && !up && !err; ++f) {
			up = quest ? mpa_page_up(s, 0x1F00, 0x1A08) : mpa_page_up(s, 0x1C00, 0);
			if (up) break;
			bool board = (emu_read16(s, 0x04000000) & 0x1F07) == 0x1D00 && !mpa_fading(s);
			bool ready = board && emu_read8(s, MPA_MODE) == 0x80 && (quest || emu_read8(s, MPA_SCENE) == 1);
			if (f >= 20 && f % 20 == 0 && ready) aw_run(s, K_A, 3), f += 2;
			else emu_frame_blind(s, 0);
			if (emu_cancelled(s)) err = "called off";
		}
		if (!err && !up) err = quest ? "Quest Data didn't open" : "the Map didn't open";
	}
	if (!err) {
		aw_run(s, 0, 3);
		if (emu_cancelled(s)) err = "called off";
		else if (w >= GBA_W && h >= GBA_H) {
			for (int y = 0; y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], GBA_W * sizeof(uint32_t));
		}
	}
	emu_layers(s, 0x1F);
	emu_hide_sprites(s, NULL, 0);
	return err;
}

static const char* mpa_compose(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	*step = MPA_MAP_STEP;
	int max = *nOut;
	*nOut = 0;
	const char* err = mpa_page(s, state, false, out[0], w, h);
	if (err) return err;
	*nOut = 1;
	if (max > 1) {
		/* a page that doesn't open leaves the other alone */
		if (!mpa_page(s, state, true, out[1], w, h)) *nOut = 2;
	}
	return NULL;
}

/* Mario Party Advance in Europe: with no battery save, the language screen first (A, LEFT to its Yes, A: English,
 * which the game saves), then the USA release's health warning, Toad intro and START (MPA-1) */
static void mpa_eur(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 300 }, { K_A, 4 }, { 0, 60 }, { K_LEFT, 4 }, { 0, 20 }, { K_A, 4 }, { 0, 600 },
	                                   { K_A, 30 }, { 0, 900 }, { K_START, 4 }, { 0, 100 } };
	SET_LOGO_STEPS(p, steps);
}

/* ---------------------------------------- Car Battler Joe
 *
 * docs/games/car-battler-joe.md. On foot the second screen takes turns between the game's own
 * Machine and Player status windows (START, Status, then Player or Machine), each taken alone
 * (BG1 only, on black), the money box above the Player window (CBJ-3, CBJ-4); in a battle the
 * radar and meters move there (hud, CBJ-5). Both releases share the code; their screen numbers
 * differ by one (Japan has no Natsume screen) and their windows are on the same BG1 tiles, some
 * narrower.
 *   CBJ_MODE    0x03001AC4: the screen number (TCRF's debug menu code sets it). USA: 0x00 power-on,
 *               0x08-0x0A the company logos, 0x04 the title, 0x05 its menu, 0x0B the opening movie,
 *               0x25 naming, 0x10 on foot, 0x0F a battle. Japan: 0x08-0x09, 0x04, 0x05, 0x0A the
 *               movie, 0x24 naming, 0x0F on foot, 0x0E a battle.
 *   CBJ_BG1MAP  BG1's map in the field and in battles (BG1CNT 0x5D09): the windows on foot, the
 *               radar and meters in a battle (the HP label, tile 0x129, at row 18 column 8)
 */
#define CBJ_MODE 0x03001AC4
#define CBJ_BG1MAP 0x0600E800
#define CBJ_PAGE_STEP 300 /* 5 seconds a window */
/* 1 from power-on to the opening movie and on the naming screens (CBJ-2) */
#define CBJ_V_LOGO 0xF0000001
/* what's on foot: CBJ_FREE nothing open, CBJ_MENU the START menu or one of its pages,
 * CBJ_PLAYER / CBJ_MACHINE that Status window, CBJ_TALK a conversation, a shop or a scene;
 * CBJ_BATTLE a battle; 0 anything else (the title, the movie, fades between screens) */
#define CBJ_V_SCREEN 0xF0000002
/* 1 while a battle's radar and meters are drawn (CBJ-5) */
#define CBJ_V_HUD 0xF0000003
enum { CBJ_FREE = 2, CBJ_MENU, CBJ_PLAYER, CBJ_MACHINE, CBJ_TALK, CBJ_BATTLE };

static bool cbj_jpn(Emu* e) {
	return emu_read8(e, 0x080000AF) == 'J';
}

static int cbj_tile(Emu* e, int row, int col) {
	return emu_read16(e, CBJ_BG1MAP + (row * 32 + col) * 2) & 0x3FF;
}

static int cbj_screen(Emu* e) {
	int mode = emu_read8(e, CBJ_MODE), j = cbj_jpn(e);
	if (mode == 0x0F - j) return CBJ_BATTLE;
	if (mode != 0x10 - j) return 0;
	if (cbj_tile(e, 0, 1) == 0x110) {
		/* a START menu window: which, by its top-right corner */
		if (cbj_tile(e, 0, 26) == 0x111) return CBJ_MACHINE;
		if (cbj_tile(e, 0, j ? 17 : 20) == 0x111) return CBJ_PLAYER;
		return CBJ_MENU;
	}
	for (int r = 0; r < 20; ++r) {
		for (int c = 0; c < 30; ++c) {
			if (cbj_tile(e, r, c)) return CBJ_TALK;
		}
	}
	return CBJ_FREE;
}

static uint32_t cbj_virt(Emu* e, uint32_t addr) {
	if (addr == CBJ_V_LOGO) {
		int mode = emu_read8(e, CBJ_MODE), j = cbj_jpn(e);
		return mode == 0x00 || mode == 0x04 || mode == 0x05 || mode == 0x08 || mode == 0x09 || mode == 0x0B - j ||
		       mode == 0x25 - j || (!j && mode == 0x0A);
	}
	if (addr == CBJ_V_SCREEN) return cbj_screen(e);
	if (addr == CBJ_V_HUD) return emu_read8(e, CBJ_MODE) == 0x0F - cbj_jpn(e) && cbj_tile(e, 18, 8) == 0x129;
	return 0;
}

/* The shadow's BG1 alone, on black (the windows without the town and the sprites: CBJ-4) */
static void cbj_bg1(Emu* s) {
	emu_layers(s, 0x02);
	emu_write16(s, 0x05000000, 0);
	emu_frame(s, 0);
	emu_layers(s, 0x1F);
}

/* What isn't black in the tile rows r0..r1, columns c0..c1 of a BG1-only picture (extra: that
 * many pixel rows below r1 too: USA's money box, whose bottom edge is the message box's top) */
static bool cbj_box(const uint32_t* fb, int r0, int c0, int r1, int c1, int extra, int b[4]) {
	b[0] = GBA_W, b[1] = GBA_H, b[2] = -1, b[3] = -1;
	for (int y = r0 * 8; y < (r1 + 1) * 8 + extra && y < GBA_H; ++y) {
		for (int x = c0 * 8; x < (c1 + 1) * 8 && x < GBA_W; ++x) {
			if (!(fb[y * GBA_W + x] & 0xFFFFFF)) continue;
			if (x < b[0]) b[0] = x;
			if (x > b[2]) b[2] = x;
			if (y < b[1]) b[1] = y;
			if (y > b[3]) b[3] = y;
		}
	}
	return b[2] >= b[0];
}

/* Waits for a Status window (CBJ_PLAYER / CBJ_MACHINE) and takes it, held still, BG1 alone,
 * into win (its box in wb); when mb isn't NULL, the money box's in the same picture too (mb[2]
 * -1: none) */
static const char* cbj_take(Emu* s, int which, uint32_t* win, int wb[4], int mb[4]) {
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return "out of memory"; /* (no memory for it: issue #140) */
	int f = 0;
	while (f < 90 && cbj_screen(s) != which) aw_run(s, 0, 2), f += 2;
	if (emu_cancelled(s)) return "called off";
	if (cbj_screen(s) != which) return which == CBJ_PLAYER ? "the Player window didn't open" : "the Machine window didn't open";
	bool still = false;
	memset(last, 0, PICTURE_BYTES);
	for (f = 0; f < 60 && !still; f += 4) {
		aw_run(s, 0, 3);
		cbj_bg1(s);
		if (emu_cancelled(s)) return "called off";
		/* (the windows' rows: G-COM's message types out below them) */
		still = !memcmp(last, emu_fb(s), 104 * GBA_W * sizeof(uint32_t));
		memcpy(last, emu_fb(s), PICTURE_BYTES);
	}
	if (!still || cbj_screen(s) != which) return "the window didn't settle";
	/* the window: from its top-left corner to its top-right one (row 0) and its bottom-left one
	 * (column 1) */
	int c1 = 2, r1 = 1;
	while (c1 < 29 && cbj_tile(s, 0, c1) != 0x111) ++c1;
	while (r1 < 19 && cbj_tile(s, r1, 1) != 0x113) ++r1;
	if (!cbj_box(last, 0, 1, r1, c1, 0, wb)) return "no window";
	memcpy(win, last, PICTURE_BYTES);
	if (!mb) return NULL;
	/* the money box: its top-left corner right of the window's middle, below it */
	mb[2] = -1;
	for (int r = r1 + 1; r < 18 && mb[2] < 0; ++r) {
		for (int c = 14; c < 30; ++c) {
			if (cbj_tile(s, r, c) != 0x110) continue;
			int rb = r + 1;
			while (rb < r + 3 && cbj_tile(s, rb, c) != 0x113) ++rb;
			if (cbj_tile(s, rb, c) == 0x113) cbj_box(last, r, c, rb, 29, 0, mb);
			else cbj_box(last, r, c, r + 1, 29, 1, mb);
			break;
		}
	}
	return NULL;
}

/* A page: the window in the middle of the screen, the money box (if any) above its right end
 * (CBJ-3) */
static void cbj_page(uint32_t* out, int w, int h, const uint32_t* win, const int wb[4], const uint32_t* money, const int* mb) {
	for (int i = 0; i < w * h; ++i) out[i] = 0xFF000000;
	int ww = wb[2] - wb[0] + 1, wh = wb[3] - wb[1] + 1;
	int mw = mb ? mb[2] - mb[0] + 1 : 0, mh = mb ? mb[3] - mb[1] + 1 : 0;
	int x0 = (w - ww) / 2, y0 = (h - wh - mh) / 2;
	for (int y = 0; y < mh; ++y) {
		for (int x = 0; x < mw; ++x) {
			int ox = x0 + ww - mw + x, oy = y0 + y;
			if (ox >= 0 && ox < w && oy >= 0 && oy < h) out[oy * w + ox] = money[(mb[1] + y) * GBA_W + mb[0] + x] | 0xFF000000;
		}
	}
	for (int y = 0; y < wh; ++y) {
		for (int x = 0; x < ww; ++x) {
			int ox = x0 + x, oy = y0 + mh + y;
			if (ox >= 0 && ox < w && oy >= 0 && oy < h) out[oy * w + ox] = win[(wb[1] + y) * GBA_W + wb[0] + x] | 0xFF000000;
		}
	}
}

static const char* cbj_pages(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	BIG(uint32_t, player, GBA_W * GBA_H);
	BIG(uint32_t, machine, GBA_W * GBA_H);
	if (!player || !machine) return "out of memory"; /* (no memory for it: issue #140) */
	int max = *nOut;
	*nOut = 0;
	*step = CBJ_PAGE_STEP;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int open = cbj_screen(s);
	if (open < CBJ_FREE || open > CBJ_MACHINE) return "not walking about"; /* (CBJ-6) */
	/* the game's own menu closed first, with B (CBJ-7) */
	for (int i = 0; i < 4 && cbj_screen(s) != CBJ_FREE; ++i) {
		aw_tap(s, K_B, 1);
		for (int f = 0; f < 30 && cbj_screen(s) != CBJ_FREE; f += 2) aw_run(s, 0, 2);
		if (emu_cancelled(s)) return "called off";
	}
	if (cbj_screen(s) != CBJ_FREE) return "the menu didn't close";
	/* START, Status (the fifth line), Player */
	aw_tap(s, K_START, 1);
	int f = 0;
	while (f < 60 && cbj_screen(s) != CBJ_MENU) aw_run(s, 0, 2), f += 2;
	if (cbj_screen(s) != CBJ_MENU) return "START opened nothing";
	aw_run(s, 0, 20);
	for (int i = 0; i < 4; ++i) aw_tap(s, K_DOWN, 1), aw_run(s, 0, 2);
	aw_tap(s, K_A, 1);
	aw_run(s, 0, 16);
	aw_tap(s, K_A, 1);
	int pb[4], kb[4], mb[4];
	const char* err = cbj_take(s, CBJ_PLAYER, player, pb, NULL);
	if (err) return err;
	/* back to the choice, then Machine (with the money box: CBJ-3) */
	aw_tap(s, K_B, 1);
	aw_run(s, 0, 16);
	aw_tap(s, K_DOWN, 1);
	aw_run(s, 0, 4);
	aw_tap(s, K_A, 1);
	err = cbj_take(s, CBJ_MACHINE, machine, kb, mb);
	if (err) return err;
	/* Machine first, alone; Player with the money box above it (from the Machine picture), the
	 * menu open in the game or not; the window open in the game left out (CBJ-3, CBJ-7) */
	const int* m = mb[2] >= 0 ? mb : NULL;
	int n = 0;
	if (open != CBJ_MACHINE && n < max) cbj_page(out[n++], w, h, machine, kb, NULL, NULL);
	if (open != CBJ_PLAYER && n < max) cbj_page(out[n++], w, h, player, pb, machine, m);
	*nOut = n;
	return n ? NULL : "no room";
}

/* Japan (Gekitou! Car Battler Go!!): its own lettering (CBJ-1) */
static void cbj_jpn_logo(MapProfile* p) {
	p->listName = "Gekitou! Car Battler Go!! (Japan)";
	p->logo.mask = &logoMaskCBJJ;
}

/* ---------------------------------------- Slime Morimori Dragon Quest
 *
 * docs/games/slime-morimori-dragon-quest.md. Walking about, the second screen takes turns
 * between the game's own pause menu pages (START): its centre page (the area, G, the slimes
 * rescued and in town, the hearts) and its map (R), each opened on the hidden copy (SLM-2); with
 * the pause menu open in the game, the page it isn't showing, turned to with L or R, as the Metroid
 * games do (SLM-5). The Japanese release and the
 * English translation (a mod of it, its menus still Japanese) have the same RAM.
 *   SLM_SCENE  0x0201B984: the game's scene: 6 the title (and its attract), 2 the name entry,
 *              7 the file select, 1 playing (the opening's text, the town, the field)
 *   SLM_SUB    0x0201B985: playing, 0x04 the field (walking, talking, scenes), 0x10 the pause menu
 *              (from START until it has closed), 0x05 / 0x00 / 0x01 through a door (SLM-6)
 *   SLM_CLOCK  0x02000F34: the game's clock, frames in play (most of them paused too)
 *   pages      DISPCNT's BG bits (0x0F00) and BG0CNT: the map 0x0F00; the centre page BG0 on
 *              with BG0CNT 0x5140 (BG1 to BG3 as the page before left them); the letters 0x0600
 */
#define SLM_SCENE 0x0201B984
#define SLM_SUB 0x0201B985
#define SLM_CLOCK 0x02000F34
#define SLM_CACHE_FOR 600 /* the walking pages stand in for a paused page for ten seconds of clock (SLM-5) */
#define SLM_PAGE_STEP 300 /* 5 seconds a page */
#define SLM_HINTS_ROW 135 /* the button hints' bar, along the bottom of every page (SLM-3) */
/* 1 away from play: the title, the name entry, the file select (SLM-7); in play, never: doors and
 * anything else keep the last pages (SLM-6) */
#define SLM_V_LOGO 0xF0000101
/* what's up: SLM_FIELD the field, SLM_MAIN / SLM_MAP / SLM_LETTERS that pause page, SLM_TURNING
 * the pause menu between pages; 0 anything else */
#define SLM_V_SCREEN 0xF0000102
enum { SLM_FIELD = 2, SLM_MAIN, SLM_MAP, SLM_LETTERS, SLM_TURNING };

static int slm_page(Emu* e) {
	unsigned bgs = emu_read16(e, 0x04000000) & 0x0F00, bg0 = emu_read16(e, 0x04000008);
	if (bgs == 0x0F00) return SLM_MAP;
	/* the centre page is BG0 (BG1 to BG3 as the last page left them) */
	if ((bgs & 0x0100) && bg0 == 0x5140) return SLM_MAIN;
	if (bgs == 0x0600) return SLM_LETTERS;
	return SLM_TURNING;
}

static int slm_screen(Emu* e) {
	if (emu_read8(e, SLM_SCENE) != 1) return 0;
	int sub = emu_read8(e, SLM_SUB);
	if (sub == 0x10) return slm_page(e);
	if (sub == 0x04) return SLM_FIELD;
	return 0;
}

static uint32_t slm_virt(Emu* e, uint32_t addr) {
	if (addr == SLM_V_LOGO) return emu_read8(e, SLM_SCENE) != 1;
	if (addr == SLM_V_SCREEN) return slm_screen(e);
	return 0;
}

/* Runs until the page is up and has stopped moving: the same in rows y0..y1, x0..x1 two frames
 * running (the map's own markers bob above row 80 and in its middle: SLM-2) */
static const char* slm_wait(Emu* s, int page, int x0, int y0, int x1, int y1) {
	BIG(uint32_t, last, GBA_W * GBA_H);
	if (!last) return "out of memory";
	int same = 0;
	for (int f = 0; f < 150; ++f) {
		aw_run(s, 0, 1);
		if (emu_cancelled(s)) return "called off";
		if (slm_screen(s) != page) {
			same = 0;
			continue;
		}
		const uint32_t* fb = emu_fb(s);
		bool eq = same > 0;
		for (int y = y0; y <= y1 && eq; ++y) eq = !memcmp(&fb[y * GBA_W + x0], &last[y * GBA_W + x0], (x1 - x0 + 1) * 4);
		same = eq ? same + 1 : 1;
		memcpy(last, fb, PICTURE_BYTES);
		if (same >= 3) return NULL;
	}
	return "the page didn't settle";
}

/* The page as the second screen shows it: without the button hints along the bottom, the bar's own
 * green across its whole width there, taken from under its plates (SLM-3) */
static void slm_take(Emu* s, uint32_t* out, int w, int h, bool map) {
	if (w < GBA_W || h < GBA_H) return;
	const uint32_t* fb = emu_fb(s);
	uint32_t green = fb[SLM_HINTS_ROW * GBA_W + 1];
	for (int y = 0; y < GBA_H; ++y) {
		if (y >= SLM_HINTS_ROW)
			for (int x = 0; x < GBA_W; ++x) out[y * w + x] = green;
		else memcpy(&out[y * w], &fb[y * GBA_W], GBA_W * 4);
	}
	if (map) {
		/* the map's SELECT ぜんたい (the whole map) hint, under the room's count: its panel's own
		 * colour, taken beside it (SLM-3) */
		uint32_t panel = out[120 * w + 3];
		for (int y = 113; y <= 127; ++y)
			for (int x = 7; x <= 72; ++x) out[y * w + x] = panel;
	}
}

/* the map's white hand pointing down at Rocket's place: palette 14, tiles 512-531 as it bobs (SLM-3) */
static const SpriteRule slmHand[] = { { -64, -64, 304, 224, 512, 535, -1, 1u << 14, 0, 0 } };

/* The two pages last taken while walking, and the game's clock then: as the game's pause menu opens
 * or turns, the other page is put up from these at once (the same play, a moment before), and taken
 * again from the paused game on the next refresh (SLM-5). Only the capture thread touches them;
 * forgotten by composers_forget (another game's pages aren't this one's). The pictures, [0] the centre
 * page and [1] the map, are on the heap (issue #140). */
static struct {
	bool ok;
	uint32_t clock;
	int lastOpen; /* the game's page at the last picture: a new page is answered from the pages kept */
} slmKept;
BIG_FILE2(uint32_t, slmKeptPic, 2, GBA_W * GBA_H)

static const char* slm_pages(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	BIG(uint32_t, mainPic, GBA_W * GBA_H);
	BIG(uint32_t, mapPic, GBA_W * GBA_H);
	uint32_t (*const kept)[GBA_W * GBA_H] = slmKeptPicGet();
	if (!mainPic || !mapPic || !kept) return "out of memory";
	int max = *nOut;
	*nOut = 0;
	*step = SLM_PAGE_STEP;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int open = slm_screen(s);
	if (open < SLM_FIELD) return "not walking about";
	if (open == SLM_TURNING) return "the pause menu is turning"; /* (taken once it has: SLM-5) */
	uint32_t clock = emu_read32(s, SLM_CLOCK);
	if ((open == SLM_MAIN || open == SLM_MAP) && open != slmKept.lastOpen && slmKept.ok &&
	    clock >= slmKept.clock && clock - slmKept.clock <= SLM_CACHE_FOR && max >= 1) {
		/* the pause menu just opened or turned to this page: the other one from the pages kept (SLM-5) */
		memcpy(out[0], kept[open == SLM_MAIN ? 1 : 0], PICTURE_BYTES);
		*nOut = 1;
		slmKept.lastOpen = open;
		return NULL;
	}
	const char* err = NULL;
	bool haveMain = false, haveMap = false;
	if (open == SLM_FIELD) {
		/* START: the centre page; before the pause menu is had, or in a scene, nothing opens (SLM-4) */
		aw_tap(s, K_START, 1);
		int f = 0;
		while (f < 20 && emu_read8(s, SLM_SUB) != 0x10 && !emu_cancelled(s)) aw_run(s, 0, 1), ++f;
		if (emu_cancelled(s)) return "called off";
		if (emu_read8(s, SLM_SUB) != 0x10) return "START opened nothing";
	} else if (open == SLM_MAP) {
		/* paused on the map: L turns back to the centre page (SLM-5) */
		aw_tap(s, K_L, 1);
	} else if (open == SLM_LETTERS) {
		/* paused on the letters page: R turns on to the centre page; reading a letter, it doesn't,
		 * and the last pages stay (SLM-5) */
		aw_tap(s, K_R, 1);
	}
	if (open != SLM_MAIN) {
		err = slm_wait(s, SLM_MAIN, 0, 0, GBA_W - 1, SLM_HINTS_ROW - 1);
		if (err) return err;
		slm_take(s, mainPic, GBA_W, GBA_H, false);
		haveMain = true;
	}
	if (open != SLM_MAP) {
		/* R from the centre page: the map (its panel and frame compared, not its markers), without
		 * the hand pointing at Rocket (SLM-3) */
		emu_hide_sprites(s, slmHand, 1);
		aw_tap(s, K_R, 1);
		err = slm_wait(s, SLM_MAP, 0, 80, 75, SLM_HINTS_ROW - 1);
		if (!err) slm_take(s, mapPic, GBA_W, GBA_H, true), haveMap = true;
		emu_hide_sprites(s, NULL, 0);
		if (err && !haveMain) return err;
	}
	/* kept for the pause menu's next page (SLM-5) */
	if (haveMain) memcpy(kept[0], mainPic, PICTURE_BYTES);
	if (haveMap) memcpy(kept[1], mapPic, PICTURE_BYTES);
	if (haveMain && haveMap) slmKept.ok = true, slmKept.clock = clock;
	else if (slmKept.ok && (haveMain || haveMap)) slmKept.clock = clock;
	slmKept.lastOpen = open;
	/* the centre page first; the page open in the game left out (SLM-2, SLM-5) */
	int n = 0;
	if (haveMain && n < max) memcpy(out[n++], mainPic, PICTURE_BYTES);
	if (haveMap && n < max) memcpy(out[n++], mapPic, PICTURE_BYTES);
	*nOut = n;
	return n ? NULL : "no room";
}

/* ---------------------------------------- Custom Robo GX
 *
 * docs/games/custom-robo-gx.md. In a battle the second screen shows the arena from above: the
 * game's own Holosseum info screen (the third choice of the menu before every battle), opened
 * on the hidden copy while that menu is up and kept through the battle (CRGX-3, CRGX-4), with
 * the HUD's YOU and ENEMY lettering moved to where each robo stands (CRGX-8, an exception); the
 * logo everywhere else (CRGX-2). The Japanese release and both English translations have the
 * same addresses.
 *   display (DISPCNT)  mode 1 with BG2 only in a battle (0x1741); the title is mode 1 without
 *                      BG2 (0x1141), the opening mode 2, everything else mode 0
 *   CRGX_SCENE         0x02000068: the scene the game runs (a pointer); CRGX_PREBATTLE the
 *                      menu before a battle and the battle's start, the Fort's and the story's
 *   CRGX_STEP          0x0200CC80: the scene's step (pre-battle: 0 the menu, 1 Holosseum
 *                      info, 2 Customize, 40 / 20 the BATTLE! banner; 88 in a battle)
 *   CRGX_CURSOR        0x0200FCB8: the pre-battle menu's cursor (0 Customize .. 4 Start battle)
 *   CRGX_ROBO          0x0203928C: the first robo's (the player's) floor position, across then
 *                      deep, 20.12 fixed point; the opponent's 0x7F0 on
 */
#define CRGX_SCENE 0x02000068
#define CRGX_PREBATTLE 0x082C6DFC
#define CRGX_STEP 0x0200CC80
#define CRGX_STEP_MENU 0
#define CRGX_STEP_HOLO 1
#define CRGX_CURSOR 0x0200FCB8
#define CRGX_HOLO_ITEM 2
#define CRGX_ROBO 0x0203928C
#define CRGX_ROBO_NEXT 0x7F0
/* 1 in a battle (CRGX-4); the logo while 0 (CRGX-2) */
#define CRGX_V_BATTLE 0xF00000C0
/* 1 while the pre-battle menu or the game's own Holosseum info is up: captures (CRGX-3) */
#define CRGX_V_MENU 0xF00000C1
/* 1 from a battle's end until the next Holosseum info is taken: the map forgotten (CRGX-5) */
#define CRGX_V_FORGET 0xF00000C2

static volatile bool crgxForgot; /* (CRGX-5) */
static bool crgxWasBattle;
/* the last Holosseum info taken, for the markers (CRGX-8): written by the capture into the
 * buffer not shown, then made the shown one */
BIG_FILE2(uint32_t, crgxMap, 2, GBA_W * GBA_H)
static volatile int crgxMapIdx = -1;
/* (as the game ends: the map's picture is given back with the others, and the live probes'
 * "a battle just ended" starts again for the next game) */
static void crgx_forget(void) {
	crgxMapIdx = -1;
	crgxForgot = false, crgxWasBattle = false;
}

static bool crgx_battle(Emu* e) {
	uint16_t d = emu_io16(e, 0x00);
	return (d & 7) == 1 && (d & 0x0400);
}
/* the pre-battle scene on the given step, its screen up (mode 0) */
static bool crgx_step(Emu* e, int step) {
	return (emu_io16(e, 0x00) & 7) == 0 && emu_read32(e, CRGX_SCENE) == CRGX_PREBATTLE && emu_read8(e, CRGX_STEP) == step;
}

/* (only the live game's probes use these: they're never asked of the hidden copy) */
static uint32_t crgx_virt(Emu* e, uint32_t addr) {
	if (addr == CRGX_V_BATTLE) {
		bool b = crgx_battle(e);
		/* a battle over: its map forgotten (CRGX-5) */
		if (crgxWasBattle && !b) {
			crgxForgot = true;
			crgxMapIdx = -1;
		}
		crgxWasBattle = b;
		return b;
	}
	if (addr == CRGX_V_MENU) return crgx_step(e, CRGX_STEP_MENU) || crgx_step(e, CRGX_STEP_HOLO);
	if (addr == CRGX_V_FORGET) return crgxForgot && !crgx_battle(e);
	return 0;
}

/* runs until Holosseum info is up and its picture the same for 4 looks 4 frames apart
 * (held_still: a first look, then 3 the same) */
static bool crgx_settled(Emu* s, int n) {
	int still = 0;
	for (int f = 0; f < n; f += 4) {
		aw_run(s, 0, 4);
		if (emu_cancelled(s)) return false;
		if (held_still(s, crgx_step(s, CRGX_STEP_HOLO), &still, 4)) return true;
	}
	return false;
}

static const char* crgx_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (!crgx_step(s, CRGX_STEP_HOLO)) {
		if (!crgx_step(s, CRGX_STEP_MENU)) return "not the pre-battle menu";
		/* the cursor to Holosseum info, then A (CRGX-3) */
		for (int i = 0; i < 6 && emu_read8(s, CRGX_CURSOR) != CRGX_HOLO_ITEM; ++i) {
			aw_tap(s, emu_read8(s, CRGX_CURSOR) < CRGX_HOLO_ITEM ? K_DOWN : K_UP, 1);
			aw_run(s, 0, 4);
			if (emu_cancelled(s)) return "called off";
		}
		if (emu_read8(s, CRGX_CURSOR) != CRGX_HOLO_ITEM || !crgx_step(s, CRGX_STEP_MENU)) return "the cursor didn't reach Holosseum info";
		aw_tap(s, K_A, 1);
		for (int f = 0; f < 120 && !crgx_step(s, CRGX_STEP_HOLO); f += 2) aw_run(s, 0, 2);
		if (emu_cancelled(s)) return "called off";
		if (!crgx_step(s, CRGX_STEP_HOLO)) return "Holosseum info didn't open";
	}
	if (!crgx_settled(s, 120)) return "Holosseum info didn't settle";
	/* the whole screen, as the game draws it (CRGX-3) */
	const uint32_t* fb = emu_fb(s);
	for (int y = 0; y < h; ++y)
		for (int x = 0; x < w; ++x) out[y * w + x] = y < GBA_H && x < GBA_W ? fb[y * GBA_W + x] | 0xFF000000 : 0xFF000000;
	if (w == GBA_W && h == GBA_H) {
		int next = crgxMapIdx == 0 ? 1 : 0;
		uint32_t (*const crgxMap)[GBA_W * GBA_H] = crgxMapGet();
		if (!crgxMap) return "out of memory"; /* (issue #140) */
		memcpy(crgxMap[next], out, sizeof(crgxMap[next]));
		crgxMapIdx = next;
	}
	crgxForgot = false;
	return NULL;
}

/* One of the HUD's labels on BG0 (YOU at y 4, ENEMY at y 12: 31 x 7 from x 64), drawn as the
 * game has it (its tiles and colours) without the sky behind it, centred on (cx, cy); false
 * when the HUD isn't up (fewer than 120 of its pixels drawn) */
static bool crgx_label(Emu* e, int sy0, uint32_t* out, int cx, int cy, bool draw) {
	uint16_t cnt = emu_io16(e, 0x08), hofs = emu_io16(e, 0x10) & 0x1FF, vofs = emu_io16(e, 0x12) & 0x1FF;
	if (cnt & 0x80) return false; /* (4-bit tiles only, as the HUD is) */
	uint32_t chr = 0x06000000 + ((cnt >> 2) & 3) * 0x4000, scr = 0x06000000 + ((cnt >> 8) & 0x1F) * 0x800;
	int bw = 256 << ((cnt >> 14) & 1), bh = 256 << ((cnt >> 15) & 1), n = 0;
	for (int pass = 0; pass < (draw ? 2 : 1); ++pass) {
		for (int y = 0; y < 7; ++y)
			for (int x = 0; x < 31; ++x) {
				int tx = (64 + x + hofs) & (bw - 1), ty = (sy0 + y + vofs) & (bh - 1);
				int block = (tx >> 8) + (ty >> 8) * (bw >> 8);
				uint16_t ent = emu_read16(e, scr + block * 0x800 + (((ty & 255) >> 3) * 32 + ((tx & 255) >> 3)) * 2);
				int px = tx & 7, py = ty & 7;
				if (ent & 0x400) px = 7 - px;
				if (ent & 0x800) py = 7 - py;
				uint8_t b = emu_read8(e, chr + (ent & 0x3FF) * 32 + py * 4 + px / 2);
				int idx = px & 1 ? b >> 4 : b & 15;
				if (!idx) continue;
				if (pass == 0) {
					++n;
					continue;
				}
				int ox = cx - 15 + x, oy = cy - 3 + y;
				if (ox < 0 || oy < 0 || ox >= GBA_W || oy >= GBA_H) continue;
				uint16_t c = emu_read16(e, 0x05000000 + ((ent >> 12) * 16 + idx) * 2);
				uint32_t r = c & 31, g = (c >> 5) & 31, bl = (c >> 10) & 31;
				out[oy * GBA_W + ox] = 0xFF000000 | ((bl << 3 | bl >> 2) << 16) | ((g << 3 | g >> 2) << 8) | (r << 3 | r >> 2);
			}
		if (pass == 0 && n < 120) return false;
	}
	return true;
}

/* where a robo stands on the Holosseum picture (CRGX-8): false outside the arena */
static bool crgx_robo_at(Emu* e, int k, int* px, int* py) {
	int32_t x = (int32_t) emu_read32(e, CRGX_ROBO + k * CRGX_ROBO_NEXT), z = (int32_t) emu_read32(e, CRGX_ROBO + k * CRGX_ROBO_NEXT + 4);
	if (x < 8 * 4096 || x > 56 * 4096 || z < 8 * 4096 || z > 52 * 4096) return false;
	*px = (int) (((int64_t) x * 21 + 539 * 4096) / 40960);
	*py = (int) (((int64_t) z * 233 + 120 * 4096) / 409600);
	return true;
}

/* In a battle with Holosseum info taken: that picture with the robos marked (CRGX-8) */
static const uint32_t* crgx_live_view(Emu* live, const char* rom) {
	BIG(uint32_t, out, GBA_W * GBA_H);
	if (!out) return NULL; /* (no memory for it: issue #140) */
	(void) rom;
	int idx = crgxMapIdx;
	uint32_t (*const crgxMap)[GBA_W * GBA_H] = idx < 0 ? NULL : crgxMapGet();
	if (!crgxMap || !crgx_battle(live)) return NULL;
	memcpy(out, crgxMap[idx], PICTURE_BYTES);
	int px, py;
	if (crgx_robo_at(live, 1, &px, &py)) crgx_label(live, 12, out, px, py, true);
	if (crgx_robo_at(live, 0, &px, &py)) crgx_label(live, 4, out, px, py, true);
	return out;
}

/* ------------------------------------------------------ Cruis'n Velocity
 *
 * After the last line the game's time box reads 0 and its results page adds up the laps' times
 * (0x03003565: three bytes a lap, minutes, seconds, hundredths); the HUD box shows that total. */
enum { CRV_KEEP = 0xF0000002u };

/* the lap box's second digit (the sprite at x 125: tile 512 + 2 * the laps), 0 when it isn't drawn */
static int crv_laps(Emu* e) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a1 = emu_read16(e, 0x07000002 + i * 8);
		int tile = emu_read16(e, 0x07000004 + i * 8) & 0x3FF;
		if ((a0 & 0x300) != 0x200 && (a1 & 0x1FF) >= 118 && (a1 & 0x1FF) <= 135 && tile >= 512 && tile <= 530) return (tile - 512) / 2;
	}
	return 0;
}

/* The lap the car is on (0x0300355A) is past the laps: the last line is crossed. The lap box's
 * sprites stay in OAM through the results, parked off screen. */
static bool crv_finished(Emu* e) {
	int laps = crv_laps(e);
	return laps > 0 && emu_read8(e, 0x0300355A) > laps;
}

/* the time box's six digit sprites by OAM slot, left to right */
static bool crv_digit_sprites(Emu* e, int* slots) {
	int n = 0, xs[6];
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a1 = emu_read16(e, 0x07000002 + i * 8);
		int tile = emu_read16(e, 0x07000004 + i * 8) & 0x3FF;
		if ((a0 & 0x300) == 0x200 || (a0 & 0xFF) > 12 || (a1 & 0x1FF) >= 64 || tile < 512 || tile > 530) continue;
		if (n == 6) return false;
		int k = n++;
		for (; k > 0 && xs[k - 1] > (a1 & 0x1FF); --k) xs[k] = xs[k - 1], slots[k] = slots[k - 1];
		xs[k] = a1 & 0x1FF, slots[k] = i;
	}
	return n == 6;
}

static int crv_retile(Emu* e, int* oamIndex, uint16_t* tile) {
	int laps = crv_laps(e);
	if (laps <= 0 || emu_read8(e, 0x0300355A) <= laps || !crv_digit_sprites(e, oamIndex)) return 0;
	unsigned total = 0;
	for (int i = 0; i < laps; ++i) {
		unsigned m = emu_read8(e, 0x03003565 + 3 * i), s = emu_read8(e, 0x03003566 + 3 * i), c = emu_read8(e, 0x03003567 + 3 * i);
		if (s >= 60 || c >= 100) return 0;
		total += (m * 60 + s) * 100 + c;
	}
	/* (the page's own adding misprints a total whose hundredths come to exactly 100, or seconds to 60) */
	unsigned t[3] = { total / 6000, total / 100 % 60, total % 100 };
	if (t[0] > 99) return 0;
	for (int i = 0; i < 3; ++i) tile[2 * i] = 512 + 2 * (t[i] / 10), tile[2 * i + 1] = 512 + 2 * (t[i] % 10);
	return 6;
}

/* hud.keep: the PAUSED page and its questions (0x03002448 is 0 once the race is unloaded), and the
 * race's results page (0x03002054 is the page: 0x10, then 0x11 for the standings) */
static uint32_t crv_virt(Emu* e, uint32_t addr) {
	if (addr != CRV_KEEP) return 0;
	bool paused = emu_read8(e, 0x03000020) == 1 && emu_read8(e, 0x03000002) == 0x10 && emu_read32(e, 0x03002448) != 0;
	bool results = emu_read8(e, 0x03000020) == 1 && emu_read32(e, 0x03002054) == 0x10 && crv_finished(e);
	return paused || results;
}

/* ------------------------------------------------------ Pokemon Mystery Dungeon: Red Rescue Team
 *
 * USA (pmd_moved for the others): gDungeon, the pointer to the floor being played (0 elsewhere) */
#define PMD_DUNGEON 0x0203B418u

/* ------------------------------------------------------ Mario Pinball Land
 *
 * MPL-3: the HUD below laid out as the game lays it out paused. Playing,
 * the game slides the lives, the score, the blue coins (and in some rooms a second star
 * counter) off the screen a moment after each change; START brings them all in (those the room
 * has: no score in Toad's shop, no lives in Time Attack). A third copy of the game is paused
 * from the live game's moment, and where its sprites are once they've slid in is where the HUD
 * picture draws the live game's own (the same sprites by their number in the sprite table:
 * their pictures, kept up to date while off the screen, stay the live game's). Done again in
 * a new room and when a counter gets another digit or the stars change. */
static Emu mplEmu;
static bool mplEmuOpen;
static char mplRom[1024];
static uint8_t* mplJob;
static size_t mplJobSize;
static pthread_t mplThread;
static WorkHandoff mplWork; /* WORK_READY: mplPaused and mplOam are the copy's */
static bool mplPaused;
static uint16_t mplOam[512];
/* mpl_place's own (the frame thread's): the paused layout taken (`pause`, `have`), the key it was
 * taken for, frames until START is tried again, and whether the HUD split places sprites by it.
 * Forgotten by profiles_shutdown (the next game's isn't this one's) */
static struct {
	bool have, placing;
	uint32_t key, retry;
	uint16_t pause[512];
} mplLayout;

/* the pause's words: 16x16 priority-1 sprites in the middle of the screen */
static int mpl_middle(const uint16_t* oam) {
	int n = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a = oam[i * 4], b = oam[i * 4 + 1], c = oam[i * 4 + 2];
		int y = a & 0xFF, x = b & 0x1FF;
		if ((a & 0x0300) == 0x0200 || (a >> 14) || (b >> 14) != 1 || ((c >> 10) & 3) != 1) continue;
		n += y >= 32 && y < 124 && x >= 32 && x < 208;
	}
	return n;
}

static void* mpl_worker(void* arg) {
	(void) arg;
	Emu* e = &mplEmu;
	bool paused = false;
	if (!mplEmuOpen) mplEmuOpen = emu_open(e, mplRom, NULL, false);
	if (mplEmuOpen && emu_state_load(e, mplJob)) {
		uint16_t before[512];
		emu_oam_read(e, before);
		/* START, then the slide (a pixel a frame: 16, 32 for Time Attack's coins) */
		for (int i = 0; i < 4; ++i) emu_frame_blind(e, K_START);
		for (int i = 0; i < 48; ++i) emu_frame_blind(e, 0);
		emu_oam_read(e, mplOam);
		paused = mpl_middle(mplOam) >= mpl_middle(before) + 4;
	}
	mplPaused = paused;
	work_publish(&mplWork, WORK_READY);
	return NULL;
}

static int mpl_digits(uint32_t v) {
	int n = 1;
	while (v >= 10) v /= 10, ++n;
	return n;
}

/* a HUD piece that slides: 16x16, priority 1, in the top rows (palettes 0 and 2) or the
 * bottom left corner (palettes 0-4), on the screen */
static bool mpl_slider(uint16_t a, uint16_t b, uint16_t c) {
	if ((a & 0x0300) == 0x0200 || (a >> 14) || (b >> 14) != 1 || ((c >> 10) & 3) != 1) return false;
	int y = a & 0xFF, x = b & 0x1FF, pal = c >> 12;
	if (y >= 160) y -= 256;
	if (x >= 256) x -= 512;
	if (y <= -16 || y >= 160 || x <= -16 || x >= 240) return false;
	return (y <= 19 && (pal == 0 || pal == 2)) || (x <= 60 && y >= 112 && pal <= 4);
}

/* the copy's answer taken: its paused layout, or START tried again in a second (a ball being
 * launched ignores it) */
static void mpl_take(bool on) {
	if (mplThread) pthread_join(mplThread, NULL), mplThread = 0;
	work_reset(&mplWork);
	if (mplPaused && on) memcpy(mplLayout.pause, mplOam, sizeof(mplLayout.pause)), mplLayout.have = true;
	else mplLayout.retry = 60;
}

static void mpl_place(Emu* live, const char* rom, bool on) {
	if (work_state(&mplWork) == WORK_READY) mpl_take(on);
	if (!on) {
		if (mplLayout.placing) emu_hud_place(NULL, NULL), mplLayout.placing = false;
		mplLayout.have = false, mplLayout.key = 0, mplLayout.retry = 0;
		return;
	}
	/* what the layout goes by: the room, each counter's digits, the stars */
	uint32_t k = emu_read8(live, 0x03000030) | 0x100u;
	k = k * 31 + (uint32_t) mpl_digits(emu_read32(live, 0x03000000));
	k = k * 31 + (uint32_t) mpl_digits(emu_read32(live, 0x03000004));
	k = k * 31 + (uint32_t) mpl_digits(emu_read32(live, 0x03000008));
	k = k * 31 + (uint32_t) mpl_digits(emu_read32(live, 0x0300000C));
	k = k * 31 + emu_read32(live, 0x03000014);
	if (mplLayout.retry && --mplLayout.retry == 0) mplLayout.key = 0;
	if (k != mplLayout.key && work_state(&mplWork) == WORK_IDLE) {
		size_t sz = emu_state_size(live);
		if (sz > mplJobSize) free(mplJob), mplJob = malloc(sz), mplJobSize = mplJob ? sz : 0;
		if (mplJob && emu_state_save(live, mplJob)) {
			mplLayout.key = k;
			snprintf(mplRom, sizeof(mplRom), "%s", rom);
			work_begin(&mplWork);
			/* in exact runs (the tests), and with no threads, done here */
			if (emu_sync_work() || pthread_create(&mplThread, NULL, mpl_worker, NULL)) {
				mplThread = 0, mpl_worker(NULL);
				if (work_state(&mplWork) == WORK_READY) mpl_take(true);
			}
		}
	}
	if (!mplLayout.have) return;
	/* the live game's sliding pieces where the paused copy has the same ones (the same
	 * picture, palette, shape and size); emu_hud_place keeps its own copy */
	uint16_t oam[512];
	emu_oam_read(live, oam);
	uint8_t how[128];
	uint16_t ab[128][2];
	for (int i = 0; i < 128; ++i) {
		const uint16_t* p = &mplLayout.pause[i * 4];
		const uint16_t* l = &oam[i * 4];
		how[i] = 0;
		if (mpl_slider(p[0], p[1], p[2]) && p[2] == l[2] && (p[0] >> 14) == (l[0] >> 14) && (p[1] >> 14) == (l[1] >> 14))
			how[i] = 1, ab[i][0] = p[0], ab[i][1] = p[1];
	}
	emu_hud_place(how, ab);
	mplLayout.placing = true;
}

/* ------------------------------------------------------ profiles_shutdown
 *
 * Called by second_close at every game's end (and a core's deinit): the live views' and workers'
 * own state (the copies beside the game, the frame thread's counts and layouts), then
 * composers_forget's. */
static void gta_forget(void);
static void crgx_forget(void);
static void mpt_forget(void);
static void composers_forget(void);
void profiles_shutdown(void) {
	work_stop(&mmbnWork), work_stop(&mmbn4Run.work), work_stop(&mmbn6Run.work), work_stop(&bgdWork), work_stop(&mmbnDescWork);
	if (mmbnThread) pthread_join(mmbnThread, NULL), mmbnThread = 0;
	if (mmbnDescThread) pthread_join(mmbnDescThread, NULL), mmbnDescThread = 0;
	mmbn_iso_forget(&mmbn4Run), mmbn_iso_forget(&mmbn6Run); /* (Battle Network 4's and 6's maps: the copy, its map, the counts) */
	if (bgdThread) pthread_join(bgdThread, NULL), bgdThread = 0;
	if (mplThread) pthread_join(mplThread, NULL), mplThread = 0;
	if (mmbnEmuOpen) emu_close(&mmbnEmu), mmbnEmuOpen = false;
	if (mmbnDescEmuOpen) emu_close(&mmbnDescEmu), mmbnDescEmuOpen = false;
	if (bgdEmuOpen) emu_close(&bgdEmu), bgdEmuOpen = false;
	if (mplEmuOpen) emu_close(&mplEmu), mplEmuOpen = false;
	free(mmbnMap.px);
	memset(&mmbnMap, 0, sizeof(mmbnMap));
	free(mmbnJob), mmbnJob = NULL, mmbnJobSize = 0;
	free(mmbnDescJob), mmbnDescJob = NULL, mmbnDescJobSize = 0;
	free(bgdMap.px);
	memset(&bgdMap, 0, sizeof(bgdMap));
	free(bgdJob), bgdJob = NULL, bgdJobSize = 0;
	free(mplJob), mplJob = NULL, mplJobSize = 0;
	work_reset(&mmbnWork), work_reset(&bgdWork), work_reset(&mplWork), work_reset(&mmbnDescWork);
	/* Mario Pinball Land's pause layout (the last game's not taken by the next) */
	mplPaused = false;
	if (mplLayout.placing) emu_hud_place(NULL, NULL);
	memset(&mplLayout, 0, sizeof(mplLayout));
	/* the Battle Network views' own counts and the last chip description */
	mmbnSettledArea = mmbnEarlyArea = 0, mmbnSettledFor = mmbnEarly = 0;
	mmbnDescHave = mmbnDescKeyed = false, mmbnDescTries = mmbnDescWait = 0;
	/* Baldur's Gate's settle count and its X, read from the cartridge again */
	bgdSettledKey = 0, bgdSettledFor = 0, bgdXMade = false;
	/* the composers' pictures given back (issue #140), and what said what they held */
	gta_forget();
	crgx_forget();
	mpt_forget();
	big_free_all();
	composers_forget();
}

/* ------------------------------------------------------ Pokémon Pinball: Ruby & Sapphire PLUS's logo
 *
 * v1.1.6's title (its addresses: pp_plus, by the same checksum): its
 * lettering runs to row 143, its white outline (put back round the logo) 2 rows more; rev 2: test builds cut it
 * (PP-16). A recipe of its own, so the game list makes it as the game does. */
static const LogoFor ppLogos[] = {
	{ 0x58c582ac, "Pokémon Pinball: Ruby & Sapphire PLUS", { .wait = 1440, .layer = 1, .maxY = 146, .lightEdgeClear = true, .rev = 2 } },
};

/* ---------------------------------------- Grand Theft Auto Advance
 *
 * docs/games/grand-theft-auto.md. The logo but in the city: while the game draws its HUD, BG1
 * (the minimap, the cluster at the top right, the area's name, the game's messages) and the HUD's
 * sprites (the minimap's markers, the weapon box) are split off (hud): the minimap goes to the
 * second screen twice as big at the top left (GTA-3), the cluster to its bottom right (GTA-4), the
 * area's name (rows 144-151) to the top right (GTA-7), and the messages (BG1's rows 60-143) back onto
 * the game screen (GTA-5). USA and Europe share it all.
 *   DISPCNT     0x1741 in the city (mode 1, BG1 on); the pause menu and the Wasted / Busted cards
 *               0x0101 (BG0 alone), the title 0x0B00 and conversations 0x0F00 (mode 0)
 *   BG1CNT      0x1308 in the city: map at 0x06009800 (screen 0x13), tiles at 0x06008000
 *   GTA_BG1MAP  the minimap is BG1's 6 x 6 tile block at rows 1-6, columns 1-6, always the same
 *               tiles (drawn into): 0x0B0-0x0B5 down column 1, 0x0B6-0x0BB column 2, 0x168-0x17F
 *               columns 3-6; blank BG1 is tile 0x0E8
 */
#define GTA_BG1MAP 0x06009800
/* 1 while BG1's map holds the minimap's tile block (its four corners) */
#define GTA_V_MINIMAP 0xF0000001
/* 1 in the city: the HUD's registers (as hud.on's) and the minimap's block (GTA-3, GTA-9) */
#define GTA_V_CITY 0xF0000002

static int gta_tile(Emu* e, int row, int col) {
	return emu_read16(e, GTA_BG1MAP + (row * 32 + col) * 2) & 0x3FF;
}

static bool gta_minimap(Emu* e) {
	return gta_tile(e, 1, 1) == 0x0B0 && gta_tile(e, 6, 1) == 0x0B5 && gta_tile(e, 1, 6) == 0x17A && gta_tile(e, 6, 6) == 0x17F;
}

static bool gta_city(Emu* e) {
	return (emu_read16(e, 0x04000000) & 0x0207) == 0x0201 && (emu_read16(e, 0x0400000A) & 0x1F0C) == 0x1308 && gta_minimap(e);
}

static uint32_t gta_virt(Emu* e, uint32_t addr) {
	if (addr == GTA_V_MINIMAP) return gta_minimap(e);
	if (addr == GTA_V_CITY) return gta_city(e);
	return 0;
}

/* The pause menu's city behind the HUD (GTA-9): on the hidden copy START (once it has faded in), down
 * three to Stats, A;
 * its art is BG1 alone (with the backdrop colour, near-black) until the figures scroll in on BG0,
 * once the fade-in has ended (BLDCNT 0). Checked: mostly blue and near-black. Every colour halved.
 * The picture never changes, so it's kept (per game code) and later captures reuse it without
 * running the copy. */
BIG_FILE(uint32_t, gtaBack, GBA_W * GBA_H)
static char gtaBackCode[4];
static bool gtaBackOk;
static pthread_mutex_t gtaBackLock = PTHREAD_MUTEX_INITIALIZER;
/* (as the game ends: its picture is given back with the others) */
static void gta_forget(void) {
	pthread_mutex_lock(&gtaBackLock);
	gtaBackOk = false;
	pthread_mutex_unlock(&gtaBackLock);
}

static const char* gta_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "wrong size";
	uint32_t* const gtaBack = gtaBackGet();
	if (!gtaBack) return "out of memory"; /* (issue #140) */
	char code[4];
	for (int i = 0; i < 4; ++i) code[i] = (char) emu_read8(s, 0x080000AC + i);
	pthread_mutex_lock(&gtaBackLock);
	bool have = gtaBackOk && !memcmp(code, gtaBackCode, 4);
	if (have) memcpy(out, gtaBack, PICTURE_BYTES);
	pthread_mutex_unlock(&gtaBackLock);
	if (have) return NULL;
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (!gta_city(s)) return "not in the city";
	aw_run(s, K_START, 4);
	int f = 0;
	for (; f < 60 && (emu_read16(s, 0x04000000) & 0x0F07) != 0x0101 && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (f >= 60) return "START didn't open the pause menu";
	/* (it fades in from black over about 60 frames, and takes no presses till then) */
	for (f = 0; f < 120 && emu_read16(s, 0x04000050) && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (f >= 120) return "the pause menu didn't finish fading in";
	aw_run(s, 0, 10);
	for (int i = 0; i < 3; ++i) aw_run(s, K_DOWN, 4), aw_run(s, 0, 12);
	aw_run(s, K_A, 4);
	for (f = 0; f < 60 && (emu_read16(s, 0x04000000) & 0x0707) != 0x0700 && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (f >= 60) return "the Stats page didn't open";
	for (f = 0; f < 120 && emu_read16(s, 0x04000050) && !emu_cancelled(s); ++f) aw_run(s, 0, 1);
	if (f >= 120) return "the Stats page didn't finish fading in";
	size_t sz = emu_state_size(s);
	void* st = malloc(sz);
	if (!st || !emu_state_save(s, st)) {
		free(st);
		return "out of memory";
	}
	/* (layer switches take effect as the registers are written: the state loaded again) */
	emu_layers(s, 0x02);
	emu_state_load(s, st);
	emu_frame(s, 0);
	emu_layers(s, 0x1F);
	free(st);
	/* (the art: 58% blue, 38% near-black, no yellow; the menu's words are yellow) */
	const uint32_t* fb = emu_fb(s);
	int blue = 0, dark = 0, yellow = 0;
	for (int i = 0; i < GBA_W * GBA_H; ++i) {
		uint32_t c = fb[i];
		int r = c & 0xFF, g = c >> 8 & 0xFF, b = c >> 16 & 0xFF;
		if (b >= 100 && r < 60 && g < 100) ++blue;
		else if (r < 40 && g < 40 && b < 70) ++dark;
		else if (r > 200 && g > 150 && b < 80) ++yellow;
	}
	if (blue < GBA_W * GBA_H * 2 / 5 || dark < GBA_W * GBA_H / 4 || blue + dark < GBA_W * GBA_H * 19 / 20 || yellow > 20)
		return "not the pause menu's city";
	for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] = (fb[i] & 0xFF000000) | (fb[i] >> 1 & 0x7F7F7F);
	pthread_mutex_lock(&gtaBackLock);
	memcpy(gtaBack, out, PICTURE_BYTES);
	memcpy(gtaBackCode, code, 4);
	gtaBackOk = true;
	pthread_mutex_unlock(&gtaBackLock);
	return NULL;
}

/* ------------------------------------------------------ Kurukuru Kururin's still backgrounds
 *
 * hud.bgLive: each world's own block, the pattern that covers most of what is
 * seen of its scenery over the whole course. Most are tile sheets: w x h tiles from f, rows 0x20 apart, as the game
 * keeps them */
#define SHEET_ROW4(f) (f), (f) + 1, (f) + 2, (f) + 3
#define SHEET_ROW8(f) SHEET_ROW4(f), SHEET_ROW4((f) + 4)
#define SHEET4X4(f) SHEET_ROW4(f), SHEET_ROW4((f) + 0x20), SHEET_ROW4((f) + 0x40), SHEET_ROW4((f) + 0x60)
#define SHEET8X8(f)                                                                                                            \
	SHEET_ROW8(f), SHEET_ROW8((f) + 0x20), SHEET_ROW8((f) + 0x40), SHEET_ROW8((f) + 0x60), SHEET_ROW8((f) + 0x80),           \
	    SHEET_ROW8((f) + 0xA0), SHEET_ROW8((f) + 0xC0), SHEET_ROW8((f) + 0xE0)
static const uint16_t sheet8x8_1008[] = { SHEET8X8(0x1008) }, sheet4x4_1380[] = { SHEET4X4(0x1380) },
                      sheet4x4_A19C[] = { SHEET4X4(0xA19C) }, sheet8x8_A118[] = { SHEET8X8(0xA118) };
static const uint16_t kkkSparkles[] = { 0x10AD, 0x10AE, 0x10CD, 0x10CE };
/* their colours, which the game twinkles, as the level first shows them */
static const uint16_t kkkSparkleColours[] = { 0x3806, 0x1887, 0x154D, 0x0E33, 0x0719, 0x03FF, 0x240A, 0x3092,
	                                          0x3D1A, 0x51BC, 0x667F, 0x3085, 0x38E5, 0x4165, 0x5226, 0x66E7 };
/* by world, 0x03004420 (1-10; 0x03004421 the level, 0-2); Training and Challenge: the block found as the level opens */
static const StillArea kkkStill[] = {
	/* Ghost Castle: the red lattice, the floor's, seen over BG3's bricks */
	{ { 0x03004420, 0xFF, 10, 1 }, { .layers = 1u << 2, .w = 4, .h = 4, .blk = sheet4x4_A19C } },
	/* Cloud Land: the floor's cloud scales (its clouds are objects) */
	{ { 0x03004420, 0xFF, 6, 1 }, { .layers = 1u << 2, .w = 8, .h = 8, .blk = sheet8x8_A118 } },
	{ { 0x03004420, 0xFFFF, 0x0007, 2 }, { .layers = 1u << 2, .w = 8, .h = 8, .blk = sheet8x8_A118 } }, /* Star Land 1: the floor's lattice */
	/* Star Land 2 and 3: their sparkles */
	{ { 0x03004420, 0xFFFF, 0x0107, 2, true, 0x0207 },
	  { .layers = 1u << 3, .w = 2, .h = 2, .blk = kkkSparkles, .colourBank = 1, .colours = kkkSparkleColours } },
	{ { 0x03004420, 0xFF, 2, 1 }, { .layers = 1u << 3, .w = 4, .h = 4, .blk = sheet4x4_1380 } }, /* Ocean */
	{ { 0x03004420, 0xFF, 1, 1 }, { .layers = 1u << 3, .w = 8, .h = 8, .blk = sheet8x8_1008 } }, /* Grasslands */
	{ { 0x03004420, 0xFF, 3, 1 }, { .layers = 1u << 3, .w = 8, .h = 8, .blk = sheet8x8_1008 } }, /* Jungle */
	{ { 0x03004420, 0xFF, 4, 1 }, { .layers = 1u << 3, .w = 8, .h = 8, .blk = sheet8x8_1008 } }, /* Cake Land */
	{ { 0x03004420, 0xFF, 5, 1 }, { .layers = 1u << 3, .w = 8, .h = 8, .blk = sheet8x8_1008 } }, /* Cave */
	{ { 0x03004420, 0xFF, 8, 1 }, { .layers = 1u << 3, .w = 8, .h = 8, .blk = sheet8x8_1008 } }, /* Ice Land */
	{ { 0x03004420, 0xFF, 9, 1 }, { .layers = 1u << 3, .w = 8, .h = 8, .blk = sheet8x8_1008 } }, /* Machine Land */
	{ { 0 } },
};

/* ------------------------------------------------------ Mario Power Tennis's score band
 *
 * The last score under the court (MPT-4): the score the
 * game shows over the court after each point ("15 - 0", orange digits) and
 * each game ("0 - 1", green), between the players' heads: sprites fixed to
 * its screen, so in the HUD split's picture. Taken once its box has held
 * still for 4 frames, shown once it has gone from the top screen, kept until
 * the next; emptied when the points and games are all 0 (a new set or match),
 * when the game jumps (a state loaded, a rewind, a restart: mpt_band(NULL...))
 * and by profiles_shutdown (another game's score isn't this one's). */
#define MPT_SCORE 0x020002BC /* points P1, P2, then games P1, P2 */
/* the rows the score is looked for in, from MPT_ROW0: the box is never taller */
#define MPT_ROW0 60
#define MPT_ROWS 60
static struct {
	bool have;
	int still, w, h, x0;
	uint32_t pic[GBA_W * MPT_ROWS], last[GBA_W * MPT_ROWS];
	int lw, lh, lx0;
} mptBand;
static void mpt_forget(void) {
	mptBand.have = false, mptBand.still = 0, mptBand.lw = 0;
}
static void mpt_band(Emu* g, const uint32_t* hud, uint32_t clear, uint32_t* px, int rows) {
	if (!g) { /* the game jumped (twins_jump): the score kept is another moment's (MPT-4) */
		mpt_forget();
		return;
	}
	if (!emu_read32(g, MPT_SCORE)) mptBand.have = false;
	/* (the score's rows, about 70-110: from 60, below a stat board (rows
	 * 0-56), to 120, above the point counter (rows 128-159); with the players'
	 * heads at both edges (columns 17-35 and 205-223: Change Court, green
	 * too, reaches 32-205 and was taken for a score, found on the device),
	 * and big digits between) */
	int y0 = -1, y1 = -1, x0 = GBA_W, x1 = -1, digits = 0;
	bool left = false, right = false;
	for (int y = MPT_ROW0; y < MPT_ROW0 + MPT_ROWS; ++y)
		for (int x = 0; x < GBA_W; ++x) {
			uint32_t v = hud[y * GBA_W + x];
			if ((v & 0xFFFFFF) == clear) continue;
			if (y0 < 0) y0 = y;
			y1 = y;
			if (x < x0) x0 = x;
			if (x > x1) x1 = x;
			if (x < 24) left = true;
			if (x >= GBA_W - 24) right = true;
			int r = v & 0xFF, gr = (v >> 8) & 0xFF, bl = (v >> 16) & 0xFF;
			if ((gr > r + 40 && gr > bl + 40) || (r > bl + 80 && gr > bl + 40)) ++digits; /* (green, or orange) */
		}
	/* (it's 39 rows; a stray sprite's row above it now and then: kept to the
	 * band's rows, from its bottom) */
	if (y0 >= 0 && y1 - y0 + 1 > rows) y0 = y1 - rows + 1;
	int w = x1 - x0 + 1, h = y1 - y0 + 1;
	bool up = left && right && digits > 400 && h > 16;
	if (up) {
		/* (its box held still: the digits are, but something in it changes
		 * from frame to frame now and then) */
		bool same = w == mptBand.lw && h == mptBand.lh && x0 == mptBand.lx0;
		for (int y = 0; y < h; ++y) memcpy(&mptBand.last[y * w], &hud[(y0 + y) * GBA_W + x0], sizeof(uint32_t) * w);
		mptBand.lw = w, mptBand.lh = h, mptBand.lx0 = x0;
		mptBand.still = same ? mptBand.still + 1 : 0;
		if (mptBand.still >= 4) {
			for (int i = 0; i < w * h; ++i)
				mptBand.pic[i] = (mptBand.last[i] & 0xFFFFFF) == clear ? 0xFF000000u : mptBand.last[i] | 0xFF000000u;
			mptBand.w = w, mptBand.h = h, mptBand.x0 = x0;
			mptBand.have = true;
		}
	} else {
		mptBand.still = 0, mptBand.lw = 0;
	}
	/* (not while the game's own is up on the top screen: never on both) */
	if (!mptBand.have || up) return;
	int top = (rows - mptBand.h) / 2;
	for (int y = 0; y < mptBand.h; ++y)
		memcpy(&px[(top + y) * GBA_W + mptBand.x0], &mptBand.pic[y * mptBand.w], sizeof(uint32_t) * mptBand.w);
}

/* ------------------------------------------------------ Godzilla: Domination!
 *
 * A battle's HUD is all of BG3 (screen 0x1D, tiles 3, priority 0): each monster's health bar and
 * name in its corner (the top two always, the bottom two with three or four monsters) and the
 * round timer at the top centre, rows 0-23 and 136-159; PAUSE is BG3 too, in the middle. */
#define GZD_GRID 428     /* the title's first sprite tile after the lettering (the grid, Press Start) */
#define GZD_GRID_J 538  /* the same in Japan's title */
/* the logo is centred below this row (hud.logoTop; 0 would take the middle band's top, row 24):
 * centred on the screen, between the bars, on whole pixels: rows 38-124 (87 rows tall without its
 * rim), Japan's 25-136 (112, GZD_LOGO_TOP_J), clear of the names (rows 17-23 and 137-143) */
#define GZD_LOGO_TOP 3
#define GZD_LOGO_TOP_J 2

/* Europe (AG4P): the language screen first (A: English), then the USA title */
static void gzd_eur(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 800 }, { K_A, 4 }, { 0, 900 } };
	SET_LOGO_STEPS(p, steps);
}

/* The arena (GZD-7) and the tags (GZD-8): a battle's whole city made by a copy of the game beside it, walking
 * its camera across the city, shrunk into the band between the bars; each monster's results tag where it stands.
 * Addresses: the camera's layer bounds and positions and the monsters' table (Japan's IWRAM 0x60 higher), the
 * tags' graphics and colours in the cartridge (docs/games/godzilla-domination.md, "Addresses"). */
#define GZD_BOUND_X0 0x030042D8 /* BG0's least x (halfword); +8: its right edge, +0x10: least y, +0x18: bottom edge */
#define GZD_CAM_X 0x03004300    /* BG0's camera, 16.16; +0x10: y */
#define GZD_MON 0x03002F00      /* the monsters' table, 0xF8 apart: health (byte) at +2, x and y (16.16) at +0x30, +0x34 */
#define GZD_MON_N 4
#define GZD_BAND_Y 24 /* the band between the bars: rows 24-135 */
#define GZD_BAND_H 112
#define GZD_STEP 8       /* the copy's camera, pixels a frame (a jump leaves the city unstreamed) */
#define GZD_REFRESH 600  /* frames of a battle between pictures (wrecked buildings) */
#define GZD_MAX_W 1024
#define GZD_MAX_H 1024
typedef struct {
	const char* code;
	uint32_t off, tags, tagPal;
} GzdRegion;
static const GzdRegion gzdRegions[] = {
	{ "AG4E", 0, 0x0826DAFC, 0x08114C78 },
	{ "AG4P", 0, 0x0826C7B4, 0x08114C10 },
	{ "AG4J", 0x60, 0x0823FC90, 0x0806725C },
};
typedef struct {
	bool done, failed;
	int x0, y0, w, h;   /* the city in the camera's coordinates: its left and top, its size */
	int mw, mh;         /* the picture's size (into the band) */
	uint32_t* px;       /* mw x mh */
} GzdMap;
static GzdMap gzdMap[2];  /* the one shown, and the next being made */
static int gzdShown = -1; /* gzdMap's index shown, -1: none yet */
static pthread_t gzdThread;
static WorkHandoff gzdWork;
static uint8_t* gzdJob;
static size_t gzdJobSize;
static char gzdRom[1024];
static Emu gzdEmu;
static bool gzdEmuOpen;
static const GzdRegion* gzdR;
static uint32_t gzdTags[GZD_MON_N][16 * 8]; /* (0: transparent) */
static bool gzdTagsMade;
static uint32_t gzdBattleFrames, gzdMadeAt, gzdFailedAt;
static int gzdLastCamX, gzdLastCamY;
static bool gzdWasBattle;

static const GzdRegion* gzd_region(Emu* e) {
	char code[5] = { 0 };
	for (int i = 0; i < 4; ++i) code[i] = (char) emu_read8(e, 0x080000AC + i);
	for (size_t i = 0; i < COUNT(gzdRegions); ++i)
		if (!strcmp(code, gzdRegions[i].code)) return &gzdRegions[i];
	return NULL;
}

/* a battle's HUD up: the profile's own hud.on probes (GZD-3) */
static bool gzd_battle(Emu* e) {
	return (emu_io16(e, 0x00) & 0x0807) == 0x0800 && (emu_io16(e, 0x0E) & 0x1F0F) == 0x1D0C &&
	       emu_read32(e, 0x0600C024) == 0xEEE00000 && emu_read32(e, 0x0600C144) == 0xEEEEEEEE;
}

/* the game's own fade: BG0 darkened (BLDCNT's brightness down on it) by BLDY's amount, 0 to 16 */
static int gzd_fade(Emu* e) {
	if ((emu_io16(e, 0x50) & 0x00C1) != 0x00C1) return 0;
	int y = emu_io16(e, 0x54) & 0x1F;
	return y > 16 ? 16 : y;
}

/* the GBA colour as the pictures hold it (0xAABBGGRR) */
static uint32_t gzd_rgb(uint16_t v) {
	uint32_t R = v & 31, G = (v >> 5) & 31, B = (v >> 10) & 31;
	return 0xFF000000 | (B << 3 | B >> 2) << 16 | (G << 3 | G >> 2) << 8 | (R << 3 | R >> 2);
}

/* a colour darkened as the game's fade darkens BG0: bright 16 as it is, 0 black (the arena and its tags together, GZD-8) */
static uint32_t gzd_dim(uint32_t p, int bright) {
	if (bright >= 16) return p;
	return 0xFF000000 | (((p >> 16 & 0xFF) * bright / 16) << 16) | (((p >> 8 & 0xFF) * bright / 16) << 8) | ((p & 0xFF) * bright / 16);
}

/* the results' tags, from the cartridge: two 8x8 tiles side by side each, entry 0 transparent */
static void gzd_tags_make(Emu* e) {
	if (gzdTagsMade || !gzdR) return;
	for (int k = 0; k < GZD_MON_N; ++k)
		for (int half = 0; half < 2; ++half)
			for (int r = 0; r < 8; ++r)
				for (int c = 0; c < 8; ++c) {
					uint8_t b = emu_read8(e, gzdR->tags + k * 0x40 + half * 32 + r * 4 + c / 2);
					int v = c & 1 ? b >> 4 : b & 15;
					gzdTags[k][r * 16 + half * 8 + c] = v ? gzd_rgb(emu_read16(e, gzdR->tagPal + 2 * v)) : 0;
				}
	gzdTagsMade = true;
}

/* (the worker) the copy's camera held at (x, y): both bounds of each axis set to it */
static void gzd_pin(Emu* e, int x, int y) {
	uint32_t b = GZD_BOUND_X0 + gzdR->off;
	emu_write16(e, b, (uint16_t) x), emu_write16(e, b + 8, (uint16_t) (x + GBA_W));
	emu_write16(e, b + 0x10, (uint16_t) y), emu_write16(e, b + 0x18, (uint16_t) (y + GBA_H));
}

/* the camera where the screen is: BG0's x, and its y with the game's shake (0x03004320) on it, as the scroll is written */
static void gzd_cam(Emu* e, const GzdRegion* r, int* x, int* y) {
	*x = (int32_t) emu_read32(e, GZD_CAM_X + r->off) >> 16;
	*y = (int32_t) (emu_read32(e, GZD_CAM_X + 0x10 + r->off) + emu_read32(e, GZD_CAM_X + 0x20 + r->off)) >> 16;
}

/* (the worker) the camera walked toward (x, y): where it's held moved a few pixels a frame (the game draws the city as its
 * camera crosses it), then left until the camera, which the game eases there, stops; *cx, *cy: where it's held, *sx, *sy:
 * where the screen is then. false: the camera doesn't follow (the game paused, the battle over) */
static bool gzd_walk(Emu* e, int* cx, int* cy, int x, int y, int* sx, int* sy) {
	int still = 0, lx = INT32_MIN, ly = INT32_MIN;
	for (int f = 0; f < 400 && !work_stopping(&gzdWork); ++f) {
		int rx, ry;
		gzd_cam(e, gzdR, &rx, &ry);
		bool moved = rx != lx || ry != ly;
		lx = rx, ly = ry;
		if (*cx == x && *cy == y) {
			/* held there: done once the camera's there and stopped (two frames the same) */
			if (!moved && f > 0 && abs(rx - x) <= 2 && abs(ry - y) <= 2) {
				*sx = rx, *sy = ry;
				return true;
			}
			if (!moved && f > 0 && ++still >= 30) return false;
		} else if (!moved && f > 0 && ++still >= 30) {
			return false;
		} else if (moved) {
			still = 0;
		}
		if (*cx != x || *cy != y) {
			*cx += x > *cx ? (x - *cx < GZD_STEP ? x - *cx : GZD_STEP) : -(*cx - x < GZD_STEP ? *cx - x : GZD_STEP);
			*cy += y > *cy ? (y - *cy < GZD_STEP ? y - *cy : GZD_STEP) : -(*cy - y < GZD_STEP ? *cy - y : GZD_STEP);
		}
		gzd_pin(e, *cx, *cy);
		emu_frame_blind(e, 0);
	}
	return false;
}

/* (the worker) the first row of the camera's coordinates where BG0's map has a tile, looking at the screen's rows
 * (the city's top: above it BG0 is empty); -1: none on screen */
static int gzd_top_row(Emu* e, int cx, int cy) {
	uint32_t map = 0x06000000 + ((emu_io16(e, 0x08) >> 8) & 31) * 0x800;
	for (int r = 0; r < GBA_H; r += 8) {
		int ty = ((cy + r) >> 3) & 31;
		for (int c = 0; c < GBA_W; c += 8)
			if (emu_read16(e, map + (ty * 32 + (((cx + c) >> 3) & 31)) * 2) & 0x3FF) return (cy + r) & ~7;
	}
	return -1;
}

static void* gzd_worker(void* arg) {
	GzdMap* m = arg;
	Emu* e = &gzdEmu;
	struct timespec t0;
	clock_gettime(CLOCK_MONOTONIC, &t0);
	const char* why = NULL;
	void* st = NULL;
	uint32_t* canvas = NULL;
	if (!gzdEmuOpen) gzdEmuOpen = emu_open(e, gzdRom, NULL, false);
	if (!gzdEmuOpen && (why = "the ROM didn't open")) goto out;
	emu_layers(e, 0x1F);
	if (!emu_state_load(e, gzdJob) && (why = "the game's moment didn't load")) goto out;
	uint32_t b = GZD_BOUND_X0 + gzdR->off;
	int x0 = emu_read16(e, b), x1 = emu_read16(e, b + 8), y0 = emu_read16(e, b + 0x10), y1 = emu_read16(e, b + 0x18);
	if ((x1 - x0 < GBA_W || y1 - y0 < GBA_H || x1 - x0 > GZD_MAX_W || y1 - y0 > GZD_MAX_H) && (why = "the arena's size isn't one we know")) goto out;
	int cx, cy, sx, sy;
	gzd_cam(e, gzdR, &cx, &cy);
	st = malloc(emu_state_size(e));
	canvas = calloc((size_t) (x1 - x0) * (y1 - y0), 4);
	if ((!st || !canvas) && (why = "out of memory")) goto out;
	/* columns from the left edge to the right, each swept from the bottom up (then down the next) in stops of 128 rows,
	 * until a stop's top shows the city's top edge */
	int cols = (x1 - x0 - GBA_W + GBA_W - 17) / (GBA_W - 16) + 1, top = y0, stops = 0;
	int rows = 1;
	for (int y = y1 - GBA_H; y > y0; y -= 128) ++rows;
	bool topFound = false;
	for (int ci = 0; ci < cols && !work_stopping(&gzdWork); ++ci) {
		int x = cols > 1 ? x0 + (x1 - GBA_W - x0) * ci / (cols - 1) : x0;
		for (int k = 0; k < rows && !work_stopping(&gzdWork); ++k) {
			int ri = ci & 1 ? rows - 1 - k : k, y = y1 - GBA_H - ri * 128;
			if (y < y0) y = y0;
			if (topFound && y + GBA_H <= top) continue; /* (above the city: nothing to take) */
			if (!gzd_walk(e, &cx, &cy, x, y, &sx, &sy)) {
				if (!work_stopping(&gzdWork)) why = "the camera didn't follow";
				goto out;
			}
			if (!topFound || ci == 0) {
				int t = gzd_top_row(e, sx, sy);
				if (t > sy && (!topFound || t < top)) top = t, topFound = true;
			}
			if (gzd_fade(e) && (why = "the game faded")) goto out; /* (a darker picture: taken again later) */
			/* the screen with only the city and the skyline: drawn again from the same moment with the other layers off */
			emu_state_save(e, st);
			emu_layers(e, 0x03);
			emu_state_load(e, st);
			emu_frame(e, 0);
			gzd_cam(e, gzdR, &sx, &sy); /* (that frame's screen) */
			for (int r = 0; r < GBA_H; ++r) {
				int py = sy - y0 + r;
				if (py < 0 || py >= y1 - y0) continue;
				for (int c = 0; c < GBA_W; ++c) {
					int qx = sx - x0 + c;
					if (qx >= 0 && qx < x1 - x0) canvas[(size_t) py * (x1 - x0) + qx] = emu_fb(e)[r * GBA_W + c];
				}
			}
			emu_layers(e, 0x1F);
			emu_state_load(e, st);
			++stops;
		}
	}
	if (work_stopping(&gzdWork)) goto out;
	if (!topFound) top = y0;
	/* from the city's top to its bottom, its whole width, into the band: each pixel the mean of those under it */
	int W = x1 - x0, H = y1 - top;
	double sc = (double) GBA_W / W < (double) GZD_BAND_H / H ? (double) GBA_W / W : (double) GZD_BAND_H / H;
	int mw = (int) (W * sc), mh = (int) (H * sc);
	if (mw < 1 || mh < 1 || !(m->px = malloc((size_t) mw * mh * 4))) {
		why = "out of memory";
		goto out;
	}
	for (int dy = 0; dy < mh; ++dy) {
		int sy0 = dy * H / mh, sy1 = (dy + 1) * H / mh;
		if (sy1 <= sy0) sy1 = sy0 + 1;
		for (int dx = 0; dx < mw; ++dx) {
			int sx0 = dx * W / mw, sx1 = (dx + 1) * W / mw;
			if (sx1 <= sx0) sx1 = sx0 + 1;
			unsigned a = 0, g = 0, c = 0, n = 0;
			for (int sy = sy0; sy < sy1; ++sy)
				for (int sx = sx0; sx < sx1; ++sx) {
					uint32_t p = canvas[(size_t) (top - y0 + sy) * W + sx];
					a += p & 0xFF, g += (p >> 8) & 0xFF, c += (p >> 16) & 0xFF, ++n;
				}
			m->px[dy * mw + dx] = 0xFF000000u | (c / n) << 16 | (g / n) << 8 | (a / n);
		}
	}
	m->x0 = x0, m->y0 = top, m->w = W, m->h = H, m->mw = mw, m->mh = mh;
	m->done = true;
	struct timespec t1;
	clock_gettime(CLOCK_MONOTONIC, &t1);
	fprintf(stderr, "Godzilla: Domination!: arena made (%dx%d from row %d, %d screens, %ld ms)\n", W, H, top, stops,
	        (long) ((t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000));
out:
	free(st);
	free(canvas);
	if (why) {
		m->failed = true;
		fprintf(stderr, "Godzilla: Domination!: arena not made: %s\n", why);
	}
	work_publish(&gzdWork, why ? WORK_FAILED : m->done ? WORK_READY : WORK_CANCELLED);
	return NULL;
}

/* a new picture asked for, from the live game's moment (the frame thread) */
static void gzd_make(Emu* live, const char* rom) {
	if (work_busy(&gzdWork)) return;
	if (gzdThread) pthread_join(gzdThread, NULL), gzdThread = 0;
	work_reset(&gzdWork);
	GzdMap* m = &gzdMap[gzdShown == 0 ? 1 : 0];
	free(m->px);
	memset(m, 0, sizeof(*m));
	size_t sz = emu_state_size(live);
	if (sz > gzdJobSize) free(gzdJob), gzdJob = malloc(sz), gzdJobSize = gzdJob ? sz : 0;
	if (!gzdJob || !emu_state_save(live, gzdJob)) return;
	snprintf(gzdRom, sizeof(gzdRom), "%s", rom);
	gzdMadeAt = gzdBattleFrames;
	work_begin(&gzdWork);
	/* in exact runs (the tests), and with no threads, made here */
	if (emu_sync_work() || pthread_create(&gzdThread, NULL, gzd_worker, m)) gzdThread = 0, gzd_worker(m);
}

/* the arena between the bars with the tags on it (GZD-7, GZD-8); NULL: none yet (the logo there) or not a battle */
static const uint32_t* gzd_live_view(Emu* live, const char* rom) {
	BIG(uint32_t, out, GBA_W * GBA_H);
	if (!out) return NULL; /* (no memory for it: issue #140) */
	if (!gzdR) gzdR = gzd_region(live);
	if (!gzdR) return NULL;
	bool battle = gzd_battle(live);
	int camx, camy;
	gzd_cam(live, gzdR, &camx, &camy);
	if (!battle) {
		gzdWasBattle = false;
		return NULL;
	}
	/* a picture made: shown from now on */
	if (work_state(&gzdWork) == WORK_READY) {
		int next = gzdShown == 0 ? 1 : 0;
		if (gzdThread) pthread_join(gzdThread, NULL), gzdThread = 0;
		work_reset(&gzdWork);
		gzdShown = next;
	} else if (work_state(&gzdWork) == WORK_FAILED || work_state(&gzdWork) == WORK_CANCELLED) {
		if (gzdThread) pthread_join(gzdThread, NULL), gzdThread = 0;
		work_reset(&gzdWork);
		gzdFailedAt = gzdBattleFrames; /* (tried again a second later: paused, it fails at once) */
	}
	/* a new battle, a state loaded (the camera jumped), every GZD_REFRESH frames of the battle: a new picture */
	bool jumped = abs(camx - gzdLastCamX) > 48 || abs(camy - gzdLastCamY) > 48;
	gzdLastCamX = camx, gzdLastCamY = camy;
	bool fading = gzd_fade(live) != 0; /* (not taken from a fade: the battle's start and end) */
	if (!gzdWasBattle || jumped) {
		if (!gzdWasBattle) gzdShown = -1; /* (another battle, maybe another city: the logo until its picture) */
		gzdWasBattle = true;
		if (work_busy(&gzdWork)) work_stop(&gzdWork);
		else if (!fading) gzd_make(live, rom);
		else gzdMadeAt = gzdBattleFrames - GZD_REFRESH; /* (asked for as soon as the fade's over) */
	} else if (!work_busy(&gzdWork) && work_state(&gzdWork) == WORK_IDLE && !fading && gzdBattleFrames - gzdFailedAt >= 60 &&
	           (gzdShown < 0 || gzdBattleFrames - gzdMadeAt >= GZD_REFRESH)) {
		gzd_make(live, rom);
	}
	++gzdBattleFrames;
	if (gzdShown < 0) return NULL;
	const GzdMap* m = &gzdMap[gzdShown];
	gzd_tags_make(live);
	/* the game's own fade to black (BLDCNT's brightness down on BG0, BLDY) taken on too */
	int bright = 16 - gzd_fade(live);
	for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] = 0xFF000000;
	int ox = (GBA_W - m->mw) / 2, oy = GZD_BAND_Y + (GZD_BAND_H - m->mh) / 2;
	for (int y = 0; y < m->mh; ++y)
		for (int x = 0; x < m->mw; ++x) out[(oy + y) * GBA_W + ox + x] = gzd_dim(m->px[y * m->mw + x], bright);
	/* each monster still in the fight: its tag where it stands, faded with the arena */
	for (int k = 0; k < GZD_MON_N; ++k) {
		uint32_t a = GZD_MON + gzdR->off + k * 0xF8;
		uint8_t hp = emu_read8(live, a + 2);
		if (!hp || hp == 0xFF) continue;
		int wx = (int32_t) emu_read32(live, a + 0x30) >> 16, wy = (int32_t) emu_read32(live, a + 0x34) >> 16;
		int mx = ox + (wx - m->x0) * m->mw / m->w, my = oy + (wy - m->y0) * m->mh / m->h;
		for (int r = 0; r < 8; ++r)
			for (int c = 0; c < 16; ++c) {
				uint32_t p = gzdTags[k][r * 16 + c];
				int X = mx - 8 + c, Y = my - 4 + r;
				if (p && X >= 0 && X < GBA_W && Y >= GZD_BAND_Y && Y < GZD_BAND_Y + GZD_BAND_H) out[Y * GBA_W + X] = gzd_dim(p, bright);
			}
	}
	return out;
}

/* The game's over: the worker stopped, its copy of the game closed (profile_live_end) */
static void gzd_live_end(void) {
	work_stop(&gzdWork);
	if (gzdThread) pthread_join(gzdThread, NULL), gzdThread = 0;
	if (gzdEmuOpen) emu_close(&gzdEmu), gzdEmuOpen = false;
	free(gzdJob);
	gzdJob = NULL;
	gzdJobSize = 0;
	for (int i = 0; i < 2; ++i) free(gzdMap[i].px);
	memset(gzdMap, 0, sizeof(gzdMap));
	gzdShown = -1;
	gzdR = NULL;
	gzdTagsMade = false;
	gzdWasBattle = false;
	gzdBattleFrames = gzdMadeAt = gzdFailedAt = 0;
	gzdLastCamX = gzdLastCamY = 0;
	work_reset(&gzdWork);
}

/* Japan (AG4J, Gojira: Kaijuu Dairantou Advance): a copyright screen first, and its own lettering,
 * whose last tile comes later in the sprite tiles */
static void gzd_jpn(MapProfile* p) {
	p->listName = "Gojira: Kaijuu Dairantou Advance (Japan)";
	static const MacroStep steps[] = { { 0, 1500 } };
	SET_LOGO_STEPS(p, steps);
	p->logo.hide[0].tileMin = GZD_GRID_J;
	p->logo.maxY = 119; /* (its silver star reaches row 116; Press Start is from row 120) */
	memset(p->logo.edgeClear, 0, sizeof p->logo.edgeClear); /* (no blue rim: its lettering kept whole) */
	p->hud.logoTop = GZD_LOGO_TOP_J;
}

/* ------------------------------------------------------ Madagascar
 *
 * docs/games/madagascar.md. Its state byte: 0x0D playing, 0x0F a level's end (the
 * character standing, the HUD still drawn), 0x0E the penguins talking, 0x08 the pause leaf, 0x02 its
 * "Quit level?", 0x11 "Please wait", the story's frames and the tip cards, 0x0C the level select,
 * 0x0B the Adventure / Bonus leaf, 0x09 the initials, 0x05 the slots, 0x01 the title, 0x0A the
 * Fr-De-Pt release's language list. USA and Europe (English) have it at 0x02007FEC; the four
 * multi-language European releases 0xE0 further on, Japan 0xC8 (found by the same screens' values;
 * the level table, 0x02008074 in the USA, moved with it) */
#define MDG_STATE 0x02007FEC
#define MDG_SHIFT_EU 0xE0
#define MDG_SHIFT_J 0xC8
static void mdg_shift(MapProfile* p, int by) {
	for (int i = 0; i < 4 && p->hud.on[i].addr; ++i)
		if (p->hud.on[i].addr == MDG_STATE) p->hud.on[i].addr += by;
	for (int i = 0; i < 4 && p->hud.keep[i].addr; ++i)
		if (p->hud.keep[i].addr == MDG_STATE) p->hud.keep[i].addr += by;
}
/* France, Germany and Portugal (BGZX): the language list after Vicarious Visions' logo (A: Français,
 * the first), then the title as in the USA; the state byte 0xE0 further on (MDG-6) */
static void mdg_lang(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 1000 }, { K_A, 4 }, { 0, 200 } };
	SET_LOGO_STEPS(p, steps);
	mdg_shift(p, MDG_SHIFT_EU);
}
/* Italy, the Netherlands and Spain (BGZI, BGZH, BGZS): the USA's boot in their own language, the
 * state byte 0xE0 further on (MDG-6) */
static void mdg_eu(MapProfile* p) {
	mdg_shift(p, MDG_SHIFT_EU);
}
/* Japan (BGZJ): Bandai's logo first and its own lettering (マダガスカル), the state byte 0xC8
 * further on (MDG-6) */
static void mdg_jpn(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 1250 } };
	SET_LOGO_STEPS(p, steps);
	mdg_shift(p, MDG_SHIFT_J);
}

/* ------------------------------------------------------ Street Fighter Alpha 3
 *
 * A fight's HUD is BG0 (priority 1, its map at screen base 5 or 6: the game takes either, fight by
 * fight) in rows 0-31 (the health bars' frames, GUARD, the names) and 128-159 (the -ism gauges'
 * frames and labels), with sprites of tiles 0-95 over it (the bars' fills, the timer, the portraits,
 * score, round wins, the gauges' fills and MAX / GO! / CHARGE / FULL). The fighters use tiles from
 * 192, their shadows 96 and 100. Paused, BG0 shows the pause box from the next screen base at
 * priority 0, the HUD's map left as it was. The win quote's BG0 is at base 8, the VS screen's at 6
 * with priority 3. docs/games/street-fighter-alpha-3.md */
/* a fight: bit 0x20 set (the byte 0x20) from the fight's first frame (as it fades in) until the win
 * quote is over; 0 on every other screen, the demo fights before the title included (theirs have no
 * HUD) (SFA-2, SFA-3). The same address in every release (SFA-7). */
#define SFA3_FIGHT 0x02000199
/* The VS screen: its orange bar (columns 104-135, 0xFF6B00) runs top to bottom with VERSUS's letters
 * down it in 0x212194; the VS emblem crosses it in rows 67-86, with that blue in its outline. The
 * card (SFA-6) keeps the bar and the emblem without the letters: their pixels painted orange */
#define SFA3_BAR_X0 104
#define SFA3_BAR_X1 135
#define SFA3_EMBLEM_Y0 67
#define SFA3_EMBLEM_Y1 86
static void sfa3_vs_card(uint32_t* pic, int y0, int n) {
	for (int r = 0; r < n; ++r) {
		int y = y0 + r;
		if (y >= SFA3_EMBLEM_Y0 && y <= SFA3_EMBLEM_Y1) continue;
		for (int x = SFA3_BAR_X0; x <= SFA3_BAR_X1; ++x) {
			uint32_t* p = &pic[r * GBA_W + x];
			/* (the frame buffer's bytes are R, G, B: 0x212194 is 0x942121 here, 0xFF6B00 0x006BFF) */
			if ((*p & 0xFFFFFF) == 0x942121) *p = (*p & 0xFF000000u) | 0x006BFF;
		}
	}
}
/* Europe (AZUP): Ubi Soft's logo before the title, so the title comes later (SFA-1, SFA-7) */
static void sfa3_eur(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 1440 } };
	SET_LOGO_STEPS(p, steps);
	p->logo.mask = &logoMaskSFA3P;
}
/* Japan (AZUJ), Street Fighter Zero 3 Upper: its own lettering, its title a little sooner (SFA-1, SFA-7) */
static void sfa3_jpn(MapProfile* p) {
	static const MacroStep steps[] = { { 0, 1000 } };
	SET_LOGO_STEPS(p, steps);
	p->logo.mask = &logoMaskSFA3J;
}

/* ------------------------------------------------------ WarioWare, Inc.: Mega Microgame$!
 *
 * docs/games/warioware-inc.md. Its profile (the HUD split and the game's frame behind it) is in the
 * table, its releases' moved addresses in "regions" (wwi_moved); here what the frame behind the
 * call-outs holds. */
/* The microgame's frame (BG1, with BG2 before SPEED UP) behind the call-outs, once BG1 holds it
 * empty; the first stage's SPEED UP and BOSS STAGE twice as big in its middle (the command words stay where the
 * game has them on into the microgame, or they'd hop) */
static const HudGameBack wwiGameBack = {
	/* (0x03000C0A: 0 but while paused, as the game blanks the frame's colours) */
	.take = { { 0x0400000A, 0xFFFF, 0x1D09, 2 }, { 0x04000000, 0x0200, 0x0200, 2 },
	          { 0x03000C0A, 0xFF, 0, 1 } },
	.bgMask = 6, .empty = { 40, 40, 200, 120 }, .liftTo = { 21, 13, 218, 146 },
	.lift = { { { 80, 12, 136, 56, 0, 255, 0, 0x7 }, 2 },
	          /* the other stages': Wario's, Dr. Crygor's (its GAME OVER too), Mona's, Kat's */
	          { { 48, 116, 192, 116, 0, 255, 0, 0x3 }, 2 }, { { 59, 84, 171, 84, 0, 255, 0, 0x8000 }, 2 },
	          { { 36, 114, 201, 135, 0, 255, 0, 0x70 }, 2 }, { { 72, 72, 136, 92, 0, 255, 0, 0x3 }, 2 } },
	/* the faces that react after a microgame, twice as big: the first stage's TV (a sprite under it),
	 * Jimmy's phone (0x0200098A: 0x01FF or 0x0001 while it shows a face, 0x7FFF for a typed message) and
	 * Wario's desktop portrait (two palette bytes the game loads with it); not while PAUSE is up (0x03000C0A) */
	.hudBox = { { .x0 = 93, .y0 = 20, .x1 = 146, .y1 = 59, .scale = 2, .minColour = 12,
	              .when = { { 0x02000A80, 0xFF, 0x3D, 1 }, { 0x03000C0A, 0xFF, 0, 1 } },
	              .with = { { 88, 52, 88, 52, 0, 918, 0, 0x1000 },
	                        { 88, 52, 88, 52, 920, 1023, 0, 0x1000 } } },
	            /* (only in Jimmy's stages, 1 and 9-10: his engine leaves 0x03004AC4 at 5 into the stages
	             * after) */
	            { .x0 = 78, .y0 = 66, .x1 = 161, .y1 = 104, .scale = 2, .minColour = 40,
	              .when = { { 0x03003848, 0xFF, 1, 1 }, { 0x03004AC4, 0xFF, 5, 1 },
	                        { 0x0200098A, 0xFFFF, 0x01FF, 2, true, 0x0001 }, { 0x03000C0A, 0xFF, 0, 1 } } },
	            { .x0 = 78, .y0 = 66, .x1 = 161, .y1 = 104, .scale = 2, .minColour = 40,
	              .when = { { 0x03003848, 0xFF, 9, 1, true, 10, true }, { 0x03004AC4, 0xFF, 5, 1 },
	                        { 0x0200098A, 0xFFFF, 0x01FF, 2, true, 0x0001 }, { 0x03000C0A, 0xFF, 0, 1 } } },
	            { .x0 = 100, .y0 = 62, .x1 = 147, .y1 = 101, .scale = 2,
	              .when = { { 0x03003848, 0xFF, 8, 1 }, { 0x0200F0E0, 0xFF, 100, 1, true, 255, true },
	                        { 0x0200F05E, 0xFF, 60, 1, true, 200, true }, { 0x03000C0A, 0xFF, 0, 1 } } } },
	/* Dr. Crygor's stage (6) fades the frame all into its in-between's cyan: its own tiles instead, in the
	 * last microgame's colours blending to the next one's (0x03004054: the game's copy of those to come) */
	.tint = { .when = { { 0x03003848, 0xFF, 6, 1 }, { 0x0400000A, 0xFFFF, 0x1D09, 2 } },
	          .pal = 0x03004054, .frames = 24, .fade = 0x6746 },
};

/* ---------------------------------------------------------- Tom Clancy's Rainbow Six: Rogue Spear
 *
 * docs/games/tom-clancys-rainbow-six-rogue-spear.md. In a mission the second screen is the
 * game's own mission map (SELECT), opened on the hidden copy; with the map open on the
 * game screen, START's list of objectives instead (RSP-3, RSP-4). Europe's addresses
 * (romxref and RAM diffs) are 0x10 higher; the pause's screen mark 8 higher (r6s_pause).
 *
 * The mission's own routine (R6S_MISSION): a pointer into the ROM from the frame a mission
 * starts until it ends, 0 in every menu, briefing and debriefing (checked in 12 missions).
 * The screen mark (R6S_SCREEN): a word the game sets as each screen is set up, one value
 * for play, the map and the pause, the same in every mission (checked in 12 missions,
 * and every 10 frames through play, moving and shooting). */
#define R6S_MISSION 0x02004610u
#define R6S_SCREEN 0x02004B84u
#define R6S_EU(e) ((e)->gameCode[3] == 'P' ? 0x10u : 0u)
#define R6S_SC_PLAY 0x020025B0u
#define R6S_SC_MAP 0x02002618u
#define R6S_V_PLAY 0xF0000110u /* in a mission, playing (the map can be opened) */
#define R6S_V_MAP 0xF0000111u  /* in a mission, the map open on the game screen */
#define R6S_V_TAKE 0xF0000112u /* any of those, or paused: a picture can be taken (RSP-3, RSP-4, RSP-6) */
#define R6S_V_OUT 0xF0000113u  /* no mission: the logo, the pictures forgotten (RSP-2) */
#define R6S_V_SCREEN 0xF0000114u /* in a mission: 1 the map open, 2 paused, 0 anything else (a new subject: RSP-4, RSP-6) */
/* the objectives' column on the pause screen: from here right (Pause, Resume and Quit,
 * the menu you act on, are left of it: RSP-4) */
#define R6S_OBJ_X0 100

static uint32_t r6s_pause(Emu* e) {
	return e->gameCode[3] == 'P' ? 0x02002918u : 0x02002910u;
}

static uint32_t r6s_screen(Emu* e) {
	return emu_read32(e, R6S_SCREEN + R6S_EU(e));
}

static bool r6s_in_mission(Emu* e) {
	return emu_read32(e, R6S_MISSION + R6S_EU(e)) != 0;
}

static uint32_t r6s_virt(Emu* e, uint32_t addr) {
	bool in = r6s_in_mission(e);
	uint32_t sc = r6s_screen(e);
	switch (addr) {
	case R6S_V_PLAY: return in && sc == R6S_SC_PLAY;
	case R6S_V_MAP: return in && sc == R6S_SC_MAP;
	case R6S_V_TAKE: return in && (sc == R6S_SC_PLAY || sc == R6S_SC_MAP || sc == r6s_pause(e));
	case R6S_V_SCREEN: return !in ? 0 : sc == R6S_SC_MAP ? 1 : sc == r6s_pause(e) ? 2 : 0;
	case R6S_V_OUT: return !in;
	}
	return 0;
}

/* the toggle's other view (GEN-14): only in play; with the map open on the game screen
 * the objectives are already the second screen's, and the map has no second place */
static bool r6s_alt_here(Emu* live) {
	return r6s_virt(live, R6S_V_PLAY) != 0;
}

/* frames until the screen mark says `want` (the game takes a button only now and then:
 * pressed again after 20 frames, up to 4 times); false if it never does */
static bool r6s_open(Emu* s, uint32_t keys, uint32_t want) {
	for (int t = 0; t < 4 && !emu_cancelled(s); ++t) {
		aw_run_blind(s, keys, 4);
		for (int f = 0; f < 20 && !emu_cancelled(s); ++f) {
			if (r6s_screen(s) == want) return true;
			emu_frame_blind(s, 0);
		}
	}
	return r6s_screen(s) == want;
}

/* drawn frames until two in a row are the same (the map's and the pause's pictures are
 * drawn over 3 or 4 frames, then stand still: the game waits for a button) */
static bool r6s_still(Emu* s, uint32_t* prev) {
	emu_frame(s, 0);
	for (int f = 0; f < 30 && !emu_cancelled(s); ++f) {
		memcpy(prev, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t));
		emu_frame(s, 0);
		if (!memcmp(prev, emu_fb(s), GBA_W * GBA_H * sizeof(uint32_t))) return true;
	}
	return false;
}

/* The mission map (RSP-3) or the objectives (RSP-4), opened on the hidden copy: SELECT
 * from play for the map; START from play for the pause screen (SELECT first, to close
 * the map, when the player has it open). Taken once the screen mark says so and the
 * picture stands still, with the screen's own layer up (GEN-3): the map is BG3 from
 * screen block 0x1B, the pause screen's text BG3 from 0x1A. */
static const char* r6s_compose(Emu* s, const void* state, uint32_t* out, int w, int h) {
	if (w != GBA_W || h != GBA_H) return "wrong size";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	if (!r6s_in_mission(s)) return "not in a mission";
	uint32_t sc = r6s_screen(s);
	bool objectives;
	if (sc == R6S_SC_MAP) {
		/* the player has the map open: the objectives (RSP-4); the map closed first */
		if (!r6s_open(s, K_SELECT, R6S_SC_PLAY)) return "the map didn't close";
		aw_run_blind(s, 0, 10);
		objectives = true;
	} else if (sc == R6S_SC_PLAY) {
		objectives = mapcap_alt_view(); /* (the toggle's other view, GEN-14) */
	} else if (sc == r6s_pause(s)) {
		/* paused (a state loaded on the pause screen too): the map, from play again; the
		 * objectives are on the game screen (RSP-6) */
		if (!r6s_open(s, K_START, R6S_SC_PLAY)) {
			/* (Quit's No / Yes question up, on No: A puts it away first; on Yes the copy leaves the
			 * mission, and nothing is taken) */
			aw_run_blind(s, K_A, 4);
			aw_run_blind(s, 0, 10);
			if (!r6s_open(s, K_START, R6S_SC_PLAY)) return "the pause didn't close";
		}
		aw_run_blind(s, 0, 10);
		objectives = false;
	} else {
		return "not playing";
	}
	uint32_t want = objectives ? r6s_pause(s) : R6S_SC_MAP;
	if (!r6s_open(s, objectives ? K_START : K_SELECT, want)) return objectives ? "the pause didn't open" : "the map didn't open";
	uint32_t* prev = malloc(GBA_W * GBA_H * sizeof(uint32_t));
	if (!prev) return "out of memory";
	bool still = r6s_still(s, prev);
	free(prev);
	if (!still) return "picture not still";
	if (r6s_screen(s) != want) return "screen changed";
	uint16_t disp = emu_io16(s, 0x00), bg3 = emu_io16(s, 0x0E);
	if (!(disp & 0x0800)) return "BG3 off";
	if (((bg3 >> 8) & 0x1F) != (objectives ? 0x1A : 0x1B)) return "not the screen's layer";
	const uint32_t* fb = emu_fb(s);
	if (!objectives) {
		for (int i = 0; i < GBA_W * GBA_H; ++i) out[i] = fb[i] | 0xFF000000;
		return NULL;
	}
	/* the objectives' column as the game draws it, the menu's column (Pause, Resume and
	 * Quit) cleared to the screen's own colour (its bottom right corner: nothing written
	 * there in any mission's list) */
	uint32_t back = fb[(GBA_H - 1) * GBA_W + GBA_W - 1] | 0xFF000000;
	for (int y = 0; y < GBA_H; ++y)
		for (int x = 0; x < GBA_W; ++x) out[y * GBA_W + x] = x < R6S_OBJ_X0 ? back : fb[y * GBA_W + x] | 0xFF000000;
	return NULL;
}

/* ------------------------------ Dragon Ball: Advanced Adventure
 *
 * docs/games/dragon-ball-advanced-adventure.md. Every release (USA, Japan,
 * Korea, Europe) keeps what the profile reads at the same addresses, found
 * by comparing RAM dumps (the owner's two saves, a new game in Korea) and
 * checked in each:
 * - DBA_FLAGS, the word at 0x02028118: the stage's state, a set of bits.
 *   Bit 5 (0x20) while the player plays a stage (on foot, a boss, on the
 *   Nimbus), bit 6 (0x40) through a stage's scenes (its talk, its opening),
 *   bit 18 (0x40000) while SELECT's collectibles screen is up (from the
 *   frame it's asked for to the one it closes). Bit 0 stays set on the
 *   world map, in the story's fights and on GAME OVER, where bits 5 and 6
 *   are clear; the title and its menus clear the word. Bit 7 is set when a
 *   stage already cleared is played again, bits 1, 2, 4, 10-12 while hurt,
 *   knocked down, walking in, on the Nimbus or held in a fight's arena.
 * - DBA_HOLD, the byte at 0x02020682: why the stage stands still: bit 3
 *   (0x08) START's pause box up, bit 2 (0x04) the collectibles screen up,
 *   bit 4 (0x10) Goku down for good (to GAME OVER); 0 in play. (The first
 *   build's 0x03002202 was 4 in one pause and 0 in another.)
 * - DBA_SCORE, the word at 0x02020660 (the score a tenth of what's shown),
 *   DBA_STAGE the byte at 0x02029F34 (the stage, 0 Goku's House) and
 *   DBA_LIVES the byte at 0x02029F36.
 * SELECT's collectibles screen: the lives, the score and 18 of the 54
 * collectibles in a grid, three pages of them, with the name of the one
 * under the cursor below. It opens with no cursor, a dragon ball beside
 * RETURN at the top; a direction pressed brings the cursor (palette 5,
 * 32x32, on the first item) and the L and R arrows (palette 1, at the left
 * and right edges: R on the first page, both on the second, L on the
 * third), and L and R turn the pages. The items are sprites in palettes 6
 * and up in the grid; a collectible not found yet is an empty cell. */
#define DBA_FLAGS 0x02028118
#define DBA_IN_PLAY 0x20u
#define DBA_SCENE 0x40u
#define DBA_MENU 0x40000u
#define DBA_HOLD 0x02020682
#define DBA_PAUSED 0x08u
#define DBA_SCORE 0x02020660
#define DBA_STAGE 0x02029F34
#define DBA_LIVES 0x02029F36

/* what the second screen leaves out of the collectibles screen as taken
 * (DBA-3): everything on the purple bar (RETURN with its dragon ball; the
 * lives and the score, put back at the bottom by dba_rearrange), the name
 * in the name box, the cursor, the page arrows */
static const SpriteRule dbaMenuHide[] = {
	{ -32, -8, 239, 44, 0, 1023, -1, 0 },
	{ -32, 134, 239, 159, 0, 1023, -1, 0 },
	{ -32, -32, 239, 159, 0, 1023, -1, 1 << 5, 0, LS_SHAPE(0, 2) },
	{ -32, 56, 16, 112, 0, 1023, -1, 1 << 1 },
	{ 200, 56, 239, 112, 0, 1023, -1, 1 << 1 },
};
/* the lives (Goku's head from x 31, the count to x 87) and the score (SCORE:
 * from x 136) on the purple bar, rows 18-41; RETURN's dragon ball (x 82, 98)
 * and RETURN (rows 1-20) left out */
static const SpriteRule dbaLivesKeep[] = { { 24, 14, 81, 44, 0, 1023, -1, 0 } };
static const SpriteRule dbaScoreKeep[] = { { 120, 21, 239, 44, 0, 1023, -1, 0 } };
#define DBA_BAR_ROWS 44 /* the purple bar's rows (2-41) and its shadow (42-43): the checkerboard there */
#define DBA_BAND_Y 134 /* the name box's rows (134-159) and the row above it: the checkerboard there (DBA-3) */

static bool dba_menu_up(Emu* s) { return (emu_read32(s, DBA_FLAGS) & DBA_MENU) != 0; }

/* the page arrows shown: bit 0 L (the left edge), bit 1 R (the right) */
static int dba_arrows(Emu* s) {
	int r = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000000 + i * 8 + 2);
		uint16_t a2 = emu_read16(s, 0x07000000 + i * 8 + 4);
		if ((a0 & 0x0300) == 0x0200 || a2 >> 12 != 1) continue;
		int x = a1 & 0x1FF, y = a0 & 0xFF;
		if (y < 56 || y > 112) continue;
		if (x < 16) r |= 1;
		else if (x >= 200 && x < 240) r |= 2;
	}
	return r;
}

/* items drawn in the grid (sprites in palettes 6 and up, x 30-215, rows 44-135) */
static int dba_items(Emu* s) {
	int n = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(s, 0x07000000 + i * 8), a1 = emu_read16(s, 0x07000000 + i * 8 + 2);
		uint16_t a2 = emu_read16(s, 0x07000000 + i * 8 + 4);
		if ((a0 & 0x0300) == 0x0200 || a2 >> 12 < 6) continue;
		int x = a1 & 0x1FF, y = a0 & 0xFF;
		if (x >= 30 && x <= 215 && y >= 44 && y <= 135) ++n;
	}
	return n;
}

/* the collectibles screen as it's drawn: the checkerboard, the header's
 * purple and the grid's frame (every release alike) */
static bool dba_looks(const uint32_t* fb) {
	return smt_px(fb, 4, 4, 0x6BDEE7) && smt_px(fb, 12, 4, 0x00A5C6) && smt_px(fb, 200, 40, 0x52316B) &&
	       smt_px(fb, 32, 50, 0x423100) && smt_px(fb, 62, 74, 0x423100);
}

/* frames until the picture (without the left-out sprites) has held still
 * for 8 with the screen up; false if it goes, or doesn't settle in limit */
static bool dba_settle(Emu* s, int limit) {
	int still = 0;
	for (int f = 0; f < limit; ++f) {
		emu_frame(s, 0);
		if (!dba_menu_up(s)) return false;
		if (held_still(s, true, &still, 8)) return true;
	}
	return false;
}

static void dba_copy(Emu* s, uint32_t* out, int w) {
	for (int y = 0; y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], GBA_W * 4);
}

/* the picture as the game draws it with only the sprites `keep` matches
 * (the purple bar's lives or score: what shows of them, a sprite the bar
 * covers left out) */
static void dba_only(Emu* s, void* st, const SpriteRule* keep, uint32_t* dst) {
	emu_keep_sprites(s, keep, 1);
	emu_state_load(s, st);
	emu_frame(s, 0);
	memcpy(dst, emu_fb(s), sizeof(uint32_t) * GBA_W * GBA_H);
	emu_keep_sprites(s, NULL, 0);
	emu_state_load(s, st);
}

/* the pixels of `pic` that differ from `bare` (the same picture without
 * them) inside a box, laid onto every page with that box's left or right
 * edge at x (right: x is the right edge) and its bottom at row `foot` */
static void dba_lay(uint32_t* const* out, int n, int w, const uint32_t* pic, const uint32_t* bare, int x0, int y0, int x1, int y1,
                    bool right, int x, int foot) {
	int lo = GBA_W, hi = -1, top = GBA_H, bot = -1;
	for (int y = y0; y <= y1; ++y)
		for (int xx = x0; xx <= x1; ++xx)
			if (pic[y * GBA_W + xx] != bare[y * GBA_W + xx]) {
				if (xx < lo) lo = xx;
				if (xx > hi) hi = xx;
				if (y < top) top = y;
				if (y > bot) bot = y;
			}
	if (hi < 0) return;
	int dx = (right ? x - hi : x - lo), dy = foot - bot;
	for (int y = top; y <= bot; ++y)
		for (int xx = lo; xx <= hi; ++xx)
			if (pic[y * GBA_W + xx] != bare[y * GBA_W + xx])
				for (int p = 0; p < n; ++p) out[p][(y + dy) * w + xx + dx] = pic[y * GBA_W + xx];
}

/* The pages laid out around the HUD (DBA-2, DBA-3): the checkerboard (BG2
 * alone) over the name box's rows and the purple bar's, the lives in the
 * bottom left corner and the score in the bottom right, their numbers on
 * one line; the top rows left for the HUD's pieces (hud.moves): the health
 * bar at the top left, the ki meter at the top right */
static void dba_rearrange(Emu* s, uint32_t* const* out, int n, int w) {
	void* st = malloc(emu_state_size(s));
	BIG(uint32_t, pic, GBA_W * GBA_H);
	BIG(uint32_t, band, GBA_W * GBA_H);
	BIG(uint32_t, bare, GBA_W * GBA_H);
	if (!st || !pic || !band || !bare) {
		free(st);
		return;
	}
	/* the first page as taken, kept aside: its purple bar has neither the lives nor the
	 * score, to tell their pixels by */
	memcpy(bare, out[0], sizeof(uint32_t) * GBA_W * GBA_H);
	emu_hide_sprites(s, NULL, 0);
	emu_state_save(s, st);
	emu_layers(s, 0x4);
	emu_state_load(s, st);
	emu_frame(s, 0);
	memcpy(band, emu_fb(s), sizeof(uint32_t) * GBA_W * GBA_H);
	emu_layers(s, 0x1F);
	emu_state_load(s, st);
	/* the checkerboard (BG2 alone) over the name box's rows, and over the purple bar's
	 * (rows 0-43, with its shadow): its rows repeat every 14, so each comes from the
	 * name box's rows at the same place in the repeat */
	for (int p = 0; p < n; ++p) {
		for (int y = DBA_BAND_Y; y < GBA_H; ++y) memcpy(&out[p][y * w], &band[y * GBA_W], GBA_W * 4);
		for (int y = 0; y < DBA_BAR_ROWS; ++y) {
			int from = y + (DBA_BAND_Y - y + 13) / 14 * 14;
			memcpy(&out[p][y * w], &band[from * GBA_W], GBA_W * 4);
		}
	}
	/* the lives in the screen's bottom left corner (from x 4), the score in its bottom
	 * right (to x 235), their feet on row 157, as each shows on the purple bar */
	dba_only(s, st, dbaLivesKeep, pic);
	dba_lay(out, n, w, pic, bare, 24, 14, 100, 41, false, 4, 157);
	dba_only(s, st, dbaScoreKeep, pic);
	dba_lay(out, n, w, pic, bare, 120, 14, 226, 41, true, 235, 157);
	free(st);
}

/* The pages (DBA-2, DBA-4): SELECT's collectibles screen as it opens (the
 * first 18), then, with the cursor brought up by a press of DOWN, each
 * later page R turns to that has a collectible on it, 5 seconds each.
 * Only in play: in a scene, paused, or with the screen already up, nothing
 * is taken (the last picture stays). */
static const char* dba_pages(Emu* s, const void* state, uint32_t* const* out, int* nOut, int* step, int w, int h) {
	int max = *nOut;
	*nOut = 0;
	*step = 300;
	if (w < GBA_W || h < GBA_H) return "picture too small";
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	uint32_t f = emu_read32(s, DBA_FLAGS);
	if (f & DBA_MENU) return "screen already looks like the map";
	if ((f & (DBA_IN_PLAY | DBA_SCENE)) != DBA_IN_PLAY || (emu_read8(s, DBA_HOLD) & DBA_PAUSED)) return "not in play";
	aw_run(s, K_SELECT, 4);
	int n = 0;
	while (n < 30 && !dba_menu_up(s)) emu_frame(s, 0), ++n;
	if (!dba_menu_up(s)) return "map button did nothing";
	const char* why = NULL;
	emu_hide_sprites(s, dbaMenuHide, COUNT(dbaMenuHide));
	if (!dba_settle(s, 150)) why = "the collectibles screen didn't settle";
	else if (!dba_looks(emu_fb(s))) why = "not the collectibles screen";
	if (why) {
		emu_hide_sprites(s, NULL, 0);
		return why;
	}
	dba_copy(s, out[0], w);
	*nOut = 1;
	if (max >= 2) {
		/* the cursor up (the first press only brings it), then R page by page */
		aw_run(s, K_DOWN, 4);
		aw_run(s, 0, 12);
		for (int page = 2; page <= 3 && *nOut < max; ++page) {
			int want = page == 2 ? 3 : 1; /* (the arrows on that page) */
			for (int tries = 0; tries < 3 && dba_arrows(s) != want; ++tries) {
				aw_run(s, K_R, 4);
				for (n = 0; n < 30 && dba_menu_up(s) && dba_arrows(s) != want; ++n) emu_frame(s, 0);
			}
			if (dba_arrows(s) != want || !dba_settle(s, 90) || !dba_looks(emu_fb(s))) break;
			if (dba_items(s) > 0) dba_copy(s, out[(*nOut)++], w);
		}
	}
	dba_rearrange(s, out, *nOut, w);
	emu_hide_sprites(s, NULL, 0);
	return NULL;
}

/* ---------------------------------------------------------------- The Lord of the Rings: The Two Towers
 *
 * docs/games/lord-of-the-rings-the-two-towers.md. In a level, the hero's Statistics page from
 * START's menu, with the Backpack as the other view (Toggle `views`, HELD); with START's menu open in
 * the game, the page it isn't showing: the Backpack while it shows the Statistics, else the
 * Statistics (TT-2, TT-3); the logo off-game (TT-5). The game keeps a row of words in IWRAM (the
 * Japanese release 0x98 bytes further on), each a screen's object while it's up:
 *   pause (word) SELECT's Game Paused menu, 0 otherwise
 *   menu  (word) START's menu, 0 otherwise (the word before it: the page's own object)
 * (a word after them, `scene`, looked like the game's state but isn't: 0 in Caradhras' second stretch,
 * the owner's bug report, Dec 16, 2026; it isn't read.) Whether a level is up is told by its map's
 * layers (tt_level_layers), and a conversation's box by window 0.
 * START's menu turns through three pages with R (L back): the Backpack (where it opens), the Skills,
 * the Statistics, and round again (L from the Backpack is the Statistics). Each page draws one layer
 * on character base 2 (BGxCNT bits 2-3 = 2), a different one per page: BG1 the Backpack's (its
 * title and the chosen item's name and lines), BG2 the Statistics', BG3 the Skills'. Every page has
 * a red arrow in each top corner, and the Backpack a slot cursor: sprites in palette 15 at priority
 * 0 (the items and the equipment are other palettes, priority 1). The Statistics page's teal
 * background is BG1, scrolled down a pixel every few frames from the game's own copy of its scroll
 * (two halfwords, both the same), and while there are points to spend, the chosen ability's colours
 * (BG palette 0's 1-3) turn every 4 frames; the abilities' own yellow is colours 4-6. */
typedef struct {
	uint32_t pause, page, menu; /* the words above */
	uint32_t scroll[2];         /* the Statistics' background scroll, the game's copies */
} TtAddrs;
static const TtAddrs ttE = { 0x03003298, 0x030032A0, 0x030032A4, { 0x03003362, 0x0300336A } };
static const TtAddrs ttJ = { 0x03003330, 0x03003338, 0x0300333C, { 0x030033F2, 0x030033FA } };
#define TT_V_LIVE 0xF00000B0 /* a level, START's menu open or not: captures (TT-1) */
#define TT_V_OFF 0xF00000B1  /* no level: the title, its menus, the hero's choice, the films: the logo (TT-5) */
#define TT_V_PAGE 0xF00000B2 /* START's page in the game: 0 none, 1 backpack, 2 skills, 3 stats, 4 a shrine's shop */
enum { TT_NONE, TT_BACKPACK, TT_SKILLS, TT_STATS, TT_SHRINE };
enum { TT_OFF = -1, TT_HOLD = 0, TT_PLAY = 1, TT_MENU = 2 };

/* the left one of the corner arrows every page of START's menu draws: a sprite at row 3, palette 15,
 * in the top left corner (a shrine, drawn with the Backpack's layers, has none) */
static bool tt_corner_arrow(Emu* e) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = emu_read16(e, 0x07000000 + i * 8), a1 = emu_read16(e, 0x07000000 + i * 8 + 2);
		uint16_t a2 = emu_read16(e, 0x07000000 + i * 8 + 4);
		if ((a0 & 0x0300) == 0x0200) continue; /* (hidden) */
		if ((a0 & 0xFF) == 3 && (a2 >> 12) == 15 && ((a1 & 0x1FF) < 16 || (a1 & 0x1FF) >= 0x1F0)) return true;
	}
	return false;
}

/* the page START's menu draws: the one whose layer is on character base 2; a shrine's shop (R beside
 * one in a level: the Forge, the Shrine, the Ent Water pool) is the same menu object drawn with the
 * Backpack's layers, without the corner arrows */
static int tt_page_drawn(Emu* e) {
	if ((emu_read16(e, 0x0400000A) & 0x000C) == 0x0008) return tt_corner_arrow(e) ? TT_BACKPACK : TT_SHRINE;
	if ((emu_read16(e, 0x0400000C) & 0x000C) == 0x0008) return TT_STATS;
	if ((emu_read16(e, 0x0400000E) & 0x000C) == 0x0008) return TT_SKILLS;
	return TT_NONE;
}

/* a level's map drawn: the four BG layers on the screen and character blocks every level of the
 * game has used (BGxCNT bits 2-3 and 8-12: BG0 screen 0x1C char 3, BG1 0x1E char 2, BG2 0x1F char 0,
 * BG3 0x1D char 3), through play, a conversation, a level's narration and its loading; the title,
 * its menus, the hero's choice, the language screen, START's and SELECT's menus draw with others */
static bool tt_level_layers(Emu* e) {
	static const uint16_t want[4] = { 0x1C0C, 0x1E08, 0x1F00, 0x1D0C };
	for (int i = 0; i < 4; ++i)
		if ((emu_read16(e, 0x04000008 + i * 2) & 0x1F0C) != want[i]) return false;
	return true;
}

static int tt_state(Emu* e, const TtAddrs* a) {
	/* START's menu: its pointer set (TT-3) */
	if (emu_read32(e, a->menu) != 0) return TT_MENU;
	/* SELECT's Game Paused menu and the screens it opens (Save Game, Options, Objectives,
	 * Artifacts): its pointer set; the last picture held, no captures (TT-8) */
	if (emu_read32(e, a->pause) != 0) return TT_HOLD;
	/* faded to black (BLDCNT's darken on, BLDY 15 or 16): a screen going or coming, a shrine's
	 * opening or closing among them, whose first frames have its layers before its menu's pointer is
	 * set: the last picture held, no captures (TT-8) */
	if ((emu_read16(e, 0x04000050) & 0x00C0) == 0x00C0 && (emu_read16(e, 0x04000054) & 0x1F) >= 15) return TT_HOLD;
	/* off-game: no level's map (TT-5) */
	if (!tt_level_layers(e)) return TT_OFF;
	/* a conversation's or a level's narration's box (window 0 on, DISPCNT bit 13): the last picture
	 * held, no captures (TT-8) */
	if (emu_read16(e, 0x04000000) & 0x2000) return TT_HOLD;
	/* anything else is play (walking, fighting, a stretch loading: a capture that can't open START's
	 * menu keeps the last picture) */
	return TT_PLAY;
}

static uint32_t tt_virt_at(Emu* e, uint32_t addr, const TtAddrs* a) {
	int st = tt_state(e, a);
	if (addr == TT_V_LIVE) return st == TT_PLAY || st == TT_MENU;
	if (addr == TT_V_OFF) return st == TT_OFF;
	if (addr == TT_V_PAGE) return st == TT_MENU ? tt_page_drawn(e) : TT_NONE;
	return 0;
}
static uint32_t tt_virt_e(Emu* e, uint32_t addr) { return tt_virt_at(e, addr, &ttE); }
static uint32_t tt_virt_j(Emu* e, uint32_t addr) { return tt_virt_at(e, addr, &ttJ); }

/* left out of the pictures: the pages' corner arrows and the Backpack's slot cursor (TT-4) */
static const SpriteRule ttHide[1] = {
	{ -64, -64, 255, 159, 0, 1023, 0, 1u << 15 },
};

/* a press the menu takes */
static void tt_press(Emu* s, uint32_t key) {
	aw_run(s, key, 4);
	aw_run(s, 0, 4);
}

/* one frame of START's menu with the Statistics page held still: its background's scroll set back to
 * the top and the chosen ability's colours (1-3) set to the abilities' yellow (4-6), so no ability
 * reads as chosen (TT-12); the game sets both again in its next frame. Elsewhere a plain frame. */
static bool tt_frame(Emu* s, const TtAddrs* a) {
	if (tt_page_drawn(s) != TT_STATS) {
		emu_frame(s, 0);
		return true;
	}
	uint16_t want[3];
	for (int i = 0; i < 2; ++i) emu_write16(s, a->scroll[i], 0);
	for (int i = 0; i < 3; ++i) emu_write16(s, 0x05000002 + i * 2, want[i] = emu_read16(s, 0x05000008 + i * 2));
	emu_frame(s, 0);
	/* false: the game turned the colours again in the frame drawn (every 4 frames, one in a few of
	 * them before the picture was drawn) */
	bool kept = true;
	for (int i = 0; i < 3; ++i) kept = kept && emu_read16(s, 0x05000002 + i * 2) == want[i];
	return kept;
}

/* runs frames until START's menu shows `page` with its fade done (BLDY's level 0) for 8 frames running:
 * the menu fades in over 32 frames as it opens and as it turns, and draws its page whole before its
 * fade starts. A state the game keeps, not the picture held still: the Statistics never hold still
 * on their own (TT-10), and the Backpack's cursor and arrows blink. */
static bool tt_settle(Emu* s, const TtAddrs* a, int page, int max) {
	int still = 0;
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		emu_frame(s, 0);
		bool up = tt_state(s, a) == TT_MENU && tt_page_drawn(s) == page && (emu_read16(s, 0x04000054) & 0x1F) == 0;
		still = up ? still + 1 : 0;
		if (still >= 8) return true;
	}
	return false;
}

/* the Statistics' picture: frames drawn as tt_frame says until one the game didn't turn the colours
 * in (TT-10) */
static bool tt_stats_frame(Emu* s, const TtAddrs* a) {
	for (int tries = 0; tries < 12 && !emu_cancelled(s); ++tries) {
		/* (two frames: the first with the scroll set back draws the background where it was; the
		 * game takes the copies' 0 from its next frame) */
		tt_frame(s, a);
		if (tt_frame(s, a)) return true;
	}
	return false;
}

/* runs frames until START's menu shows `page` */
static bool tt_wait_page(Emu* s, const TtAddrs* a, int page, int max) {
	for (int f = 0; f < max && !emu_cancelled(s); ++f) {
		if (tt_state(s, a) == TT_MENU && tt_page_drawn(s) == page) return true;
		emu_frame(s, 0);
	}
	return false;
}

/* turns START's menu to `page` and waits for it to settle: R forward round the three pages
 * (backpack, skills, stats, backpack...), L back, whichever is one step; pressed again while the
 * menu hasn't taken it (it ignores presses for a while after each turn) */
static bool tt_turn_to(Emu* s, const TtAddrs* a, int page) {
	for (int turns = 0; turns < 3 && tt_page_drawn(s) != page; ++turns) {
		int from = tt_page_drawn(s);
		if (from == TT_NONE || from == TT_SHRINE) return false;
		uint32_t key = (page - from + 3) % 3 == 1 ? K_R : K_L;
		bool moved = false;
		for (int tries = 0; tries < 8 && !moved && !emu_cancelled(s); ++tries) {
			tt_press(s, key);
			for (int f = 0; f < 30 && !moved; ++f) {
				emu_frame(s, 0);
				/* (mid-turn the arrows go with the old page: its layers alone read as a shrine) */
				moved = tt_page_drawn(s) != from && tt_page_drawn(s) != TT_NONE && tt_page_drawn(s) != TT_SHRINE;
			}
		}
		if (!moved) return false;
		if (!tt_wait_page(s, a, tt_page_drawn(s), 60)) return false;
	}
	return tt_settle(s, a, page, 240) && (page != TT_STATS || tt_stats_frame(s, a));
}

static void tt_put_rows(Emu* s, uint32_t* out, int w, int h, int y0) {
	int cw = w < GBA_W ? w : GBA_W;
	for (int y = y0; y < h && y < GBA_H; ++y) memcpy(&out[y * w], &emu_fb(s)[y * GBA_W], (size_t) cw * 4);
}

/* the Backpack: its header (the title) as drawn, and below it the page drawn again without BG1, which
 * holds only the title and the chosen item's name and lines, so its black panel shows there
 * empty (TT-9) */
#define TT_HEADER_ROWS 18
static void tt_put_backpack(Emu* s, uint32_t* out, int w, int h) {
	tt_put_rows(s, out, w, h, 0);
	emu_layers(s, 0x1F & ~0x02);
	emu_frame(s, 0);
	tt_put_rows(s, out, w, h, TT_HEADER_ROWS);
	emu_layers(s, 0x1F);
	emu_frame(s, 0);
}

/* START in a level until the game's menu is up (pressed again while it isn't: the game takes no
 * START for a moment after its menu closes), then the Backpack settled */
static bool tt_open_menu(Emu* s, const TtAddrs* a) {
	bool open = false;
	for (int tries = 0; tries < 6 && !open && !emu_cancelled(s); ++tries) {
		if (tt_state(s, a) == TT_PLAY) tt_press(s, K_START);
		for (int f = 0; f < 40 && !open; ++f) {
			emu_frame(s, 0);
			open = tt_state(s, a) == TT_MENU;
		}
	}
	return open && tt_settle(s, a, TT_BACKPACK, 240);
}

/* out of a shrine's shop (B), back to the level (TT-11) */
static bool tt_leave_shrine(Emu* s, const TtAddrs* a) {
	for (int tries = 0; tries < 6 && !emu_cancelled(s); ++tries) {
		if (tt_state(s, a) == TT_PLAY) return true;
		if (tt_state(s, a) == TT_MENU) tt_press(s, K_B);
		for (int f = 0; f < 60 && tt_state(s, a) != TT_PLAY; ++f) emu_frame(s, 0);
	}
	return tt_state(s, a) == TT_PLAY;
}

static const char* tt_pages_at(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h,
                               const TtAddrs* a) {
	int most = *n;
	*n = 0, *step = 1;
	emu_hide_sprites(s, NULL, 0);
	emu_layers(s, 0x1F);
	if (!emu_state_load(s, state)) return "state load failed";
	emu_frame(s, 0);
	int st = tt_state(s, a);
	if (st != TT_PLAY && st != TT_MENU) return "map button did nothing";
	emu_hide_sprites(s, ttHide, 1);
	/* (a shrine told only once it has gone 20 frames without the corner arrows: START's menu may draw
	 * them a moment after its layers as it opens) */
	bool shrine = st == TT_MENU && tt_page_drawn(s) == TT_SHRINE;
	for (int f = 0; f < 20 && shrine; ++f) {
		emu_frame(s, 0);
		shrine = tt_state(s, a) == TT_MENU && tt_page_drawn(s) == TT_SHRINE;
	}
	if (shrine) {
		/* a shrine's shop: it shows the items itself, so the Statistics alone: out of the shop, then
		 * START's menu and its Statistics as in play (TT-11) */
		if (!tt_leave_shrine(s, a)) return "map button did nothing (the shrine didn't close)";
		if (!tt_open_menu(s, a)) return "map button did nothing (START's menu didn't open)";
		if (!tt_turn_to(s, a, TT_STATS)) return "map button did nothing (the stats page didn't open)";
		if (emu_cancelled(s)) return "called off";
		tt_put_rows(s, out[0], w, h, 0);
		*n = 1;
		return NULL;
	}
	if (st == TT_MENU) {
		/* START's menu open in the game: the page it isn't showing, alone (TT-3) */
		if (!tt_wait_page(s, a, tt_page_drawn(s), 60) || tt_page_drawn(s) == TT_NONE)
			return "map button did nothing (the menu didn't settle)";
		int want = tt_page_drawn(s) == TT_STATS ? TT_BACKPACK : TT_STATS;
		if (!tt_turn_to(s, a, want)) return "map button did nothing (the menu didn't turn)";
		if (emu_cancelled(s)) return "called off";
		if (want == TT_BACKPACK) tt_put_backpack(s, out[0], w, h);
		else tt_put_rows(s, out[0], w, h, 0);
		*n = 1;
		return NULL;
	}
	/* in a level: START opens the menu on the Backpack; L from there is the Statistics (TT-1, TT-2) */
	if (!tt_open_menu(s, a)) return "map button did nothing (START's menu didn't open)";
	if (most < 2) return "no room";
	tt_put_backpack(s, out[1], w, h);
	if (!tt_turn_to(s, a, TT_STATS)) return "map button did nothing (the stats page didn't open)";
	if (emu_cancelled(s)) return "called off";
	tt_put_rows(s, out[0], w, h, 0);
	*n = 2;
	return NULL;
}
static const char* tt_pages_e(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	return tt_pages_at(s, state, out, n, step, w, h, &ttE);
}
static const char* tt_pages_j(Emu* s, const void* state, uint32_t* const* out, int* n, int* step, int w, int h) {
	return tt_pages_at(s, state, out, n, step, w, h, &ttJ);
}

static void composers_forget(void) {
	/* Advance Wars */
	awStatusRow = -1;
	awMiniW = awMiniH = awMiniAge = 0, awMiniKey = 0;
	/* Fire Emblem */
	fePageKey = 0, fePageN = 0, feLastChapter = -1;
	/* Final Fantasy Tactics Advance */
	ftCheckerOk = false, ftPartyTries = 0;
	ftLawsW = ftLawsH = 0, ftLawsAt = 0;
	ftWw[0] = ftWw[1] = ftWh[0] = ftWh[1] = 0;
	ftTurnRec = ftTurnSig = 0, ftTurnTaken = false, ftTurnN = 0;
	ftPages = ftAge = 0, ftKey = 0;
	/* Tactics Ogre */
	toNoAimsAt = 0, toStale = 0, toLastWorld = 0, toWasWorld = 0, toAfterEnemy = 0;
	/* Super Mario Advance 3's last score page; MOTHER 3's map found */
	sm3Have = false;
	m3HasMap = false;
	/* the Final Fantasies' parties kept for battles (and I & II's map found
	 * for a party) */
	ffPartyOk = false, ffPartyId = 0, ffWorldCaptures = 0, ffMapParty = 0;
	ff4HaveParty = false;
	ffvPartyOk = false, ffvPartyId = 0, ffvTakes = 0;
	ff6PartyOk = false, ff6PartyId = 0, ff6WorldTakes = 0;
	/* the Pokémon games' learned menu rows and map; where the party is */
	memset(&pkMem, 0, sizeof(pkMem));
	memset(&pkLoc, 0, sizeof(pkLoc));
	/* Boktai's clock and sun lines */
	memset(&btClock, 0, sizeof(btClock)), memset(&btRise, 0, sizeof(btRise)), memset(&btSet, 0, sizeof(btSet));
	btCutAt = -1;
	/* the Breath of Fires' party overviews kept for battles */
	bofKept.ok = false;
	bof2Kept.ok = false;
	/* Slime Morimori's walking pages kept for the pause menu */
	slmKept.ok = false, slmKept.clock = 0, slmKept.lastOpen = 0;
}
