/*
 * mGBA for Android - 赤外線（第28弾）
 *   ・GBC の赤外線ポート（RP レジスタ 0xFF56）と、HuC1・HuC3 カートリッジの赤外線を、
 *     1 台で 2 本つないだとき（左右の 2 画面）の 2 本のあいだで受け渡す
 *     （ポケモン金銀・クリスタルのふしぎなおくりもの、ピカチュウ GS、ロボットポンコッツ など）
 *   ・フルチェンジャー（ズックズックヒーローズ）：スマホを振る代わりに、コズミックキャラクターの番号を選んで光を送る
 *
 *   光の入・切は「そのゲームの時間（サイクル）」付きで覚える。相手の時間がまだ追いついていなければ、
 *   少し待ってから読む（赤外線はとても短い光の長さで数えるので、時間をそろえないと読めない）。
 *   Pan Docs・Dan Docs（Full Changer）による。compat3.c から #include される。
 */
#ifndef IR_C_INCLUDED
#define IR_C_INCLUDED

#define IR_HIST 512
struct IrPort {
	struct GB* gb;
	atomic_llong now;        /* 最後に分かっている、このゲームの時間 */
	atomic_bool active;      /* 最近、赤外線を使った */
	atomic_bool led;
	pthread_mutex_t lock;
	int64_t histT[IR_HIST];
	bool histOn[IR_HIST];
	int histPos, histCount;
};
static struct IrPort irPorts[2] = { { .lock = PTHREAD_MUTEX_INITIALIZER }, { .lock = PTHREAD_MUTEX_INITIALIZER } };
static bool irEnabled = true;          /* 設定：2 本のあいだで赤外線を受け渡す */
static atomic_int irReads = 0, irLightSeen = 0; /* テスト・表示用 */

/* フルチェンジャー：送る予定の光（時間つき。このゲームの時間で） */
static atomic_int fcPending = 0;       /* 送るコズミックキャラクターの番号（0 = なし） */
static int64_t fcStart = 0;
static int fcEdges[40];                /* 光の入・切が変わる時間（開始からのサイクル） */
static int fcEdgeCount = 0;
static atomic_int fcSent = 0;

static int64_t irTime(struct GB* gb) {
	return (int64_t) mTimingGlobalTime(&gb->timing);
}

static int irIndex(struct GB* gb) {
#ifndef MGBA_DEV
	if (linkActive && !linkIsGba) {
		for (int i = 0; i < 2 && i < linkCount; ++i) {
			if (linkP[i].core && linkP[i].core->board == gb) return i;
		}
	}
#endif
	return 0;
}

static void irRecord(struct IrPort* p, int64_t t, bool on) {
	pthread_mutex_lock(&p->lock);
	if (p->histCount == 0 || p->histOn[(p->histPos + IR_HIST - 1) % IR_HIST] != on) {
		p->histT[p->histPos] = t;
		p->histOn[p->histPos] = on;
		p->histPos = (p->histPos + 1) % IR_HIST;
		if (p->histCount < IR_HIST) ++p->histCount;
	}
	pthread_mutex_unlock(&p->lock);
	atomic_store(&p->led, on);
}

/* 時刻 t に、この相手の光は点いていたか（開発版では 2 本つないだときの赤外線は使わない） */
#ifndef MGBA_DEV
static bool irLedAt(struct IrPort* p, int64_t t) {
	bool on = false;
	pthread_mutex_lock(&p->lock);
	for (int i = 0; i < p->histCount; ++i) {
		int k = (p->histPos + IR_HIST - 1 - i) % IR_HIST;
		if (p->histT[k] <= t) { on = p->histOn[k]; break; }
	}
	pthread_mutex_unlock(&p->lock);
	return on;
}
#endif

/* フルチェンジャーの光（このゲームの時間 t で点いているか） */
static bool fcLightAt(struct GB* gb, int64_t t) {
	int id = atomic_load(&fcPending);
	if (!id) return false;
	if (!fcStart) {
		/* 読み始めたところから送る。Dan Docs の長さ（倍速のサイクル）：1 つ目の ON 74、ほかの ON 78、OFF 38 ＋ 20 × (数 − 2) */
		uint8_t b2 = (uint8_t) ~id;
		uint8_t b1 = (uint8_t) (0xFF - b2);
		int pulses[18];
		pulses[0] = 0x30; /* 長い最初の光（0x20 より長い） */
		for (int i = 0; i < 16; ++i) {
			int bit = i < 8 ? (b1 >> i) & 1 : (b2 >> (i - 8)) & 1;
			pulses[1 + i] = bit ? 0x1A : 0x0C;
		}
		pulses[17] = 0x10;
		int pos = 0;
		fcEdgeCount = 0;
		for (int i = 0; i < 18; ++i) {
			/* 1 つの光（ON＋OFF）の長さを数え（counter）に合わせる：OFF を短く固定し、残りを ON に */
			int offLen = 4;
			int onLen = pulses[i] - offLen;
			int onCycles = (i == 0 ? 74 : 78) + 20 * (onLen - 2);
			int offCycles = 38 + 20 * (offLen - 2);
			if (!gb->doubleSpeed) { onCycles *= 2; offCycles *= 2; } /* ふつうの速さでは 1 回のくり返しに 2 倍かかる */
			fcEdges[fcEdgeCount++] = pos;
			pos += onCycles;
			fcEdges[fcEdgeCount++] = pos;
			pos += offCycles;
		}
		fcStart = t;
	}
	int64_t d = t - fcStart;
	int idx = -1;
	for (int i = 0; i < fcEdgeCount; ++i) {
		if (d >= fcEdges[i]) idx = i;
	}
	if (idx >= fcEdgeCount - 1 && d > fcEdges[fcEdgeCount - 1] + 2000) {
		/* 送り終えた */
		atomic_store(&fcPending, 0);
		atomic_fetch_add(&fcSent, 1);
		fcStart = 0;
		return false;
	}
	return idx >= 0 && (idx & 1) == 0;
}

/* 相手（もう 1 本・フルチェンジャー）からの光が来ているか */
static bool irLightFor(struct GB* gb) {
	int me = irIndex(gb);
	int64_t t = irTime(gb);
	atomic_store(&irPorts[me].now, t);
	atomic_store(&irPorts[me].active, true);
	if (atomic_load(&fcPending)) return fcLightAt(gb, t);
#ifndef MGBA_DEV
	if (!irEnabled || !linkActive || linkIsGba) return false;
	int other = me ^ 1;
	struct IrPort* p = &irPorts[other];
	if (!p->gb) return false;
	/* 相手の時間が追いつくまで少し待つ（相手も赤外線を使っているときだけ。最大 3ms） */
	if (atomic_load(&p->active)) {
		int64_t deadline = nowNs() + 3000000;
		while (atomic_load(&p->now) < t && nowNs() < deadline && atomic_load(&running)) {
			struct timespec ts = { 0, 20000 };
			nanosleep(&ts, NULL);
		}
	}
	return irLedAt(p, t);
#else
	return false;
#endif
}

static void irAttach(struct GB* gb) {
	int me = irIndex(gb);
	if (irPorts[me].gb != gb) {
		irPorts[me].gb = gb;
		pthread_mutex_lock(&irPorts[me].lock);
		irPorts[me].histCount = 0;
		irPorts[me].histPos = 0;
		pthread_mutex_unlock(&irPorts[me].lock);
		atomic_store(&irPorts[me].now, 0);
		atomic_store(&irPorts[me].active, false);
	}
}

/* GBC の RP（0xFF56）：書く（ビット 0 = 光を出す） */
void mgbaAndroidIrWrite(struct GB* gb, uint8_t value);
void mgbaAndroidIrWrite(struct GB* gb, uint8_t value) {
	irAttach(gb);
	int me = irIndex(gb);
	int64_t t = irTime(gb);
	atomic_store(&irPorts[me].now, t);
	irRecord(&irPorts[me], t, value & 1);
	if (value & 1) atomic_store(&irPorts[me].active, true);
	gb->memory.io[GB_REG_RP] = value & 0xC1;
}

/* GBC の RP：読む（ビット 1 = 0 なら光が来ている。ビット 6・7 が 1 のときだけ読める） */
uint8_t mgbaAndroidIrRead(struct GB* gb);
uint8_t mgbaAndroidIrRead(struct GB* gb) {
	irAttach(gb);
	uint8_t v = gb->memory.io[GB_REG_RP] & 0xC1;
	v |= 0x3C;
	bool light = false;
	if ((v & 0xC0) == 0xC0) {
		atomic_fetch_add(&irReads, 1);
		light = irLightFor(gb);
		if (light) atomic_fetch_add(&irLightSeen, 1);
	}
	return v | (light ? 0 : 2);
}

/* HuC1・HuC3 の赤外線（カートリッジの光）：読むと 0xC1 = 光が来ている、0xC0 = 来ていない */
uint8_t mgbaAndroidIrCartRead(struct GB* gb);
uint8_t mgbaAndroidIrCartRead(struct GB* gb) {
	irAttach(gb);
	atomic_fetch_add(&irReads, 1);
	bool light = irLightFor(gb);
	if (light) atomic_fetch_add(&irLightSeen, 1);
	return light ? 0xC1 : 0xC0;
}

void mgbaAndroidIrCartWrite(struct GB* gb, uint8_t value);
void mgbaAndroidIrCartWrite(struct GB* gb, uint8_t value) {
	irAttach(gb);
	int me = irIndex(gb);
	int64_t t = irTime(gb);
	atomic_store(&irPorts[me].now, t);
	irRecord(&irPorts[me], t, value & 1);
	atomic_store(&irPorts[me].active, true);
}

static void irReset(void) {
	for (int i = 0; i < 2; ++i) {
		irPorts[i].gb = NULL;
		irPorts[i].histCount = 0;
		irPorts[i].histPos = 0;
		atomic_store(&irPorts[i].now, 0);
		atomic_store(&irPorts[i].active, false);
	}
	atomic_store(&fcPending, 0);
	fcStart = 0;
	irEnabled = true;
}

#endif
