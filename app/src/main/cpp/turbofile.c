/*
 * mGBA for Android - ターボファイル GB / ターボファイルアドバンス（通信ポートにつなぐ外部記憶。第27弾）
 *   対応ソフト：RPGツクールGB・宇宙人田中太郎でRPGツクールGB2（GB）、RPGツクールアドバンス・ダービースタリオンアドバンス（GBA）
 *   本体 1MB ＋ メモリーカード 1MB（8KB × 128 バンクずつ）。中身は 2MB のファイル 1 つに入れる（ゲームをまたいで使う）。
 *
 *   やり取り（Shonumi の Dan Docs・GBE+ による）：
 *     ゲーム → 6C（返事 C6）・5A・命令・引数…・チェックサム・F1（返事 E7）・7E（返事 A5）
 *     そのあとゲームが F2 を送るあいだ、返事（命令・00・状態・データ…・チェックサム）を 1 バイトずつ返す
 *     返事のチェックサム = 5B − 返事の全バイトの合計（8 ビット）
 *   命令：10 状態・20 開始・22 書くバンク・23 読むバンク・24 終わり・30 64 バイト書く・40 64 バイト読む・34 64 バイトを同じ値で埋める（アドバンス）
 *   compat3.c から #include される。
 */
#ifndef TURBOFILE_C_INCLUDED
#define TURBOFILE_C_INCLUDED

#define TF_SIZE (2 * 1024 * 1024)
enum { TF_START, TF_BODY, TF_END, TF_DATA };

static bool tfEnabled = false;      /* 設定：ターボファイルをつなぐ */
static bool tfCard = true;          /* メモリーカードを差している */
static bool tfProtect = false;      /* 書き込み禁止スイッチ */
static char tfBase[480];            /* 中身のファイルの名前の前半（後ろに _gb.sav / _gba.sav を付ける） */
static char tfPath[512];            /* 中身のファイル */
static bool tfActive = false;
static uint8_t* tfData = NULL;
static bool tfDirty = false;
static int tfState = TF_START;
static int tfCount = 0;
static uint8_t tfIn[80];
static uint8_t tfOut[80];
static int tfOutLen = 0;
static uint8_t tfDevStatus = 0x01;
static int tfReadBank = 0, tfWriteBank = 0;
static bool tfSync1 = false, tfSync2 = false;
static atomic_int tfTransfers = 0;  /* やり取りした回数（テスト・表示用） */
static struct GBSIODriver tfGbDriver;
static struct mTimingEvent tfEvent;

static void tfLoad(void) {
	if (!tfData) {
		tfData = malloc(TF_SIZE);
		if (!tfData) return;
	}
	memset(tfData, 0xFF, TF_SIZE); /* フラッシュの消えた状態 */
	FILE* f = tfPath[0] ? fopen(tfPath, "rb") : NULL;
	if (f) {
		size_t n = fread(tfData, 1, TF_SIZE, f);
		fclose(f);
		LOGI("ターボファイルの中身を読みました（%u KB）", (unsigned) (n / 1024));
	}
	tfDirty = false;
}

static void tfSave(void) {
	if (!tfData || !tfDirty || !tfPath[0]) return;
	char tmp[540];
	snprintf(tmp, sizeof(tmp), "%s.tmp", tfPath);
	FILE* f = fopen(tmp, "wb");
	if (!f) return;
	size_t n = fwrite(tfData, 1, TF_SIZE, f);
	fclose(f);
	if (n == TF_SIZE && rename(tmp, tfPath) == 0) {
		tfDirty = false;
		LOGI("ターボファイルの中身を書きました");
	}
}

static void tfChecksum(void) {
	uint8_t c = 0x5B;
	for (int i = 0; i < tfOutLen; ++i) c -= tfOut[i];
	tfOut[tfOutLen++] = c;
}

static uint8_t* tfBlock(int bank, int hi, int lo) {
	size_t off = (size_t) (bank & 0xFF) * 0x2000 + (size_t) ((hi & 0x1F) << 8 | (lo & 0xFF));
	if (off + 64 > TF_SIZE) off = TF_SIZE - 64;
	return tfData + off;
}

static int tfBank(void) {
	return tfCard ? (((tfIn[2] & 1) << 7) | (tfIn[3] & 0x7F)) : (tfIn[3] & 0x7F);
}

/* 1 バイトのやり取り：ゲームが送った値から、返す値を決める */
static uint8_t tfExchange(uint8_t in) {
	atomic_fetch_add(&tfTransfers, 1);
	tfDevStatus = (tfDevStatus & ~0x80) | (tfProtect ? 0x80 : 0);
	uint8_t cardStatus = tfCard ? 0x05 : 0x01;
	switch (tfState) {
	case TF_START:
		if (in == 0x6C) {
			tfState = TF_BODY;
			tfCount = 0;
			return 0xC6;
		}
		return 0x00;
	case TF_BODY: {
		if (tfCount < (int) sizeof(tfIn)) tfIn[tfCount] = in;
		bool done = false;
		if (tfCount >= 1) {
			uint8_t cmd = tfIn[1];
			tfOutLen = 0;
			switch (cmd) {
			case 0x10:
				if (tfCount == 2) {
					int bank = tfReadBank;
					tfOut[0] = 0x10; tfOut[1] = 0x00; tfOut[2] = tfDevStatus; tfOut[3] = cardStatus;
					tfOut[4] = 0x00; tfOut[5] = (bank >> 7) & 1; tfOut[6] = bank & 0x7F; tfOut[7] = 0x00;
					tfOutLen = 8;
					done = true;
				}
				break;
			case 0x20:
			case 0x24:
				if (tfCount == (cmd == 0x20 ? 3 : 2)) {
					tfOut[0] = cmd; tfOut[1] = 0x00; tfOut[2] = tfDevStatus;
					tfOutLen = 3;
					done = true;
					if (cmd == 0x24) tfSave(); /* 書き終わり：ファイルに書く */
				}
				break;
			case 0x22:
			case 0x23:
				if (tfCount == 3) {
					tfDevStatus |= 0x08;
					if (cmd == 0x22) tfWriteBank = tfBank();
					else tfReadBank = tfBank();
					tfOut[0] = cmd; tfOut[1] = 0x00; tfOut[2] = tfDevStatus;
					tfOutLen = 3;
					done = true;
				}
				break;
			case 0x30:
				if (tfCount == 68) {
					if (!tfProtect && tfData) {
						memcpy(tfBlock(tfWriteBank, tfIn[2], tfIn[3]), &tfIn[4], 64);
						tfDirty = true;
					}
					tfOut[0] = 0x30; tfOut[1] = 0x00; tfOut[2] = tfDevStatus;
					tfOutLen = 3;
					done = true;
				}
				break;
			case 0x34:
				if (tfCount == 4) {
					if (!tfProtect && tfData) {
						memset(tfBlock(tfWriteBank, tfIn[2], tfIn[3]), tfIn[4], 64);
						tfDirty = true;
					}
					tfOut[0] = 0x34; tfOut[1] = 0x00; tfOut[2] = tfDevStatus;
					tfOutLen = 3;
					done = true;
				}
				break;
			case 0x40:
				if (tfCount == 4) {
					tfOut[0] = 0x40; tfOut[1] = 0x00; tfOut[2] = tfDevStatus;
					if (tfData) memcpy(&tfOut[3], tfBlock(tfReadBank, tfIn[2], tfIn[3]), 64);
					else memset(&tfOut[3], 0xFF, 64);
					tfOutLen = 67;
					done = true;
				}
				break;
			default:
				/* 知らない命令：状態を返しておく */
				tfOut[0] = 0x10; tfOut[1] = 0x00; tfOut[2] = tfDevStatus; tfOut[3] = cardStatus;
				tfOut[4] = 0; tfOut[5] = 0; tfOut[6] = 0; tfOut[7] = 0;
				tfOutLen = 8;
				done = true;
				break;
			}
		}
		++tfCount;
		if (done) {
			tfChecksum();
			tfState = TF_END;
			tfSync1 = tfSync2 = false;
		}
		return 0x00;
	}
	case TF_END: {
		uint8_t r = 0x00;
		if (in == 0xF1) { tfSync1 = true; r = 0xE7; }
		else if (in == 0x7E) { tfSync2 = true; r = 0xA5; }
		if (tfSync1 && tfSync2) {
			tfState = TF_DATA;
			tfCount = 0;
		}
		return r;
	}
	case TF_DATA:
	default: {
		uint8_t r = tfCount < tfOutLen ? tfOut[tfCount] : 0x00;
		++tfCount;
		if (tfCount > tfOutLen) { /* 返事を出し切った（最後に 1 回余分に受ける） */
			tfState = TF_START;
			tfCount = 0;
		}
		return r;
	}
	}
}

/* ---------- GB：ゲームが親（内部クロック）のとき ---------- */
static bool tfDrvInit(struct GBSIODriver* d) { (void) d; return true; }
static void tfDrvDeinit(struct GBSIODriver* d) { (void) d; }
static void tfDrvWriteSB(struct GBSIODriver* d, uint8_t v) { (void) d; (void) v; }
static uint8_t tfDrvWriteSC(struct GBSIODriver* d, uint8_t sc) {
	struct GB* gb = d->p->p;
	if (GBRegisterSCIsEnable(sc) && GBRegisterSCIsShiftClock(sc)) {
		d->p->pendingSB = tfExchange(gb->memory.io[GB_REG_SB]);
	}
	return sc;
}

/* GB：ゲームが子（外部クロック）で待っているとき・GBA のとき。ターボファイルが時計を出す */
static void tfTick(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	(void) cyclesLate;
	if (core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = context;
		uint8_t sc = gb->memory.io[GB_REG_SC];
		if (GBRegisterSCIsEnable(sc) && !GBRegisterSCIsShiftClock(sc)) {
			gb->memory.io[GB_REG_SB] = tfExchange(gb->memory.io[GB_REG_SB]);
			gb->memory.io[GB_REG_SC] = GBRegisterSCClearEnable(sc);
			gb->memory.io[GB_REG_IF] |= (1 << GB_IRQ_SIO);
			GBUpdateIRQs(gb);
		}
		mTimingSchedule(timing, &tfEvent, 512); /* 約 0.12ms ごと */
	}
#ifndef MGBA_DEV
	else {
		struct GBA* gba = context;
		struct GBASIO* sio = &gba->sio;
		if (sio->mode == SIO_NORMAL_8 && GBASIONormalIsStart(sio->siocnt)) {
			uint8_t out = tfExchange(gba->memory.io[REG_SIODATA8 >> 1] & 0xFF);
			gba->memory.io[REG_SIODATA8 >> 1] = out;
			sio->siocnt = GBASIONormalClearStart(sio->siocnt);
			gba->memory.io[REG_SIOCNT >> 1] = sio->siocnt;
			if (GBASIONormalIsIrq(sio->siocnt)) {
				GBARaiseIRQ(gba, GBA_IRQ_SIO, cyclesLate);
			}
		}
	}
#endif
}

#ifndef MGBA_DEV
/* GBA：通常（8 ビット）モードで開始したら、少しあとで 1 バイト交換して終わらせる */
static struct GBASIODriver tfGbaDriver;
static uint16_t tfGbaWriteRegister(struct GBASIODriver* d, uint32_t address, uint16_t value) {
	struct GBA* gba = d->p->p;
	if (address == REG_SIOCNT) {
		value |= 0x0004; /* SI：相手がいる */
		if (value & 0x0080) {
			mTimingDeschedule(&gba->timing, &tfEvent);
			mTimingSchedule(&gba->timing, &tfEvent, 2048); /* 8 ビット × 256kHz くらい */
		}
	}
	return value;
}
#endif

static void tfStart(void) {
	if (!tfEnabled || tfActive) return;
	/* GB 用とアドバンス用は別の機械なので、中身も別のファイルにする */
	if (tfBase[0]) snprintf(tfPath, sizeof(tfPath), "%s_%s.sav", tfBase, core->platform(core) == mPLATFORM_GB ? "gb" : "gba");
	else tfPath[0] = 0;
	tfLoad();
	tfState = TF_START;
	tfCount = 0;
	tfDevStatus = 0x01;
	memset(&tfEvent, 0, sizeof(tfEvent));
	tfEvent.name = "Turbo File";
	tfEvent.callback = tfTick;
	tfEvent.priority = 0x80;
	if (core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = core->board;
		memset(&tfGbDriver, 0, sizeof(tfGbDriver));
		tfGbDriver.init = tfDrvInit;
		tfGbDriver.deinit = tfDrvDeinit;
		tfGbDriver.writeSB = tfDrvWriteSB;
		tfGbDriver.writeSC = tfDrvWriteSC;
		GBSIOSetDriver(&gb->sio, &tfGbDriver);
		tfEvent.context = gb;
		mTimingSchedule(&gb->timing, &tfEvent, 512);
	}
#ifndef MGBA_DEV
	else if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		memset(&tfGbaDriver, 0, sizeof(tfGbaDriver));
		tfGbaDriver.writeRegister = tfGbaWriteRegister;
		GBASIOSetDriver(&gba->sio, &tfGbaDriver, SIO_NORMAL_8);
		tfEvent.context = gba;
	}
#endif
	else {
		return;
	}
	tfActive = true;
	runAhead = 0; /* 先読みで同じ書き込みを 2 回しないようにする */
	LOGI("ターボファイルをつなぎました（メモリーカード %s・書き込み禁止 %s）", tfCard ? "あり" : "なし", tfProtect ? "オン" : "オフ");
}

static void tfStop(void) {
	if (tfActive && core) {
		if (core->platform(core) == mPLATFORM_GB) {
			struct GB* gb = core->board;
			mTimingDeschedule(&gb->timing, &tfEvent);
			GBSIOSetDriver(&gb->sio, NULL);
		}
#ifndef MGBA_DEV
		else if (core->platform(core) == mPLATFORM_GBA) {
			struct GBA* gba = core->board;
			mTimingDeschedule(&gba->timing, &tfEvent);
			GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_8);
		}
#endif
	}
	tfSave();
	tfActive = false;
}

#endif
