/*
 * mGBA for Android - 4 人用アダプタ（DMG-07）を通信プレイ（Wi-Fi・ネット）でまねる（第27弾）
 *   GB を 4 台まで、DMG-07 でつないだのと同じに動かす（F-1 RACE・ウェーブレース・ヨッシーのクッキー など）。
 *   やり取り（Pan Docs「4 Player Adapter」による）：
 *     ・待ち合わせ（ping）：アダプタが FE STAT STAT STAT を送り、GB は 88 88 RATE SIZE を返す
 *       STAT = 下 3 ビットが自分の番号（1〜4）、ビット 4〜7 がつながっている人
 *     ・だれかが AA AA AA AA を返すと、アダプタは CC CC CC CC を送って本番（送受信）に入る
 *     ・本番：1 つの包みは SIZE × 4 バイト。各 GB は最初の SIZE バイトで自分のデータを送り、
 *       次の包みで全員分（1P・2P・3P・4P の順）が全員に届く（1 包み遅れ）
 *     ・だれかが FF FF FF を送ると、アダプタは FF だけの包みを送って待ち合わせに戻る
 *   仕組み：
 *     ・アダプタの「頭」（だれに何を送るか決める）は部屋を作った人（ID 0 = 1P）が持つ
 *     ・どの端末も、自分の GB には自分でバイトを送る（本物と同じ間隔で、GB に時計を出す）
 *     ・包みを送り終わったら、GB の返事を 1P に送る。1P は全員分そろったら次の包みを決めて配る
 *     ・ネットの遅れの分は、アダプタが少しゆっくりになるだけ（エミュレーションは止めない）
 *   net.c から #include される。
 */
#ifndef DMG07_C_INCLUDED
#define DMG07_C_INCLUDED

enum {
	NM_D7_REPLY = 'u',  /* 各端末 → 1P：GB の返事（最大 4 バイト。番号 = 包みの番号） */
	NM_D7_HEAD = 'h',   /* 1P → 全員：次の包み（値 = 種類・つながり・SIZE・RATE） */
	NM_D7_DATA0 = 'a',  /* 1P → 全員：次の包みの中身（4 バイトずつ、a〜d） */
};
enum { D7_PING = 0, D7_SWITCH = 1, D7_DATA = 2, D7_RESTART = 3 };

#define D7_CYCLES_PER_MS 4194 /* GB の時計（4.19MHz）での 1ms */

static bool d7Enabled = false;
static bool d7Active = false;
static struct GBSIODriver d7Driver;
static struct mTimingEvent d7Event;

/* この端末の GB に送る側 */
static uint8_t d7Pkt[16];
static int d7PktLen = 0;
static int d7PktPos = 0;
static int d7PktKind = D7_PING;
static uint8_t d7PktSeq = 0;
static uint8_t d7Replies[16];
static bool d7Waiting = false;     /* 次の包みを待っている */
static int64_t d7GapUntil = 0;     /* この時刻（GB の時計）までは次の包みを始めない */
static int d7Rate = 0x00, d7Size = 1;

/* 届いた次の包み */
static bool d7NextHave = false;
static uint8_t d7NextSeq = 0;
static uint32_t d7NextHead = 0;
static uint8_t d7NextData[16];
static unsigned d7NextChunks = 0;

/* 1P だけ：アダプタの頭 */
static int d7Phase = D7_PING;
static uint8_t d7HostSeq = 0;
static uint8_t d7Conn = 0;          /* つながっている人（ビット 4〜7） */
static int d7HostSize = 1, d7HostRate = 0x10;
static uint8_t d7Got[4][4];         /* 各人の返事（その包みの最初の 4 バイト） */
static bool d7GotHave[4];
static uint8_t d7Prev[4][4];        /* 前の包みのデータ（本番で配る分） */
static int64_t d7HostWaitStart = 0;
static atomic_int d7Packets = 0;    /* 送り終えた包みの数（テスト・表示用） */

static int d7MyId(void) {
	return netActive ? atomic_load(&netMyId) : 0;
}

static bool d7IsHost(void) {
	return !netActive || netRole == 0;
}

static bool d7PlayerPresent(int id) {
	if (id == d7MyId()) return true;
	return netActive && netPeerConnected(id);
}

/* 次の包みを、この端末の GB 向けに組み立てる */
static void d7ApplyNext(void) {
	int kind = d7NextHead & 3;
	uint8_t conn = (uint8_t) ((d7NextHead >> 8) & 0xF0);
	d7Size = (int) ((d7NextHead >> 16) & 0xFF);
	if (d7Size < 1 || d7Size > 4) d7Size = 1;
	d7Rate = (int) ((d7NextHead >> 24) & 0xFF);
	d7PktKind = kind;
	d7PktSeq = d7NextSeq;
	switch (kind) {
	case D7_PING: {
		uint8_t stat = conn | (uint8_t) (d7MyId() + 1);
		d7Pkt[0] = 0xFE; d7Pkt[1] = stat; d7Pkt[2] = stat; d7Pkt[3] = stat;
		d7PktLen = 4;
		break;
	}
	case D7_SWITCH:
		memset(d7Pkt, 0xCC, 4);
		d7PktLen = 4;
		break;
	case D7_DATA:
		memcpy(d7Pkt, d7NextData, 16);
		d7PktLen = d7Size * 4;
		break;
	case D7_RESTART:
	default:
		memset(d7Pkt, 0xFF, 16);
		d7PktLen = d7Size * 4;
		break;
	}
	d7PktPos = 0;
	memset(d7Replies, 0, sizeof(d7Replies));
	d7NextHave = false;
	d7NextChunks = 0;
	d7Waiting = false;
}

/* 1P：全員の返事から、次の包みを決めて配る */
static void d7HostDecide(void) {
	int nextPhase = d7Phase;
	uint8_t data[16] = { 0 };
	switch (d7Phase) {
	case D7_PING: {
		uint8_t conn = 0;
		bool sw = false;
		int master = -1;
		for (int p = 0; p < 4; ++p) {
			if (!d7GotHave[p]) continue;
			if (d7Got[p][0] == 0xAA && d7Got[p][1] == 0xAA && d7Got[p][2] == 0xAA && d7Got[p][3] == 0xAA) sw = true;
			if (d7Got[p][0] == 0x88 && d7Got[p][1] == 0x88) {
				conn |= (uint8_t) (0x10 << p);
				if (master < 0) master = p;
			}
		}
		if (master >= 0) {
			if (d7Got[master][2]) d7HostRate = d7Got[master][2];
			int sz = d7Got[master][3];
			if (sz >= 1 && sz <= 4) d7HostSize = sz;
		}
		if (sw) {
			/* 切り替えの包みでは 88 を返さないので、つながりは前のままにする */
			nextPhase = D7_SWITCH;
		} else {
			d7Conn = conn;
		}
		break;
	}
	case D7_SWITCH:
		nextPhase = D7_DATA;
		memset(d7Prev, 0, sizeof(d7Prev)); /* 最初の包みは中身がない */
		break;
	case D7_DATA: {
		bool restart = false;
		for (int p = 0; p < 4; ++p) {
			if (d7GotHave[p] && d7HostSize >= 1 && d7Got[p][0] == 0xFF && (d7HostSize < 2 || d7Got[p][1] == 0xFF) && (d7HostSize < 3 || d7Got[p][2] == 0xFF)) {
				restart = true;
			}
		}
		if (restart) {
			nextPhase = D7_RESTART;
		} else {
			for (int p = 0; p < 4; ++p) {
				for (int i = 0; i < d7HostSize; ++i) {
					data[p * d7HostSize + i] = (d7GotHave[p] && (d7Conn & (0x10 << p))) ? d7Got[p][i] : 0x00;
				}
			}
		}
		break;
	}
	case D7_RESTART:
	default:
		nextPhase = D7_PING;
		d7Conn = 0;
		break;
	}
	d7Phase = nextPhase;
	++d7HostSeq;
	uint32_t head = (uint32_t) d7Phase | ((uint32_t) d7Conn << 8) | ((uint32_t) d7HostSize << 16) | ((uint32_t) (d7HostRate & 0xFF) << 24);
	for (int p = 1; p < 4; ++p) {
		if (!d7PlayerPresent(p)) continue;
		if (d7Phase == D7_DATA) {
			for (int c = 0; c < d7HostSize; ++c) {
				uint32_t v = (uint32_t) data[c * 4] | ((uint32_t) data[c * 4 + 1] << 8) | ((uint32_t) data[c * 4 + 2] << 16) | ((uint32_t) data[c * 4 + 3] << 24);
				netSend(p, (uint8_t) (NM_D7_DATA0 + c), d7HostSeq, v);
			}
		}
		netSend(p, NM_D7_HEAD, d7HostSeq, head);
	}
	/* 自分（1P）の分 */
	d7NextSeq = d7HostSeq;
	d7NextHead = head;
	memcpy(d7NextData, data, sizeof(data));
	d7NextHave = true;
	memset(d7GotHave, 0, sizeof(d7GotHave));
	d7HostWaitStart = 0;
}

static void d7HostCheck(void) {
	if (!d7IsHost()) return;
	bool all = true;
	for (int p = 0; p < 4; ++p) {
		if (d7PlayerPresent(p) && !d7GotHave[p]) all = false;
	}
	if (!all) {
		/* 返事が来ない人は、待ちすぎたらいないことにする */
		int64_t now = nowNs();
		if (!d7HostWaitStart) d7HostWaitStart = now;
		if (now - d7HostWaitStart < 250000000LL) return;
	}
	if (d7GotHave[0]) d7HostDecide();
}

/* 返事（自分の分・ネットで届いた分）を 1P の頭に入れる */
static void d7HostReceive(int from, uint8_t seq, uint32_t v) {
	if (from < 0 || from >= 4 || seq != d7HostSeq) return;
	d7Got[from][0] = (uint8_t) v;
	d7Got[from][1] = (uint8_t) (v >> 8);
	d7Got[from][2] = (uint8_t) (v >> 16);
	d7Got[from][3] = (uint8_t) (v >> 24);
	d7GotHave[from] = true;
	d7HostCheck();
}

/* net.c の netHandle から：4 人用アダプタのメッセージ */
static bool d7Handle(const struct NetMsg* m) {
	if (!d7Active) return false;
	if (m->type == NM_D7_REPLY) {
		d7HostReceive(m->from, m->seq, m->value);
		return true;
	}
	if (m->type == NM_D7_HEAD || (m->type >= NM_D7_DATA0 && m->type < NM_D7_DATA0 + 4)) {
		if (m->seq != d7NextSeq || !d7NextHave) {
			if (m->seq != d7NextSeq) {
				d7NextSeq = m->seq;
				d7NextChunks = 0;
				d7NextHave = false;
				d7NextHead = 0xFFFFFFFFu;
			}
		}
		if (m->type == NM_D7_HEAD) {
			d7NextHead = m->value;
		} else {
			int c = m->type - NM_D7_DATA0;
			for (int i = 0; i < 4; ++i) d7NextData[c * 4 + i] = (uint8_t) (m->value >> (8 * i));
			d7NextChunks |= 1u << c;
		}
		if (d7NextHead != 0xFFFFFFFFu) {
			int kind = d7NextHead & 3;
			int size = (int) ((d7NextHead >> 16) & 0xFF);
			unsigned need = kind == D7_DATA ? ((1u << size) - 1) : 0;
			if ((d7NextChunks & need) == need) d7NextHave = true;
		}
		return true;
	}
	return false;
}

/* 包みを送り終えた：返事を 1P へ */
static void d7PacketDone(void) {
	atomic_fetch_add(&d7Packets, 1);
	uint32_t v = (uint32_t) d7Replies[0] | ((uint32_t) d7Replies[1] << 8) | ((uint32_t) d7Replies[2] << 16) | ((uint32_t) d7Replies[3] << 24);
	d7Waiting = true;
	if (d7IsHost()) {
		d7HostReceive(0, d7PktSeq, v);
	} else {
		netSend(0, NM_D7_REPLY, d7PktSeq, v);
	}
}

/* 1 バイトの間隔・包みの間（GB の時計） */
static int32_t d7ByteCycles(void) {
	if (d7PktKind == D7_PING || d7PktKind == D7_SWITCH) {
		return D7_CYCLES_PER_MS * 155 / 100; /* 0.128ms + 1.42ms */
	}
	return (int32_t) (D7_CYCLES_PER_MS * (0.128 + 0.887 + 0.106 * (d7Rate >> 4)));
}

static int32_t d7PacketCycles(void) {
	if (d7PktKind == D7_PING) {
		return D7_CYCLES_PER_MS * (17 + (d7Rate & 0x0F));
	}
	int32_t a = D7_CYCLES_PER_MS * (17 + (d7Rate & 0x0F));
	int32_t b = d7ByteCycles() * d7PktLen + D7_CYCLES_PER_MS;
	return a > b ? a : b;
}

static bool d7DrvInit(struct GBSIODriver* d) { (void) d; return true; }
static void d7DrvDeinit(struct GBSIODriver* d) { (void) d; }
static void d7DrvWriteSB(struct GBSIODriver* d, uint8_t v) { (void) d; (void) v; }
static uint8_t d7DrvWriteSC(struct GBSIODriver* d, uint8_t sc) {
	/* アダプタにつないだ GB が親（内部クロック）になっても、相手はいない（FF が返る） */
	if (GBRegisterSCIsEnable(sc) && GBRegisterSCIsShiftClock(sc)) {
		d->p->pendingSB = 0xFF;
	}
	return sc;
}

static void d7Tick(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	(void) cyclesLate;
	struct GB* gb = context;
	if (netActive) netService();
	int64_t now = (int64_t) mTimingGlobalTime(timing);
	if (d7Waiting || d7PktPos >= d7PktLen) {
		if (d7IsHost()) d7HostCheck();
		if (d7NextHave && now >= d7GapUntil) {
			d7ApplyNext();
			d7GapUntil = now + d7PacketCycles();
		} else {
			mTimingSchedule(timing, &d7Event, D7_CYCLES_PER_MS / 2);
			return;
		}
	}
	/* 1 バイト：GB が子として待っていれば交換する。待っていなければ、受け取れない（返事は 00） */
	uint8_t sc = gb->memory.io[GB_REG_SC];
	uint8_t reply = 0x00;
	if (GBRegisterSCIsEnable(sc) && !GBRegisterSCIsShiftClock(sc)) {
		reply = gb->memory.io[GB_REG_SB];
		gb->memory.io[GB_REG_SB] = d7Pkt[d7PktPos];
		gb->memory.io[GB_REG_SC] = GBRegisterSCClearEnable(sc);
		gb->memory.io[GB_REG_IF] |= (1 << GB_IRQ_SIO);
		GBUpdateIRQs(gb);
	}
	d7Replies[d7PktPos] = reply;
	++d7PktPos;
	if (d7PktPos >= d7PktLen) {
		d7PacketDone();
		mTimingSchedule(timing, &d7Event, D7_CYCLES_PER_MS / 2);
		return;
	}
	mTimingSchedule(timing, &d7Event, d7ByteCycles());
}

static void d7Start(void) {
	if (!d7Enabled || d7Active || !core || core->platform(core) != mPLATFORM_GB) return;
	struct GB* gb = core->board;
	memset(&d7Driver, 0, sizeof(d7Driver));
	d7Driver.init = d7DrvInit;
	d7Driver.deinit = d7DrvDeinit;
	d7Driver.writeSB = d7DrvWriteSB;
	d7Driver.writeSC = d7DrvWriteSC;
	GBSIOSetDriver(&gb->sio, &d7Driver);
	memset(&d7Event, 0, sizeof(d7Event));
	d7Event.context = gb;
	d7Event.name = "DMG-07";
	d7Event.callback = d7Tick;
	d7Event.priority = 0x80;
	d7Phase = D7_PING;
	d7HostSeq = 0;
	d7Conn = 0;
	d7HostSize = 1;
	d7HostRate = 0x10;
	memset(d7GotHave, 0, sizeof(d7GotHave));
	d7HostWaitStart = 0;
	d7PktLen = 0;
	d7PktPos = 0;
	d7Waiting = true;
	d7GapUntil = 0;
	d7NextHave = false;
	d7NextChunks = 0;
	d7NextSeq = 0;
	if (d7IsHost()) {
		/* 最初の包み（だれもつながっていない待ち合わせ） */
		d7NextHead = (uint32_t) D7_PING | (1u << 16) | (0x10u << 24);
		d7NextHave = true;
	}
	mTimingSchedule(&gb->timing, &d7Event, D7_CYCLES_PER_MS);
	d7Active = true;
	runAhead = 0;
	LOGI("4 人用アダプタ（DMG-07）をつなぎました（%s）", d7IsHost() ? "部屋を作った側：アダプタの頭" : "入った側");
}

static void d7Stop(void) {
	if (d7Active && core && core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = core->board;
		mTimingDeschedule(&gb->timing, &d7Event);
		GBSIOSetDriver(&gb->sio, NULL);
	}
	d7Active = false;
}

#endif
