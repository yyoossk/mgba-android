/*
 * mGBA for Android - GBA の通信ポートの汎用（GPIO）モードにつなぐ周辺機器（第28弾）
 *   ・ソウルドールアダプタ（レジェンズ 甦る試練の島・サイン・オブ・ネクロム）：
 *     ソウルドールの中の 1KB の EEPROM（24LC08）をファイルで持つ。Dan Docs・GBE+ の動きどおり
 *   ・マルチプラストオンシステム（冒険遊記プラストワールド）：選んだプラスター（16 ビットの番号）を送る
 *   ・AGB-006（赤外線アダプタ。サイバードライブゾイド）：光の立ち上がりで割り込みを起こし、
 *     ゾイドのおもちゃへの命令（撃つ・跳ぶ・前・後ろ）を読み取って画面に出す
 *   安定版だけ（gba/sio.c の GBASIOWriteRCNT から呼ばれる）。compat3.c から #include される。
 */
#ifndef GBAGPIO_C_INCLUDED
#define GBAGPIO_C_INCLUDED

#ifndef MGBA_DEV
enum { GP_NONE = 0, GP_SOUL_DOLL = 1, GP_MPOS = 2, GP_AGB006 = 3 };
static int gpDevice = GP_NONE;                 /* 設定 */

/* ---------- ソウルドールアダプタ ---------- */
enum { SDA_ECHO, SDA_READ, SDA_WRITE };
static char sdaPath[512];
static uint8_t sdaData[0x400];
static bool sdaLoaded = false, sdaDirty = false;
static int sdaState = SDA_ECHO;
static uint8_t sdaBytes[4];
static int sdaByteCount = 0;
static uint32_t sdaWords[64];
static int sdaWordCount = 0;
static uint32_t sdaStop = 0xFF2727FF;
static uint16_t sdaPrevData = 0, sdaPrevWrite = 0;
static int sdaDataCount = 0;
static uint16_t sdaAddr = 0;
static int sdaCmd = 0xFF;
static bool sdaGetSlave = true;
static atomic_int sdaBytesRead = 0, sdaBytesWritten = 0;

static void sdaReset(void) {
	sdaState = SDA_ECHO;
	sdaByteCount = sdaWordCount = 0;
	sdaStop = 0xFF2727FF;
	sdaPrevData = sdaPrevWrite = 0;
	sdaDataCount = 0;
	sdaAddr = 0;
	sdaCmd = 0xFF;
	sdaGetSlave = true;
}

static void sdaLoad(void) {
	sdaLoaded = false;
	sdaDirty = false;
	FILE* f = sdaPath[0] ? fopen(sdaPath, "rb") : NULL;
	if (!f) {
		/* ファイルがない：空のソウルドール（EEPROM の消えた状態）にする */
		memset(sdaData, 0xFF, sizeof(sdaData));
		sdaLoaded = sdaPath[0] != 0;
		return;
	}
	size_t n = fread(sdaData, 1, sizeof(sdaData), f);
	fclose(f);
	sdaLoaded = n == sizeof(sdaData);
	if (!sdaLoaded) LOGE("ソウルドールのファイルは 1024 バイトでなければなりません（%u バイト）", (unsigned) n);
}

static void sdaSave(void) {
	if (!sdaDirty || !sdaPath[0]) return;
	FILE* f = fopen(sdaPath, "wb");
	if (!f) return;
	fwrite(sdaData, 1, sizeof(sdaData), f);
	fclose(f);
	sdaDirty = false;
	LOGI("ソウルドールの中身を書きました");
}

static void sdaPush(uint16_t r) {
	sdaBytes[sdaByteCount++] = (uint8_t) r;
	if (sdaByteCount == 4) {
		uint32_t w = ((uint32_t) sdaBytes[0] << 24) | ((uint32_t) sdaBytes[1] << 16) | ((uint32_t) sdaBytes[2] << 8) | sdaBytes[3];
		if (sdaWordCount == 64) {
			memmove(sdaWords, sdaWords + 1, sizeof(sdaWords[0]) * 63);
			--sdaWordCount;
		}
		sdaWords[sdaWordCount++] = w;
		sdaByteCount = 0;
	}
}

static uint16_t sdaProcess(uint16_t written) {
	uint16_t r = written;
	if (!sdaLoaded) return r;
	switch (sdaState) {
	case SDA_ECHO:
	case SDA_WRITE:
		if (r == 0x802D && sdaPrevData == 0x80A5) r = 0x8025;
		else if (r == 0x802F) r = 0x8027;
		sdaPush(r);
		if (sdaState == SDA_ECHO && sdaPrevWrite == 0x8020 && written == 0x802D) {
			sdaByteCount = sdaWordCount = 0;
			sdaGetSlave = true;
		}
		break;
	case SDA_READ:
		sdaPush(r);
		if (sdaWordCount && sdaWords[sdaWordCount - 1] == 0xADAFAFAD) {
			sdaState = SDA_ECHO;
			sdaDataCount = 0;
			sdaByteCount = sdaWordCount = 0;
			sdaStop = 0xFF2727FF;
			sdaGetSlave = true;
		} else if (sdaDataCount < 32) {
			int idx = sdaDataCount / 4;
			int bit = (sdaData[sdaAddr & 0x3FF] >> (7 - idx)) & 1;
			r = 0x8000;
			switch (sdaDataCount % 4) {
			case 0:
			case 3:
				r |= bit ? 0x2D : 0x25;
				break;
			default:
				r |= bit ? 0x2F : 0x27;
				break;
			}
			++sdaDataCount;
		}
		break;
	}
	if (sdaWordCount) {
		if (sdaWordCount == 1 && sdaCmd == 0 && sdaGetSlave && sdaWords[0] != 0xADAFA7A5) {
			sdaState = SDA_WRITE;
			sdaStop = 0xFF2727FF;
			sdaDataCount = 1;
			sdaCmd = 0xFF;
		} else if ((sdaWords[sdaWordCount - 1] | 0xFF0000FF) == sdaStop && sdaWordCount >= 9) {
			--sdaWordCount; /* 終わりの印を捨てる */
			uint8_t b = 0;
			for (int x = 0; x < 8; ++x) {
				if (sdaWords[sdaWordCount - x - 1] & 0x800) b |= (uint8_t) (1 << x);
			}
			switch (sdaState) {
			case SDA_ECHO:
				if ((b >> 4) == 0xA && sdaGetSlave) {
					int last = sdaCmd;
					sdaAddr = (uint16_t) ((sdaAddr & ~0x300) | ((b & 0x6) << 7));
					sdaCmd = b & 1;
					sdaGetSlave = false;
					if (last == 0 && sdaCmd == 1) {
						sdaState = SDA_READ;
						sdaStop = 0xFFA7A7FF;
						sdaDataCount = 0;
						sdaCmd = 0xFF;
					}
				} else if (!sdaGetSlave) {
					sdaAddr = (uint16_t) ((sdaAddr & ~0xFF) | b);
					sdaGetSlave = true;
				}
				break;
			case SDA_READ:
				++sdaAddr;
				sdaDataCount = 0;
				atomic_fetch_add(&sdaBytesRead, 1);
				break;
			case SDA_WRITE:
				sdaData[sdaAddr & 0x3FF] = b;
				sdaDirty = true;
				atomic_fetch_add(&sdaBytesWritten, 1);
				++sdaAddr;
				if (++sdaDataCount == 17) {
					sdaState = SDA_ECHO;
					sdaStop = 0xFF2727FF;
					sdaDataCount = 0;
					sdaCmd = 0xFF;
					sdaGetSlave = false;
				}
				break;
			}
			sdaAddr &= 0x3FF;
			sdaWordCount = 0;
		}
	}
	sdaPrevData = r;
	sdaPrevWrite = written;
	return r;
}

/* ---------- マルチプラストオンシステム ---------- */
static uint16_t mposId = 0;
static uint16_t mposData[38];
static int mposCount = 0;
static uint16_t mposBuiltFor = 0xFFFF;
static atomic_int mposSent = 0;

static void mposBuild(void) {
	int n = 0;
	mposData[n++] = 0x80B9; mposData[n++] = 0x80B1; mposData[n++] = 0x80BB; mposData[n++] = 0x80BB;
	for (uint16_t mask = 0x8000; mask; mask >>= 1) {
		if (mposId & mask) { mposData[n++] = 0x80BE; mposData[n++] = 0x80BC; }
		else { mposData[n++] = 0x80B8; mposData[n++] = 0x80BA; }
	}
	mposData[n++] = 0x80B8; mposData[n++] = 0x80BA;
	mposBuiltFor = mposId;
	mposCount = 0;
}

static uint16_t mposProcess(uint16_t written) {
	if (mposBuiltFor != mposId) mposBuild();
	if (written == 0x80F0) {
		/* 始めの合図（そのまま返す） */
		mposBuild();
		return written;
	}
	if (written == 0x80BD) mposCount = 0;
	uint16_t r = mposData[mposCount++];
	if (mposCount == 37) {
		mposCount = 0;
		atomic_fetch_add(&mposSent, 1);
	}
	return r;
}

/* ---------- AGB-006（赤外線アダプタ。サイバードライブゾイド） ---------- */
static uint16_t irgPrev = 0;
static bool irgOn = false;
static int64_t irgEdgeAt = 0, irgOffCycles = 0x10000;
static int irgDelays[64];
static int irgDelayCount = 0;
static atomic_int irgLastAction = -1;   /* ゾイドが受け取った動き（表示用） */
static atomic_int irgIrqs = 0;

static void irgDecode(void) {
	for (int x = 0; x < irgDelayCount; ++x) {
		if (irgDelays[x] >= 0x10000 && irgDelays[x] < 0x20000 && x + 12 < irgDelayCount) {
			int code = 0;
			bool bad = false;
			for (int y = 0; y < 12; ++y) {
				int d = irgDelays[x + 1 + y];
				if (d >= 0x3000 && d <= 0x4000) code |= 1 << (11 - y);
				else if (d >= 0x2000) { bad = true; break; }
			}
			if (bad) continue;
			int b2 = (code >> 8) & 0xF, b1 = (code >> 4) & 0xF, b0 = code & 0xF;
			int action = 0; /* 0 = 合わせる、1 = 撃つ、2 = 跳ぶ、3 = 前、6 = 後ろ */
			if (b2 == 0x8 || b2 == 0xA) {
				action = b1 == 0 ? (b0 & 1 ? 2 : 1) : (b1 < 8 ? 3 : 6);
			}
			atomic_store(&irgLastAction, action | ((b2 >= 0xA) ? 0x100 : 0));
		}
	}
	irgDelayCount = 0;
}

static uint16_t irgProcess(struct GBASIO* sio, uint16_t written) {
	struct GBA* gba = sio->p;
	int64_t now = (int64_t) mTimingGlobalTime(&gba->timing);
	int64_t since = now - irgEdgeAt;
	if (irgOn && since >= 0x10000) {
		irgOn = false;
		irgOffCycles = 0x10000;
	}
	if ((written & 0x0108) && !(irgPrev & 0x8)) {
		GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
		atomic_fetch_add(&irgIrqs, 1);
	}
	if ((written & 0x8) && !(irgPrev & 0x8) && !irgOn) {
		int64_t off = irgOffCycles ? irgOffCycles : since;
		if (!irgOffCycles) off = since;
		if (off > 0x1000 && irgDelayCount < 64) irgDelays[irgDelayCount++] = (int) (off > 0x1FFFF ? 0x1FFFF : off);
		irgEdgeAt = now;
		irgOffCycles = 0;
		irgOn = true;
	} else if (!(written & 0x8) && (irgPrev & 0x8) && irgOn) {
		irgEdgeAt = now;
		irgOn = false;
	}
	irgPrev = written;
	if (!irgOn && now - irgEdgeAt >= 0x10000 && irgDelayCount) irgDecode();
	return written;
}

/* gba/sio.c の GBASIOWriteRCNT から：周辺機器がつながっていれば返す値を決める */
uint16_t mgbaAndroidRcntHook(struct GBASIO* sio, uint16_t written, uint16_t normal);
uint16_t mgbaAndroidRcntHook(struct GBASIO* sio, uint16_t written, uint16_t normal) {
	if (!(written & 0x8000) || (written & 0x4000)) return normal; /* 汎用モードのときだけ */
	switch (gpDevice) {
	case GP_SOUL_DOLL:
		return sdaProcess(written);
	case GP_MPOS:
		return mposProcess(written);
	case GP_AGB006:
		return irgProcess(sio, written);
	default:
		return normal;
	}
}

static void gpStart(void) {
	if (gpDevice == GP_SOUL_DOLL) {
		sdaReset();
		sdaLoad();
		LOGI("ソウルドールアダプタをつなぎました（%s）", sdaLoaded ? "ソウルドールあり" : "ソウルドールなし");
	} else if (gpDevice == GP_MPOS) {
		mposBuild();
		LOGI("マルチプラストオンシステムをつなぎました（プラスター %04X）", mposId);
	} else if (gpDevice == GP_AGB006) {
		irgPrev = 0;
		irgOn = false;
		irgDelayCount = 0;
		irgOffCycles = 0x10000;
		LOGI("AGB-006（赤外線アダプタ）をつなぎました");
	}
}

static void gpStop(void) {
	if (gpDevice == GP_SOUL_DOLL) sdaSave();
}

static void gpReset(void) {
	gpStop();
	gpDevice = GP_NONE;
	sdaPath[0] = 0;
	mposId = 0;
	mposBuiltFor = 0xFFFF;
	atomic_store(&irgLastAction, -1);
}
#else
static void gpStart(void) {}
static void gpStop(void) {}
static void gpReset(void) {}
#endif

#endif
