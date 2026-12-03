/*
 * mGBA for Android - VBA-M（VisualBoyAdvance-M）の GBA のステート（.sgm）を取り込む（第28弾）
 *   .sgm は gzip で縮めた中に、版・ROM の名前・CPU のレジスター・I/O の値・メモリーを順に並べたもの。
 *   中の細かい形は VBA-M の版で少しずつ違うので、メモリーの塊（IWRAM 32KB → パレット 1KB → EWRAM 256KB →
 *   VRAM 128KB → OAM 1KB → 画面 → I/O 1KB）の並びを、I/O の最初（DISPCNT）が合う所を探して見つける。
 *   CPU のレジスター・メモリー・I/O を mGBA に入れ、I/O はふつうに書き込んで（タイマー・DMA・音も動き出す）合わせる。
 *   タイマーの途中の値・音の途中の波形などは移せないので、ほぼ同じところから続く形になる。
 *   compat3.c から #include される。
 */
#ifndef VBASTATE_C_INCLUDED
#define VBASTATE_C_INCLUDED

#include <zlib.h>
#include <mgba/internal/arm/isa-inlines.h>

static uint32_t vbaLe32(const uint8_t* p) {
	return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t) p[3] << 24);
}

/* VBA-M の reg[] の番号 */
enum {
	VR13_IRQ = 18, VR14_IRQ = 19, VSPSR_IRQ = 20,
	VR13_USR = 26, VR14_USR = 27,
	VR13_SVC = 28, VR14_SVC = 29, VSPSR_SVC = 30,
	VR13_ABT = 31, VR14_ABT = 32, VSPSR_ABT = 33,
	VR13_UND = 34, VR14_UND = 35, VSPSR_UND = 36,
	VR8_FIQ = 37, VSPSR_FIQ = 44,
};

static int vbaImportLast = 0; /* 取り込んだ所の目安（テスト用。0 = 失敗） */

/* 読んだ .sgm の中身から、mGBA に入れる */
static bool vbaApply(const uint8_t* d, size_t n) {
	if (!core || core->platform(core) != mPLATFORM_GBA || n < 0x300) return false;
	struct GBA* gba = core->board;
	uint32_t version = vbaLe32(d);
	if (version < 1 || version > 64) return false;
	/* ROM の名前が合うか（違ってもかまわず取り込むが、ログに出す） */
	if (gba->memory.rom && memcmp(d + 4, ((const uint8_t*) gba->memory.rom) + 0xA0, 12) != 0) {
		LOGI("VBA のステートの ROM の名前が違います（%.12s）", (const char*) d + 4);
	}
	const uint8_t* reg = d + 4 + 16 + 4;
	const size_t SZ_IRAM = 0x8000, SZ_PRAM = 0x400, SZ_WRAM = 0x40000, SZ_VRAM = 0x20000, SZ_OAM = 0x400, SZ_IO = 0x400;
	static const size_t pixSizes[] = { 4 * 241 * 162, 2 * 241 * 162, 4 * 240 * 160, 2 * 240 * 160 };
	uint16_t dispcnt = (uint16_t) (reg[180] | (reg[181] << 8)); /* saveGameStruct の最初 = DISPCNT */
	uint16_t bg0cnt = (uint16_t) (reg[186] | (reg[187] << 8));
	size_t base = 0, pix = 0;
	for (size_t s = 4 + 16 + 4 + 180 + 154; s < 4 + 16 + 4 + 180 + 1024 && !base; ++s) {
		for (size_t k = 0; k < sizeof(pixSizes) / sizeof(pixSizes[0]); ++k) {
			size_t io = s + SZ_IRAM + SZ_PRAM + SZ_WRAM + SZ_VRAM + SZ_OAM + pixSizes[k];
			if (io + SZ_IO > n) continue;
			if ((uint16_t) (d[io] | (d[io + 1] << 8)) == dispcnt && (uint16_t) (d[io + 8] | (d[io + 9] << 8)) == bg0cnt) {
				base = s;
				pix = pixSizes[k];
				break;
			}
		}
	}
	if (!base) {
		LOGE("VBA のステートの中のメモリーの並びが見つかりませんでした（版 %u）", (unsigned) version);
		return false;
	}
	const uint8_t* iram = d + base;
	const uint8_t* pram = iram + SZ_IRAM;
	const uint8_t* wram = pram + SZ_PRAM;
	const uint8_t* vram = wram + SZ_WRAM;
	const uint8_t* oam = vram + SZ_VRAM;
	const uint8_t* io = oam + SZ_OAM + pix;

	core->reset(core);
	memcpy(gba->memory.iwram, iram, SZ_IRAM);
	memcpy(gba->memory.wram, wram, SZ_WRAM);
	for (uint32_t a = 0; a < SZ_PRAM; a += 2) core->busWrite16(core, 0x05000000 + a, (uint16_t) (pram[a] | (pram[a + 1] << 8)));
	for (uint32_t a = 0; a < 0x18000; a += 2) core->busWrite16(core, 0x06000000 + a, (uint16_t) (vram[a] | (vram[a + 1] << 8)));
	for (uint32_t a = 0; a < SZ_OAM; a += 2) core->busWrite16(core, 0x07000000 + a, (uint16_t) (oam[a] | (oam[a + 1] << 8)));
	/* I/O：ふつうに書き込む（割り込みの要求・FIFO・通信・キー・HALT は書かない） */
	for (uint32_t a = 0; a < SZ_IO; a += 2) {
		if (a == 0x202 || (a >= 0xA0 && a < 0xA8) || (a >= 0x120 && a < 0x160) || a == 0x130 || a == 0x300 || a == 0x006) continue;
		if (a >= 0x60 && a < 0xA0 && (a & 0xF) == 0xE) continue; /* 使わない所 */
		uint16_t v = (uint16_t) (io[a] | (io[a + 1] << 8));
		core->busWrite16(core, 0x04000000 + a, v);
	}
	/* CPU のレジスター */
	struct ARMCore* cpu = gba->cpu;
	uint32_t r[45];
	for (int i = 0; i < 45; ++i) r[i] = vbaLe32(reg + i * 4);
	uint32_t cpsr = r[16];
	int curMode = cpsr & 0x1F;
	struct { int mode; int r13, r14, spsr; } banks[] = {
		{ MODE_IRQ, VR13_IRQ, VR14_IRQ, VSPSR_IRQ },
		{ MODE_SUPERVISOR, VR13_SVC, VR14_SVC, VSPSR_SVC },
		{ MODE_ABORT, VR13_ABT, VR14_ABT, VSPSR_ABT },
		{ MODE_UNDEFINED, VR13_UND, VR14_UND, VSPSR_UND },
		{ MODE_SYSTEM, VR13_USR, VR14_USR, -1 },
	};
	for (size_t i = 0; i < sizeof(banks) / sizeof(banks[0]); ++i) {
		int m = banks[i].mode;
		bool cur = m == curMode || (m == MODE_SYSTEM && curMode == MODE_USER);
		ARMSetPrivilegeMode(cpu, (enum PrivilegeMode) m);
		cpu->gprs[13] = (int32_t) (cur ? r[13] : r[banks[i].r13]);
		cpu->gprs[14] = (int32_t) (cur ? r[14] : r[banks[i].r14]);
		if (banks[i].spsr >= 0) cpu->spsr.packed = cur ? r[17] : r[banks[i].spsr];
	}
	ARMSetPrivilegeMode(cpu, (enum PrivilegeMode) curMode);
	for (int i = 0; i < 15; ++i) cpu->gprs[i] = (int32_t) r[i];
	cpu->cpsr.packed = cpsr;
	if (_ARMModeHasSPSR(cpu->cpsr.priv)) cpu->spsr.packed = r[17];
	bool thumb = (cpsr >> 5) & 1;
	cpu->executionMode = thumb ? MODE_ARM : MODE_THUMB; /* 次の行で必ず切り替わるように */
	_ARMSetMode(cpu, thumb ? MODE_THUMB : MODE_ARM);
	cpu->gprs[ARM_PC] = (int32_t) (r[15] - (thumb ? 2 : 4));
	if (thumb) ThumbWritePC(cpu);
	else ARMWritePC(cpu);
	cpu->irqh.readCPSR(cpu);
	vbaImportLast = (int) base;
	LOGI("VBA-M のステート（版 %u）を取り込みました", (unsigned) version);
	return true;
}

static bool vbaImportFile(const char* path) {
	gzFile g = gzopen(path, "rb");
	if (!g) return false;
	size_t cap = 0x80000, n = 0;
	uint8_t* d = malloc(cap);
	if (!d) { gzclose(g); return false; }
	for (;;) {
		if (n == cap) {
			if (cap > 8 * 1024 * 1024) break;
			uint8_t* nd = realloc(d, cap * 2);
			if (!nd) break;
			d = nd;
			cap *= 2;
		}
		int r = gzread(g, d + n, (unsigned) (cap - n));
		if (r <= 0) break;
		n += (size_t) r;
	}
	gzclose(g);
	bool ok = vbaApply(d, n);
	free(d);
	return ok;
}

#endif
