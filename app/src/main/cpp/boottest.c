/*
 * mGBA for Android - ROM 一覧の全部を数秒ずつ起動して、止まるものを探す（第28弾）
 *   遊んでいるゲームとは別に、見えないところでもう 1 つ mGBA を作って動かす。
 *   結果：0 = 動いた（絵が変わる）、1 = 何も描かれない（ずっと 1 色）、2 = 読み込めない、
 *         3 = おかしな番地に飛んだ、4 = 割り込みなしで眠ったまま、5 = 絵が最初から最後まで変わらない（止まっているかも）
 *   compat3.c から #include される。
 */
#ifndef BOOTTEST_C_INCLUDED
#define BOOTTEST_C_INCLUDED

#include <mgba/internal/sm83/sm83.h>

static int bootTestRun(const char* path, int frames) {
	struct VFile* vf = VFileOpen(path, O_RDONLY);
	if (!vf) return 2;
	struct mCore* c = mCoreFindVF(vf);
	if (!c) {
		vf->close(vf);
		return 2;
	}
	if (!c->init(c)) {
		vf->close(vf);
		return 2;
	}
	mCoreInitConfig(c, NULL);
	mCoreConfigSetIntValue(&c->config, "skipBios", 1);
	mCoreLoadConfig(c);
	if (!c->loadROM(c, vf)) {
		mCoreConfigDeinit(&c->config);
		c->deinit(c);
		return 2;
	}
	color_t* buf = calloc(256 * 224, sizeof(color_t));
	if (!buf) {
		mCoreConfigDeinit(&c->config);
		c->deinit(c);
		return 2;
	}
	c->setVideoBuffer(c, buf, 256);
	c->reset(c);
	uint32_t first = 0, last = 0;
	bool changed = false, anyColor = false;
	int result = 0;
	for (int f = 0; f < frames; ++f) {
		c->runFrame(c);
		if (f % 10 == 9) {
			unsigned w, h;
#ifdef MGBA_DEV
			c->currentVideoSize(c, &w, &h);
#else
			c->desiredVideoDimensions(c, &w, &h);
#endif
			uint32_t hsh = 2166136261u;
			color_t c0 = buf[0];
			for (unsigned y = 0; y < h; ++y) {
				for (unsigned x = 0; x < w; ++x) {
					color_t px = buf[y * 256 + x];
					hsh = (hsh ^ (uint32_t) px) * 16777619u;
					if (((px ^ c0) & 0xF8F8F8) != 0) anyColor = true;
				}
			}
			if (!first) first = hsh;
			else if (hsh != last) changed = true;
			last = hsh;
		}
		/* おかしな番地・割り込みなしの眠り */
		if (c->platform(c) == mPLATFORM_GBA) {
			struct GBA* gba = c->board;
			uint32_t pc = (uint32_t) gba->cpu->gprs[15];
			uint32_t region = pc >> 24;
			if (!(region == 0 || region == 2 || region == 3 || (region >= 8 && region <= 0xD))) { result = 3; break; }
			if (gba->cpu->halted && !gba->memory.io[0x200 >> 1]) { result = 4; break; }
		} else {
			struct GB* gb = c->board;
			uint16_t pc = gb->cpu->pc;
			if (pc >= 0xFEA0 && pc < 0xFF80) { result = 3; break; }
			if (gb->cpu->halted && !gb->memory.ie) { result = 4; break; }
		}
	}
	if (!result) {
		if (!anyColor && !changed) result = 1;
		else if (!changed) result = 5;
	}
	mCoreConfigDeinit(&c->config);
	c->deinit(c);
	free(buf);
	return result;
}

#endif
