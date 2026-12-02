/*
 * mGBA for Android - ゲームが止まった（フリーズした）ことを見つける（第22弾）。mgba_jni.c の最後で #include する
 *   画面のもと（VRAM・OAM・パレット・画面のレジスタ）が変わらないまま、次のどれかが続いたら「止まった」とする
 *     1. CPU が眠ったまま、起こす割り込みが 1 つもない（二度と起きない）
 *     2. 割り込みを止めたまま、同じ小さな範囲をずっと回っていて、ボタンを押しても何も変わらない
 *     3. おかしな番地に飛んだ（mGBA のログ）
 *     4. CPU が知らない命令を実行した（GB は実機でも止まる）
 *     5. 内蔵の BIOS（本物の代わり）にない機能が呼ばれた
 *     6. 起動してから一度も画面が描かれず、ボタンを押しても変わらない
 *   誤って止まったと言わないよう、はっきりした証拠があるときだけ知らせる
 */

#ifndef GUARD_C_INCLUDED
#define GUARD_C_INCLUDED

#include <mgba/internal/gb/gb.h>
#include <mgba/internal/sm83/sm83.h>

enum {
	GUARD_RUNNING = 0,
	GUARD_HALT_NO_IRQ = 1,
	GUARD_LOOP_NO_IRQ = 2,
	GUARD_BAD_JUMP = 3,
	GUARD_ILLEGAL = 4,
	GUARD_BIOS_STUB = 5,
	GUARD_NO_PICTURE = 6,
};

static bool guardOn = true;
static uint32_t guardFrame;          /* 起動してからのフレーム数 */
static uint32_t guardHash, guardFirstHash;
static uint32_t guardSameFrames;     /* 画面のもとが変わらないフレーム数 */
static bool guardEverChanged;
static uint32_t guardPcMin, guardPcMax, guardPcFrames; /* 割り込みなしで回っている範囲 */
static uint32_t guardHaltFrames;
static atomic_uint guardBadJumpFrame, guardIllegalFrame, guardStubFrame; /* ログが出たフレーム（+1。0 = なし） */
static atomic_int guardCause;
static atomic_uint guardPc;
static atomic_uint guardCauseFrame;
static bool guardLatched;
static uint32_t guardPrevKeys;
static unsigned guardPresses;        /* 画面が変わらないあいだに A・START が押された回数 */
static atomic_uint guardErrCount;    /* おかしな番地・知らない命令のログの数 */
static uint32_t guardErrLast, guardErrSeconds;
static uint32_t guardFirstFull;      /* 起動直後の画面のもと（ぜんぶ読んだ要約） */

static void guardReset(void) {
	guardFrame = 0;
	guardHash = guardFirstHash = guardFirstFull = 0;
	guardSameFrames = 0;
	guardEverChanged = false;
	guardPcMin = UINT32_MAX;
	guardPcMax = 0;
	guardPcFrames = 0;
	guardHaltFrames = 0;
	atomic_store(&guardBadJumpFrame, 0);
	atomic_store(&guardIllegalFrame, 0);
	atomic_store(&guardStubFrame, 0);
	atomic_store(&guardCause, GUARD_RUNNING);
	atomic_store(&guardPc, 0);
	atomic_store(&guardCauseFrame, 0);
	guardLatched = false;
	guardPrevKeys = 0;
	guardPresses = 0;
	atomic_store(&guardErrCount, 0);
	guardErrLast = 0;
	guardErrSeconds = 0;
}

/* mGBA のログから、止まる原因になりそうなものを拾う（ログのスレッドはエミュレーターのスレッド） */
static void guardLog(const char* format) {
	if (!format) return;
	if (strstr(format, "Jumped to invalid address")) { atomic_store(&guardBadJumpFrame, guardFrame + 1); atomic_fetch_add(&guardErrCount, 1); }
	else if (strstr(format, "illegal opcode") || strstr(format, "Illegal opcode")) { atomic_store(&guardIllegalFrame, guardFrame + 1); atomic_fetch_add(&guardErrCount, 1); }
	else if (strstr(format, "Stub software interrupt")) atomic_store(&guardStubFrame, guardFrame + 1);
}

static inline uint32_t guardMix(uint32_t h, uint32_t v) {
	h ^= v;
	return h * 0x01000193u;
}

/* 画面のもとをぜんぶ読んで要約する（ときどきだけ） */
static uint32_t guardFullHash(void) {
	uint32_t h = 0x811C9DC5u;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		for (int i = 0; i < 512; ++i) h = guardMix(h, gba->video.palette[i]);
		if (gba->video.vram) for (int i = 0; i < 0xC000; ++i) h = guardMix(h, gba->video.vram[i]);
	} else {
		struct GB* gb = core->board;
		for (int i = 0; i < 64; ++i) h = guardMix(h, gb->video.palette[i]);
		if (gb->video.vram) for (int i = 0; i < 0x4000; ++i) h = guardMix(h, gb->video.vram[i]);
	}
	return h;
}

/* 画面のもとを軽く要約する（毎回ぜんぶは読まない） */
static uint32_t guardScreenHash(void) {
	uint32_t h = 0x811C9DC5u;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		for (int i = 0; i < 512; i += 3) h = guardMix(h, gba->video.palette[i]);
		for (int i = 0; i < 512; i += 2) h = guardMix(h, gba->video.oam.raw[i]);
		if (gba->video.vram) for (int i = 0; i < 0xC000; i += 23) h = guardMix(h, gba->video.vram[i]);
		for (int i = 0; i < 0x28; ++i) h = guardMix(h, gba->memory.io[i]); /* DISPCNT〜BG の位置 */
	} else {
		struct GB* gb = core->board;
		for (int i = 0; i < 64; ++i) h = guardMix(h, gb->video.palette[i]);
		for (int i = 0; i < 160; ++i) h = guardMix(h, gb->video.oam.raw[i]);
		if (gb->video.vram) for (int i = 0; i < 0x4000; i += 7) h = guardMix(h, gb->video.vram[i]);
		h = guardMix(h, gb->memory.io[GB_REG_LCDC]);
		h = guardMix(h, gb->memory.io[GB_REG_SCX] | (gb->memory.io[GB_REG_SCY] << 8));
		h = guardMix(h, gb->memory.io[GB_REG_BGP] | (gb->memory.io[GB_REG_OBP0] << 8) | (gb->memory.io[GB_REG_OBP1] << 16));
		h = guardMix(h, gb->memory.io[GB_REG_WX] | (gb->memory.io[GB_REG_WY] << 8));
	}
	return h;
}

static bool guardRecent(atomic_uint* at, uint32_t within) {
	uint32_t f = atomic_load(at);
	return f && guardFrame + 1 - f <= within;
}

/* 1 フレーム進めるたびに呼ぶ（coreLock を持っていること） */
static void guardFrameDone(void) {
	if (!guardOn || !core) return;
	++guardFrame;
	/* おかしな番地・知らない命令が 2 秒続けて毎フレームのように出ていたら、壊れた所を走っている */
	if (guardFrame % 60 == 0) {
		uint32_t n = atomic_load(&guardErrCount);
		guardErrSeconds = n - guardErrLast >= 60 ? guardErrSeconds + 1 : 0;
		guardErrLast = n;
		if (guardErrSeconds >= 2 && !guardLatched) {
			int c = guardRecent(&guardIllegalFrame, 60) ? GUARD_ILLEGAL : GUARD_BAD_JUMP;
			uint32_t pc = core->platform(core) == mPLATFORM_GBA ? (uint32_t) ((struct GBA*) core->board)->cpu->gprs[ARM_PC] : ((struct GB*) core->board)->cpu->pc;
			guardLatched = true;
			atomic_store(&guardPc, pc);
			atomic_store(&guardCauseFrame, guardFrame);
			atomic_store(&guardCause, c);
			addLog("止まったようです（理由 %d、PC %08X、起動から %u 秒）", c, pc, guardFrame / 60);
			return;
		}
	}
	/* 2 フレームに 1 回だけ見る（軽くするため） */
	if (guardFrame & 1) return;
	uint32_t k = atomic_load(&keys);
	if (k & ~guardPrevKeys & 0x9) ++guardPresses; /* A・START（ほとんどのゲームで、押せば何か起きるボタン） */
	guardPrevKeys = k;
	uint32_t h = guardScreenHash();
	if (guardFrame == 2) {
		guardFirstHash = h;
		guardFirstFull = guardFullHash();
	}
	if (h != guardHash) {
		guardHash = h;
		guardSameFrames = 0;
		if (guardFrame > 2 && h != guardFirstHash) guardEverChanged = true;
		guardPcMin = UINT32_MAX;
		guardPcMax = 0;
		guardPcFrames = 0;
		guardHaltFrames = 0;
		guardPresses = 0;
		if (guardLatched && guardErrSeconds == 0) {
			/* また動き出した */
			guardLatched = false;
			atomic_store(&guardCause, GUARD_RUNNING);
		}
		return;
	}
	guardSameFrames += 2;

	uint32_t pc;
	bool halted, noIrq, irqOff;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		pc = (uint32_t) gba->cpu->gprs[ARM_PC];
#ifdef MGBA_DEV
		uint16_t ie = gba->memory.io[GBA_REG(IE)], ime = gba->memory.io[GBA_REG(IME)];
#else
		uint16_t ie = gba->memory.io[REG_IE >> 1], ime = gba->memory.io[REG_IME >> 1];
#endif
		halted = gba->cpu->halted;
		noIrq = (ie & 0x3FFF) == 0;
		irqOff = noIrq || !(ime & 1) || gba->cpu->cpsr.i;
	} else {
		struct GB* gb = core->board;
		pc = gb->cpu->pc;
		halted = gb->cpu->halted;
		noIrq = (gb->memory.ie & 0x1F) == 0;
		irqOff = noIrq || !gb->memory.ime;
	}

	int cause = GUARD_RUNNING;
	if (halted && noIrq) {
		guardHaltFrames += 2;
		if (guardHaltFrames >= 120) cause = GUARD_HALT_NO_IRQ;
	} else {
		guardHaltFrames = 0;
	}
	if (!halted && irqOff) {
		if (pc < guardPcMin) guardPcMin = pc;
		if (pc > guardPcMax) guardPcMax = pc;
		guardPcFrames += 2;
		if (guardPcMax - guardPcMin > 64) {
			/* 範囲が広い：ふつうに動いている（読み込み中など）。数え直す */
			guardPcMin = guardPcMax = pc;
			guardPcFrames = 0;
		} else if (guardPcFrames >= 300 && guardPresses >= 3 && cause == GUARD_RUNNING) {
			/* ボタンを押しても何も変わらない（ボタンを待っているだけなら、押せば動くはず） */
			cause = GUARD_LOOP_NO_IRQ;
		}
	} else {
		guardPcMin = UINT32_MAX;
		guardPcMax = 0;
		guardPcFrames = 0;
	}
	if (cause == GUARD_RUNNING && guardSameFrames >= 120) {
		if (guardRecent(&guardIllegalFrame, guardSameFrames + 4)) cause = GUARD_ILLEGAL;
		else if (guardRecent(&guardBadJumpFrame, guardSameFrames + 4)) cause = GUARD_BAD_JUMP;
		else if (guardRecent(&guardStubFrame, guardSameFrames + 4) && guardSameFrames >= 240) cause = GUARD_BIOS_STUB;
	}
	if (cause == GUARD_RUNNING && !guardEverChanged && guardFrame >= 60 * 20 && guardPresses >= 3) {
		/* 何も描かないまま、ボタンを押しても変わらない（音だけのソフトなどもあるので、押したときだけ） */
		/* 軽い要約では見落とすことがあるので、ぜんぶ読んで確かめる */
		if (guardFullHash() != guardFirstFull) guardEverChanged = true;
		else cause = GUARD_NO_PICTURE;
	}

	if (cause != GUARD_RUNNING && !guardLatched) {
		guardLatched = true;
		atomic_store(&guardPc, pc);
		atomic_store(&guardCauseFrame, guardFrame);
		atomic_store(&guardCause, cause);
		addLog("止まったようです（理由 %d、PC %08X、起動から %u 秒）", cause, pc, guardFrame / 60);
	}
}

/* 止まったか：[理由, PC, 起動からの秒数（止まったとき）, 一度でも画面が描かれたか] */
JNIEXPORT jintArray JNICALL JNI_FN(guardPoll)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint v[4] = { atomic_load(&guardCause), (jint) atomic_load(&guardPc), (jint) (atomic_load(&guardCauseFrame) / 60), guardEverChanged ? 1 : 0 };
	jintArray a = (*env)->NewIntArray(env, 4);
	if (a) (*env)->SetIntArrayRegion(env, a, 0, 4, v);
	return a;
}

/* 見張りを入れる・切る。入れるときは最初から見直す（リセットしたあとなど） */
JNIEXPORT void JNICALL JNI_FN(guardSetEnabled)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	guardOn = on;
	if (on) guardReset();
	pthread_mutex_unlock(&coreLock);
}

#endif
