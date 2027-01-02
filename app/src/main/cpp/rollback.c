/*
 * ロールバック通信（1 本のゲームを、離れた 2〜4 人で一緒に遊ぶ・観戦する）
 *
 *   通信ケーブルを使わないゲームでも、みんなが同じゲームを同じように動かし、
 *   ボタンだけを送り合う。全員のボタンを合わせて 1 つのゲームに入れる
 *   （どのボタンを誰が受け持つかは選べる。全員を全部にすると「みんなで 1 つのコントローラー」）。
 *
 *   相手のボタンが届くまで待つと遅くなるので、届いていない間は「前と同じ」と予想して進め、
 *   予想が外れていたら、保存しておいた状態に戻って正しいボタンで計算し直す（ロールバック）。
 *
 *   ・部屋を作った人（1P）が真ん中になる。2P〜4P のボタンは 1P を通して、ほかの全員に配られる。
 *   ・はじめに 1P がゲームの状態（セーブデータ・時計を含む）を TCP で送る。
 *     入った側のセーブデータは上書きしない（メモリーの中だけで使う）。
 *   ・ボタンは毎フレーム UDP で送る（まだ届いたと言われていない分をまとめて送るので、なくなっても平気）。
 *   ・ときどき状態の CRC を比べ、ずれていたら 1P の状態に合わせ直す。
 *   ・観戦する人は、確定したボタンだけを TCP で受け取って動かす（1P は観戦の人を待たない）。
 *     遊んでいる途中からでも入れる。
 *   ・遊んでいる人が抜けたら、その人のボタンは「何も押していない」として続ける。
 *
 * mgba_jni.c から #include される（net.c のあと）。
 */
#ifndef ROLLBACK_C_INCLUDED
#define ROLLBACK_C_INCLUDED

#include <zlib.h>

#define RB_RING 32        /* 保存しておく状態の数（戻れるのは RB_RING - 2 フレームまで） */
#define RB_INPUTS 256     /* ボタンの記録（2 のべき乗） */
#define RB_PACKET_MAX 32  /* 1 回の UDP で 1 人ぶん送るボタンの数 */
#define RB_PORT_DEFAULT 7778
#define RB_MAXP 4         /* 遊ぶ人の数の上限 */
#define RB_MAXC 8         /* 1P につながる人（観戦を含む）の上限 */
#define RB_UDP_HDR 36
#define RB_UDP_MAX (RB_UDP_HDR + RB_MAXP * (6 + RB_PACKET_MAX * 2))
#define RB_VERSION 3
#define RB_HDR 28           /* 状態の前につける情報の長さ */
#define RB_SPECTATOR 0xFF

static bool rbActive = false;
static int rbRole = 0;                /* 0 = 部屋を作る（1P）、1 = 入る、2 = 観戦する */
static char rbAddr[128];
static int rbPort = RB_PORT_DEFAULT;
static int rbDelay = 1;               /* 入力の遅れ（フレーム）。大きいほど巻き戻しが減る */
static int rbMaxRollback = 10;        /* これより先には進まず相手を待つ */
static int rbPlayers = 2;             /* 1P：何人で遊ぶか（そろったら始める） */
static uint16_t rbMask[RB_MAXP] = { 0x3FF, 0x3FF, 0x3FF, 0x3FF }; /* それぞれが受け持つボタン */
static int rbNumP = 2;                /* 今の遊びの人数 */
static int rbMe = 0;                  /* 自分は何人目か（0 = 1P）。観戦は -1 */
static uint32_t rbToken = 0;          /* 1P からもらった合言葉（UDP で自分だと示す） */

static pthread_t rbThread;
static bool rbThreadStarted = false;
static atomic_bool rbRunning = false;
static pthread_mutex_t rbLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t rbTcpSendLock = PTHREAD_MUTEX_INITIALIZER;
static int rbListenFd = -1, rbTcpFd = -1, rbUdpFd = -1;
static int rbCellFd = -1;            /* 第28弾：入る人がモバイル回線からも送るソケット */
static long long rbCellBound = 0;
static NetAddr rbHostUdpAddr;
static bool rbHostUdpAddrOk = false;
static atomic_bool rbDisconnected = false;

/* 1P：つながっている人 */
struct RbClient {
	int fd;              /* TCP（-1 = 空き） */
	NetAddr udp;         /* UDP の送り先（最初の送信で分かる） */
	bool udpKnown;
	uint32_t token;
	int player;          /* 1〜3 = 遊ぶ人、-1 = 観戦 */
	bool ready;          /* 同じゲームだと分かった */
	bool started;        /* はじめの状態を送った */
	bool wantResync;
	uint32_t ack[RB_MAXP];  /* この人は、それぞれのボタンをここより前まで持っている */
	uint32_t echoUs;
	int64_t echoAt;
	int pingUs;
	uint32_t specNext;   /* 観戦：次に送るフレーム */
	bool wantJoin;       /* 観戦：空いた席に入りたい */
	NetAddr mesh;        /* 第31弾：この人の「直接送り合う」ソケットの住所（H で分かる） */
	bool meshKnown;
};
/* 第31弾：3〜4 人のとき、入る人どうしもボタンを直接送り合う（1P を経由しない）。1P の中継もそのまま続ける */
static atomic_bool rbMeshWanted = true;   /* 設定 */
static atomic_bool rbSgbMulti = true;     /* 設定：SGB の 2〜4 人プレイ（第31弾） */
static atomic_bool rbResimSkipDraw = true;/* 設定：やり直し中は絵を描かない（第31弾） */
static atomic_bool rbStallSmooth = true;  /* 設定：待つときに無音を入れない（第31弾） */
static bool rbMeshDirty = false;          /* 1P：住所の一覧を配り直す */
static int rbMeshFd = -1;                 /* 入る人：直接送り合うソケット */
static NetAddr rbMeshPeer[RB_MAXP];       /* 入る人：ほかの人の住所 */
static bool rbMeshPeerOk[RB_MAXP];
static int64_t rbMeshHelloAt = 0;
static atomic_uint rbMeshRecv = 0;
static struct RbClient rbCli[RB_MAXC];
static atomic_bool rbHostStarted = false;  /* 1P：始めた（このあと入る人は観戦になる） */
static bool rbGone[RB_MAXP];               /* 1P：抜けた人（ボタンは何も押していないことにする） */
static uint32_t rbGoneFrom[RB_MAXP];       /* 1P：抜けた人の本当のボタンは、このフレームの前まで */

/* フレームを動かすスレッドだけが使う */
static bool rbSynced = false;
static uint32_t rbFrame = 0;              /* 次に動かすフレーム */
static uint32_t rbConfirmed = 0;          /* これより前のフレームは全員のボタンが確定 */
static uint16_t rbUsed[RB_MAXP][RB_INPUTS]; /* 実際に使ったボタン（予想を含む） */
static void* rbStates[RB_RING];
static uint32_t rbStateFrame[RB_RING];
static size_t rbStateSize = 0;
static pthread_cond_t rbArrive = PTHREAD_COND_INITIALIZER; /* 第29弾：相手のボタンが届いたら知らせる */
static atomic_bool rbTimeSync = true;      /* 設定：GGPO 式の時間合わせ（第29弾） */
static double rbAdvAvg = 0;                /* 相手より進んでいるフレーム数（ならした値） */
static uint32_t rbLastCrcFrame = 0;
static int rbPaceToggle = 0;

/* 両方のスレッドが使う（rbLock） */
static uint16_t rbIn[RB_MAXP][RB_INPUTS];  /* 全員のボタン（自分の分も） */
static uint32_t rbNext[RB_MAXP];           /* ここより前のボタンはそろっている */
static uint32_t rbPeerAck = 0;             /* 入る人：1P は自分のボタンをここより前まで受け取った */
static uint32_t rbEchoUs = 0;              /* 入る人：1P が最後に送ってきた時刻 */
static int64_t rbEchoAt = 0;
static atomic_int rbPingUs = 0;
static void* rbIncoming = NULL;            /* 入る人：届いた状態（まだ使っていない） */
static size_t rbIncomingSize = 0;
static uint32_t rbIncomingFrame = 0;
static uint32_t rbIncomingRtc[2];
static int rbIncomingKind = 0;          /* 0 = 合わせ直し、1 = はじめ、2 = 観戦から遊ぶ人へ、3 = 通信ケーブル（2 本ぶん） */
static uint32_t rbIncomingExtra = 0;    /* 観戦から入るとき：自分のボタンを記録し始めるフレーム */
static uint32_t rbHostCrcFrame[8], rbHostCrc[8]; /* 入る人：1P から届いた CRC */
static unsigned rbHostCrcPos = 0;
static atomic_bool rbAcceptInputs = false;      /* 始めるまでは相手のボタンを受け取らない */
static bool rbSpectFeed = false;                /* 観戦：1P からのボタンを記録してよい */

/* 数える */
static atomic_uint rbRollbacks = 0, rbRolledFrames = 0, rbStalls = 0, rbDesyncs = 0, rbMaxRolled = 0;
static atomic_int rbConnected = 0;  /* 1P：つながっている人の数（観戦を含む） */
static int rbSaveStride = 2;        /* 状態を何フレームごとに保存するか（間引くと軽い。1P が決めて配る） */
static bool rbDelayAuto = true;     /* 入力の遅れを往復時間から自動で決める */
static atomic_int rbJitterUs = 0;   /* 往復時間の揺れ */
static int rbDelayLowCount = 0;
static void* rbGuestBlob = NULL;    /* 1P：通信ケーブルのとき、2P から届いた 2P のゲームの状態 */
static size_t rbGuestBlobSize = 0;
static atomic_bool rbJoinRefused = false;
static int rbPendingMe = -1;        /* 観戦：もらった席（状態が届いたら切り替える） */

#include "rblink.c"

/* 状態の保存・読み込み（通信ケーブルのときは 2 本ぶん） */
static size_t rbCoreStateSize(void) { return rbLink ? rbLinkStateSize() : core->stateSize(core); }
static bool rbCoreSave(void* b) { return rbLink ? rbLinkSave(b) : core->saveState(core, b); }
static bool rbCoreLoad(const void* b) { return rbLink ? rbLinkLoad(b) : core->loadState(core, b); }

/* 状態を保存したら、状態に入らない「音の途中の値」を、読み込んだときと同じにしておく
 * （mGBA の GB はノイズの音を平均するための途中の値を状態に入れず、読み込むと 0 にする。
 *   保存した所でも 0 にしておかないと、巻き戻して計算し直したときと結果が変わり、2 台でずれる） */
static void rbGbAudioNormalize(struct mCore* c) {
	if (!c || c->platform(c) != mPLATFORM_GB) return;
	struct GB* gb = c->board;
	gb->audio.ch4.nSamples = 0;
	gb->audio.ch4.samples = 0;
}
static void rbAfterSave(void) {
	if (rbLink) {
		rbGbAudioNormalize(rbP[0]);
		rbGbAudioNormalize(rbP[1]);
	} else {
		rbGbAudioNormalize(core);
	}
}

/* ---------- 小物 ---------- */
/* 送信の詰まり対策：TCP の相手が受信を止めると送信バッファが満ち、ブロッキング
 * send のままでは rbTcpSendLock を握ったまま無期限に止まり、他の全クライアントへの
 * 送信と accept まで止まる。受信側（rbRecvAll）と同じ流儀で、poll で送信可能を
 * 待ってから send し、進みが RB_SEND_STALL_MS の間まったく無ければ失敗として抜ける。
 * send 自体にも MSG_DONTWAIT を付ける：poll で送信可能を見た後でも、大きな
 * ブロッキング send は全量がバッファに入るまで戻らないことがあるため（受信側の
 * recv と違い、部分送信で戻る保証が無い）。fd 自体はブロッキングのまま変えない。
 * 少しずつでも送れている間は待ち続けるので、正規の相手の挙動は変わらない
 * （ただし下記の 1 通全体の期限が上限になる）。 */
#define RB_SEND_STALL_MS 10000

/* 1 通全体の期限：進み基準のストール判定だけだと、相手がストール上限未満の
 * 間隔で少しずつ読み続ければ進み判定が延び続け、rbTcpSendLock を握ったまま
 * 大きな転送が実質無期限になる。受信側（RB_RECV_TOTAL_MS 120000）と対称に、
 * 送信も 1 通（ヘッダ＋本体）全体に同じ 120 秒の上限を置く。期限は
 * rbTcpSendTo が 1 つ作り、ヘッダと本体の rbSendAll で共有する（受信側が
 * rbRecvMessage の期限をヘッダと本体で共有する形と同じ）。期限切れは送信
 * 失敗となり、呼び出し側の既存処理でその接続は切断される。 */
#define RB_SEND_TOTAL_MS 120000

static bool rbSendAll(int fd, const void* data, size_t len, int64_t deadlineNs) {
	const uint8_t* p = data;
	int64_t lastProgress = nowNs();
	while (len) {
		int64_t leftMs = RB_SEND_STALL_MS - (nowNs() - lastProgress) / 1000000;
		int64_t totalLeftMs = (deadlineNs - nowNs()) / 1000000;
		if (totalLeftMs < leftMs) leftMs = totalLeftMs;
		if (leftMs <= 0) return false;
		struct pollfd pf = { .fd = fd, .events = POLLOUT };
		int r = poll(&pf, 1, (int) leftMs);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) return false;
		ssize_t n = send(fd, p, len, MSG_NOSIGNAL | MSG_DONTWAIT);
		if (n <= 0) {
			if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
			return false;
		}
		p += n;
		len -= (size_t) n;
		lastProgress = nowNs();
	}
	return true;
}

/* 受信の止まり対策：相手が一部だけ送って無言で接続を保つと、ブロッキング recv の
 * ままではこのスレッドが無期限に止まる。SO_RCVTIMEO の前例はコードベース内に無いため、
 * 既存の流儀（poll で可読を待ってから recv）に合わせ、進みが RB_RECV_STALL_MS の間
 * まったく無い場合だけ切断扱いにする。少しずつでも届いている間は待ち続けるので、
 * 大きな状態転送や遅い回線の正規の相手の挙動は変わらない。 */
#define RB_RECV_STALL_MS 10000

/* 1 通全体の期限：進み基準のストール判定だけだと、相手がストール上限未満の間隔で
 * 1 バイトずつ送り続ければ宣言長 64MiB でも実質無期限に rbMain ループを占有できる。
 * そのため 1 通（ヘッダ＋本体）全体にも上限を置く。RB_RECV_TOTAL_MS はストール上限の
 * 12 倍で、正規の状態転送（セーブステート実体は数 MiB 以下）が遅い回線でも収まる
 * 余裕を持たせた値。期限切れは受信失敗となり、呼び出し側の既存処理でその接続は
 * 切断される（rbMain の rbDropClient、入る側も接続を閉じる）。 */
#define RB_RECV_TOTAL_MS 120000

static bool rbRecvAll(int fd, void* data, size_t len, int64_t deadlineNs) {
	uint8_t* p = data;
	int64_t lastProgress = nowNs();
	while (len) {
		int64_t leftMs = RB_RECV_STALL_MS - (nowNs() - lastProgress) / 1000000;
		int64_t totalLeftMs = (deadlineNs - nowNs()) / 1000000;
		if (totalLeftMs < leftMs) leftMs = totalLeftMs;
		if (leftMs <= 0) return false;
		struct pollfd pf = { .fd = fd, .events = POLLIN };
		int r = poll(&pf, 1, (int) leftMs);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) return false;
		ssize_t n = recv(fd, p, len, 0);
		if (n <= 0) {
			if (n < 0 && errno == EINTR) continue;
			return false;
		}
		p += n;
		len -= (size_t) n;
		lastProgress = nowNs();
	}
	return true;
}

/* TCP で送る。ci = -1 は 1P へ（入る人・観戦）、0 以上は 1P からその人へ */
static bool rbTcpSendTo(int ci, uint8_t type, const void* a, size_t alen, const void* b, size_t blen) {
	uint8_t h[5] = { type, (uint8_t) (alen + blen), (uint8_t) ((alen + blen) >> 8), (uint8_t) ((alen + blen) >> 16), (uint8_t) ((alen + blen) >> 24) };
	pthread_mutex_lock(&rbTcpSendLock);
	int fd = ci < 0 ? rbTcpFd : rbCli[ci].fd;
	int64_t deadlineNs = nowNs() + (int64_t) RB_SEND_TOTAL_MS * 1000000LL;
	bool ok = fd >= 0 && rbSendAll(fd, h, sizeof(h), deadlineNs) && (!alen || rbSendAll(fd, a, alen, deadlineNs)) && (!blen || rbSendAll(fd, b, blen, deadlineNs));
	pthread_mutex_unlock(&rbTcpSendLock);
	return ok;
}

static void rbPut32(uint8_t* p, uint32_t v) { p[0] = (uint8_t) v; p[1] = (uint8_t) (v >> 8); p[2] = (uint8_t) (v >> 16); p[3] = (uint8_t) (v >> 24); }
static uint32_t rbGet32(const uint8_t* p) { return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24); }

static uint32_t rbRomCrc(void) {
	uint32_t crc = 0;
	core->checksum(core, &crc, mCHECKSUM_CRC32);
	return crc ^ ((uint32_t) core->platform(core) << 28);
}

static uint32_t rbMakeToken(void) {
	uint32_t t = (uint32_t) nowNs() ^ ((uint32_t) rand() << 8) ^ (uint32_t) (uintptr_t) &t;
	return t ? t : 1;
}

/* ---------- UDP：ボタンを送る ----------
 * ['U'][人の数][送った人（0xFF = 1P 以外の観戦）][予備][合言葉 4][時刻 4][相手の時刻 4][その経過 4]
 * [持っているボタン × 4 人 各 4]
 * 人ごとに：[何人目][数][最後のフレーム 4][ボタン × 数]
 */
static size_t rbPutSection(uint8_t* p, int player, uint32_t last, uint32_t first) {
	if (last + 1 < first) first = last + 1;
	uint32_t count = last + 1 - first;
	if (count > RB_PACKET_MAX) count = RB_PACKET_MAX;
	p[0] = (uint8_t) player;
	p[1] = (uint8_t) count;
	rbPut32(p + 2, last);
	for (uint32_t i = 0; i < count; ++i) {
		uint16_t k = rbIn[player][(last - count + 1 + i) & (RB_INPUTS - 1)];
		p[6 + i * 2] = (uint8_t) k;
		p[7 + i * 2] = (uint8_t) (k >> 8);
	}
	return 6 + count * 2;
}

static void rbPutHeader(uint8_t* b, uint32_t token, uint32_t echo, int64_t echoAt) {
	b[0] = 'U';
	b[1] = 0;
	b[2] = rbMe >= 0 ? (uint8_t) rbMe : RB_SPECTATOR;
	b[3] = 0;
	rbPut32(b + 4, token);
	rbPut32(b + 8, (uint32_t) (nowNs() / 1000));
	rbPut32(b + 12, echo);
	rbPut32(b + 16, echoAt ? (uint32_t) ((nowNs() - echoAt) / 1000) : 0xFFFFFFFFu);
	for (int p = 0; p < RB_MAXP; ++p) rbPut32(b + 20 + p * 4, rbNext[p]);
}

static void rbMeshSendLocked(void);
/* 入る人：自分のボタンを 1P に送る（rbLock を持っていないこと） */
static void rbGuestSend(void) {
	if (rbUdpFd < 0 || !rbToken) return;
	uint8_t b[RB_UDP_MAX];
	pthread_mutex_lock(&rbLock);
	rbPutHeader(b, rbToken, rbEchoUs, rbEchoAt);
	size_t n = RB_UDP_HDR;
	if (rbMe > 0 && rbNext[rbMe] > 0 && atomic_load(&rbAcceptInputs)) {
		uint32_t last = rbNext[rbMe] - 1;
		uint32_t first = last + 1 >= RB_PACKET_MAX ? last + 1 - RB_PACKET_MAX : 0;
		if (rbPeerAck > first) first = rbPeerAck;
		n += rbPutSection(b + n, rbMe, last, first);
		b[1] = 1;
	}
	rbMeshSendLocked(); /* 第31弾：ほかの入る人へも直接 */
	pthread_mutex_unlock(&rbLock);
	send(rbUdpFd, b, n, MSG_NOSIGNAL);
	if (rbCellFd >= 0) (void) send(rbCellFd, b, n, MSG_NOSIGNAL);
}

/* 入る人：Wi-Fi とモバイル回線の両方から送る準備（設定が入っていて、モバイル回線があるとき） */
static void rbCellUpdate(void) {
	long long h = atomic_load(&netCellHandle);
	if (rbRole != 1 || rbUdpFd < 0 || !rbHostUdpAddrOk || !atomic_load(&netDualPath) || !h) {
		if (rbCellFd >= 0) close(rbCellFd);
		rbCellFd = -1;
		rbCellBound = 0;
		return;
	}
	if (rbCellFd >= 0 && rbCellBound == h) return;
	if (rbCellFd >= 0) close(rbCellFd);
	rbCellFd = netCellSocket(rbHostUdpAddr.ss_family, h);
	rbCellBound = rbCellFd >= 0 ? h : 0;
	if (rbCellFd >= 0) {
		connect(rbCellFd, (struct sockaddr*) &rbHostUdpAddr, netAddrLen(&rbHostUdpAddr));
		LOGI("ロールバック通信：Wi-Fi とモバイル回線の両方から送ります");
	}
}

/* 1P：その人に、本人以外の全員のボタンを送る（rbLock を持っていること） */
static void rbHostSendToLocked(int ci) {
	struct RbClient* c = &rbCli[ci];
	if (c->fd < 0 || !c->udpKnown || c->player <= 0 || rbUdpFd < 0) return;
	uint8_t b[RB_UDP_MAX];
	rbPutHeader(b, c->token, c->echoUs, c->echoAt);
	size_t n = RB_UDP_HDR;
	int sections = 0;
	if (atomic_load(&rbAcceptInputs)) {
		for (int p = 0; p < rbNumP; ++p) {
			if (p == c->player || !rbNext[p]) continue;
			uint32_t last = rbNext[p] - 1;
			uint32_t first = last + 1 >= RB_PACKET_MAX ? last + 1 - RB_PACKET_MAX : 0;
			if (c->ack[p] > first) first = c->ack[p];
			if (first > last) continue;
			n += rbPutSection(b + n, p, last, first);
			++sections;
		}
	}
	b[1] = (uint8_t) sections;
	sendto(rbUdpFd, b, n, 0, (struct sockaddr*) &c->udp, netAddrLen(&c->udp));
}

static void rbHostSendAll(int except) {
	pthread_mutex_lock(&rbLock);
	for (int i = 0; i < RB_MAXC; ++i) {
		if (i != except && rbCli[i].started) rbHostSendToLocked(i);
	}
	pthread_mutex_unlock(&rbLock);
}

static void rbMeasurePing(uint32_t echo, uint32_t age, int* store) {
	if (age == 0xFFFFFFFFu || !echo) return;
	uint32_t rtt = (uint32_t) (nowNs() / 1000) - echo - age;
	if (rtt >= 5000000u) return;
	*store = *store ? (*store * 7 + (int) rtt) / 8 : (int) rtt;
}

/* 届いたボタンを記録する（rbLock を持っていること）。そろっている所の続きだけ使う */
static bool rbTakeSection(const uint8_t* s, size_t avail, size_t* used) {
	if (avail < 6) return false;
	int p = s[0];
	uint32_t count = s[1];
	if (count > RB_PACKET_MAX || avail < 6 + count * 2) return false;
	*used = 6 + count * 2;
	if (p >= RB_MAXP || !count) return true;
	uint32_t last = rbGet32(s + 2);
	uint32_t first = last + 1 - count;
	if (first <= rbNext[p] && last + 1 > rbNext[p] && last + 1 - rbNext[p] < RB_INPUTS / 2) {
		for (uint32_t f = rbNext[p]; f <= last; ++f) {
			uint32_t i = f - first;
			rbIn[p][f & (RB_INPUTS - 1)] = (uint16_t) (s[6 + i * 2] | (s[7 + i * 2] << 8));
		}
		rbNext[p] = last + 1;
		pthread_cond_broadcast(&rbArrive); /* 第29弾：待っているエミュのスレッドをすぐ起こす */
	}
	return true;
}

/* 入る人：1P から届いた */
static void rbGuestUdpReceived(const uint8_t* b, size_t n) {
	if (n < RB_UDP_HDR || b[0] != 'U') return;
	int sections = b[1];
	pthread_mutex_lock(&rbLock);
	if (rbMe >= 0) {
		uint32_t ack = rbGet32(b + 20 + rbMe * 4);
		if (ack > rbPeerAck) rbPeerAck = ack;
	}
	size_t off = RB_UDP_HDR;
	for (int i = 0; i < sections && off + 6 <= n; ++i) {
		size_t used = 6 + (size_t) b[off + 1] * 2;
		/* 自分の分・始まる前の分は使わない */
		if (b[off] != rbMe && atomic_load(&rbAcceptInputs) && !rbTakeSection(b + off, n - off, &used)) break;
		off += used;
	}
	rbEchoUs = rbGet32(b + 8);
	rbEchoAt = nowNs();
	int ping = atomic_load(&rbPingUs);
	int before = ping;
	rbMeasurePing(rbGet32(b + 12), rbGet32(b + 16), &ping);
	atomic_store(&rbPingUs, ping);
	if (before && ping != before) {
		int j = atomic_load(&rbJitterUs);
		int d = abs(ping - before) * 8; /* なめらかにした値の変化から、揺れの大きさを見積もる */
		atomic_store(&rbJitterUs, j ? (j * 7 + d) / 8 : d);
	}
	pthread_mutex_unlock(&rbLock);
}

/* 1P：入った人から届いた */
static void rbHostUdpReceived(const uint8_t* b, size_t n, const NetAddr* from) {
	if (n >= 8 && b[0] == 'H') {
		/* 第31弾：入る人の「直接送り合う」ソケットの住所を覚える [H][予備 3][合言葉 4] */
		uint32_t token = rbGet32(b + 4);
		pthread_mutex_lock(&rbLock);
		for (int i = 0; i < RB_MAXC; ++i) {
			struct RbClient* c = &rbCli[i];
			if (c->fd >= 0 && c->token == token && c->player > 0 && (!c->meshKnown || !netAddrEq(&c->mesh, from))) {
				c->mesh = *from;
				c->meshKnown = true;
				rbMeshDirty = true;
			}
		}
		pthread_mutex_unlock(&rbLock);
		return;
	}
	if (n < RB_UDP_HDR || b[0] != 'U') return;
	uint32_t token = rbGet32(b + 4);
	bool fresh = false;
	int who = -1;
	pthread_mutex_lock(&rbLock);
	for (int i = 0; i < RB_MAXC; ++i) {
		if (rbCli[i].fd >= 0 && rbCli[i].token == token) { who = i; break; }
	}
	if (who >= 0) {
		struct RbClient* c = &rbCli[who];
		if (!c->udpKnown || !netAddrEq(&c->udp, from)) {
			c->udp = *from;
			c->udpKnown = true;
		}
		for (int p = 0; p < RB_MAXP; ++p) {
			uint32_t a = rbGet32(b + 20 + p * 4);
			if (a > c->ack[p]) c->ack[p] = a;
		}
		if (b[1] >= 1 && c->player > 0 && n >= RB_UDP_HDR + 6 && b[RB_UDP_HDR] == c->player && atomic_load(&rbAcceptInputs) && !rbGone[c->player]) {
			uint32_t before = rbNext[c->player];
			size_t used;
			rbTakeSection(b + RB_UDP_HDR, n - RB_UDP_HDR, &used);
			fresh = rbNext[c->player] != before;
		}
		c->echoUs = rbGet32(b + 8);
		c->echoAt = nowNs();
		int before = c->pingUs;
		rbMeasurePing(rbGet32(b + 12), rbGet32(b + 16), &c->pingUs);
		if (before && c->pingUs != before) {
			int j = atomic_load(&rbJitterUs);
			int d = abs(c->pingUs - before) * 8;
			atomic_store(&rbJitterUs, j ? (j * 7 + d) / 8 : d);
		}
		int worst = 0;
		for (int i = 0; i < RB_MAXC; ++i) {
			if (rbCli[i].fd >= 0 && rbCli[i].player > 0 && rbCli[i].pingUs > worst) worst = rbCli[i].pingUs;
		}
		atomic_store(&rbPingUs, worst);
	}
	pthread_mutex_unlock(&rbLock);
	/* 新しいボタンは、すぐにほかの人へ配る（1P のフレームを待たない） */
	if (fresh && rbNumP > 2) rbHostSendAll(who);
}

/* 第31弾：1P：入る人の「直接送り合う」住所の一覧を全員に配る [人数 1]（[何人目 1][住所の長さ 1][住所]）× 人数 */
static void rbHostSendMesh(void) {
	uint8_t list[1 + RB_MAXP * (2 + sizeof(NetAddr))];
	size_t n = 1;
	int count = 0;
	int targets[RB_MAXC];
	int nt = 0;
	pthread_mutex_lock(&rbLock);
	if (!rbMeshDirty) {
		pthread_mutex_unlock(&rbLock);
		return;
	}
	rbMeshDirty = false;
	for (int i = 0; i < RB_MAXC; ++i) {
		struct RbClient* c = &rbCli[i];
		if (c->fd < 0 || c->player <= 0) continue;
		targets[nt++] = i;
		if (!c->meshKnown || count >= RB_MAXP) continue;
		socklen_t al = netAddrLen(&c->mesh);
		list[n++] = (uint8_t) c->player;
		list[n++] = (uint8_t) al;
		memcpy(list + n, &c->mesh, al);
		n += al;
		++count;
	}
	pthread_mutex_unlock(&rbLock);
	list[0] = (uint8_t) count;
	if (count < 2) return; /* 2 人以上いないと送り合う相手がいない */
	for (int i = 0; i < nt; ++i) rbTcpSendTo(targets[i], 'A', list, n, NULL, 0);
}

/* 第31弾：入る人：自分のボタンを、ほかの入る人へ直接送る（rbLock を持っていること） */
static void rbMeshSendLocked(void) {
	if (rbMeshFd < 0 || rbMe <= 0 || !rbNext[rbMe] || !atomic_load(&rbAcceptInputs)) return;
	uint8_t b[RB_UDP_MAX];
	b[0] = 'M';
	b[1] = 1;
	b[2] = (uint8_t) rbMe;
	b[3] = 0;
	rbPut32(b + 4, rbToken);
	size_t n = 8;
	uint32_t last = rbNext[rbMe] - 1;
	uint32_t first = last + 1 >= RB_PACKET_MAX ? last + 1 - RB_PACKET_MAX : 0;
	n += rbPutSection(b + n, rbMe, last, first);
	for (int p = 1; p < RB_MAXP; ++p) {
		if (p == rbMe || !rbMeshPeerOk[p]) continue;
		(void) sendto(rbMeshFd, b, n, 0, (struct sockaddr*) &rbMeshPeer[p], netAddrLen(&rbMeshPeer[p]));
	}
}

/* 第31弾：入る人：ほかの入る人から直接届いた */
static void rbMeshReceived(const uint8_t* b, size_t n) {
	if (n < 8 + 6 || b[0] != 'M') return;
	int who = b[2];
	pthread_mutex_lock(&rbLock);
	if (who > 0 && who < RB_MAXP && who != rbMe && b[8] == who && atomic_load(&rbAcceptInputs)) {
		size_t used;
		rbTakeSection(b + 8, n - 8, &used);
		if (atomic_fetch_add(&rbMeshRecv, 1) == 0) LOGI("ロールバック通信：ほかの入る人（%dP）から直接届きました", who + 1);
	}
	pthread_mutex_unlock(&rbLock);
}

/* 第31弾：入る人：直接送り合うソケットを用意し、1P にその住所を知らせる（1 秒ごと） */
static void rbMeshUpdate(void) {
	if (rbRole != 1 || !atomic_load(&rbMeshWanted) || rbNumP <= 2 || !rbHostUdpAddrOk || !rbToken) return;
	if (rbMeshFd < 0) {
		rbMeshFd = socket(rbHostUdpAddr.ss_family, SOCK_DGRAM, 0);
		if (rbMeshFd < 0) return;
		netTune(rbMeshFd);
	}
	int64_t now = nowNs();
	if (now - rbMeshHelloAt < 1000000000LL) return;
	rbMeshHelloAt = now;
	uint8_t h[8] = { 'H', 0, 0, 0 };
	rbPut32(h + 4, rbToken);
	sendto(rbMeshFd, h, sizeof(h), 0, (struct sockaddr*) &rbHostUdpAddr, netAddrLen(&rbHostUdpAddr));
	/* 相手の NAT に穴をあけておく（届かなくてもよい） */
	pthread_mutex_lock(&rbLock);
	rbMeshSendLocked();
	pthread_mutex_unlock(&rbLock);
}

/* ---------- つなぐ・受け取る（専用のスレッド） ---------- */
static void rbCloseTcp(void) {
	pthread_mutex_lock(&rbTcpSendLock);
	if (rbTcpFd >= 0) {
		close(rbTcpFd);
		rbTcpFd = -1;
	}
	pthread_mutex_unlock(&rbTcpSendLock);
}

/* 1P：その人との接続を切る */
static void rbDropClient(int ci, const char* why) {
	pthread_mutex_lock(&rbTcpSendLock);
	pthread_mutex_lock(&rbLock);
	struct RbClient* c = &rbCli[ci];
	if (c->fd >= 0) {
		close(c->fd);
		if (c->player > 0 && c->started) {
			rbGone[c->player] = true;
			rbGoneFrom[c->player] = rbNext[c->player];
			LOGI("ロールバック通信：%dP が抜けました（%s）。何も押していないことにして続けます", c->player + 1, why);
		} else {
			LOGI("ロールバック通信：%s が抜けました（%s）", c->player > 0 ? "入る人" : "観戦の人", why);
		}
		atomic_fetch_sub(&rbConnected, 1);
	}
	memset(c, 0, sizeof(*c));
	c->fd = -1;
	pthread_mutex_unlock(&rbLock);
	pthread_mutex_unlock(&rbTcpSendLock);
}

/* 1P：空いている「何人目」を探す（なければ観戦） */
static int rbFreePlayer(bool wantSpectate) {
	if (wantSpectate || atomic_load(&rbHostStarted)) return -1;
	for (int p = 1; p < rbPlayers && p < RB_MAXP; ++p) {
		bool used = false;
		for (int i = 0; i < RB_MAXC; ++i) {
			if (rbCli[i].fd >= 0 && rbCli[i].player == p) used = true;
		}
		if (!used) return p;
	}
	return -1;
}

static void rbHostTcpMessage(int ci, uint8_t type, uint8_t* data, uint32_t len) {
	struct RbClient* c = &rbCli[ci];
	switch (type) {
	case 'R': /* 入る人 → 1P：あいさつ [ゲームの CRC][版][観戦したい] */
		if (len >= 8) {
			uint32_t theirs = rbGet32(data);
			uint32_t ver = rbGet32(data + 4);
			bool spect = len >= 9 && data[8];
			bool link = len >= 14 && data[9];
			if (rbLink) {
				/* 通信ケーブル：相手の「自分のゲーム」がこちらの 2P のゲーム、相手の「相手のゲーム」がこちらのゲーム */
				uint32_t theirLink = len >= 14 ? rbGet32(data + 10) : 0;
				bool okPair = link && !spect && ver == RB_VERSION && theirs == rbLinkCoreCrc() && theirLink == rbRomCrc() && !atomic_load(&rbHostStarted);
				if (!okPair) {
					LOGE("ロールバック通信：通信ケーブルのゲームの組み合わせが違います（1P と 2P のゲームを同じにしてください）");
					uint8_t r = 3;
					rbTcpSendTo(ci, 'X', &r, 1, NULL, 0);
					rbDropClient(ci, "組み合わせが違う");
					return;
				}
				pthread_mutex_lock(&rbLock);
				free(rbGuestBlob);
				rbGuestBlobSize = len - 14;
				rbGuestBlob = malloc(rbGuestBlobSize ? rbGuestBlobSize : 1);
				if (rbGuestBlob) memcpy(rbGuestBlob, data + 14, rbGuestBlobSize);
				pthread_mutex_unlock(&rbLock);
			} else if (link) {
				uint8_t r = 3;
				rbTcpSendTo(ci, 'X', &r, 1, NULL, 0);
				rbDropClient(ci, "通信ケーブルの部屋ではない");
				return;
			}
			if ((theirs != rbRomCrc() && !rbLink) || ver != RB_VERSION) {
				LOGE("ロールバック通信：相手のゲーム（またはアプリの版）が違います（同じ ROM を使ってください）");
				uint8_t r = 1;
				rbTcpSendTo(ci, 'X', &r, 1, NULL, 0);
				rbDropClient(ci, "ゲームが違う");
				return;
			}
			pthread_mutex_lock(&rbLock);
			int p = rbFreePlayer(spect);
			c->player = p;
			c->token = rbMakeToken();
			c->ready = true;
			uint8_t m[5];
			m[0] = p > 0 ? (uint8_t) p : RB_SPECTATOR;
			rbPut32(m + 1, c->token);
			pthread_mutex_unlock(&rbLock);
			rbTcpSendTo(ci, 'P', m, sizeof(m), NULL, 0);
			if (p > 0) {
				LOGI("ロールバック通信：%dP がつながりました", p + 1);
			} else {
				LOGI("ロールバック通信：観戦の人がつながりました");
			}
		}
		break;
	case 'D': /* 入る人 → 1P：ずれた */
		pthread_mutex_lock(&rbLock);
		c->wantResync = true;
		pthread_mutex_unlock(&rbLock);
		break;
	case 'J': /* 観戦 → 1P：空いた席に入りたい */
		pthread_mutex_lock(&rbLock);
		if (c->player < 0 && c->started) c->wantJoin = true;
		pthread_mutex_unlock(&rbLock);
		break;
	default:
		break;
	}
}

static void rbGuestTcpMessage(uint8_t type, uint8_t* data, uint32_t len) {
	switch (type) {
	case 'A': /* 第31弾：1P → 入る人：直接送り合う住所の一覧 */
		if (len >= 1) {
			pthread_mutex_lock(&rbLock);
			memset(rbMeshPeerOk, 0, sizeof(rbMeshPeerOk));
			size_t off = 1;
			for (int i = 0; i < data[0] && off + 2 <= len; ++i) {
				int p = data[off];
				size_t al = data[off + 1];
				off += 2;
				if (off + al > len || al > sizeof(NetAddr)) break;
				if (p > 0 && p < RB_MAXP) {
					memset(&rbMeshPeer[p], 0, sizeof(NetAddr));
					memcpy(&rbMeshPeer[p], data + off, al);
					rbMeshPeerOk[p] = p != rbMe;
				}
				off += al;
			}
			pthread_mutex_unlock(&rbLock);
		}
		break;
	case 'P': /* 1P → 入る人：何人目か [何人目（0xFF = 観戦）][合言葉 4] */
		if (len >= 5) {
			/* 何人目は相手由来の値。正規の範囲は観戦（0xFF）か 1〜RB_MAXP-1 のみ
			 * （0 は 1P 自身、RB_MAXP 以上は席が無い）。範囲外は rbIn/rbNext の
			 * 範囲外読み書きに到達するため、メッセージ自体を無視する。 */
			if (data[0] != RB_SPECTATOR && !(data[0] > 0 && data[0] < RB_MAXP)) {
				LOGE("ロールバック通信：おかしい何人目（%u）が届いたので無視します", data[0]);
				break;
			}
			pthread_mutex_lock(&rbLock);
			if (rbMe < 0 && rbSynced && data[0] != RB_SPECTATOR) {
				/* 観戦中に席をもらった：状態が届いて切り替えるまでは観戦のまま */
				rbPendingMe = data[0];
			} else {
				rbMe = data[0] == RB_SPECTATOR ? -1 : data[0];
			}
			rbToken = rbGet32(data + 1);
			pthread_mutex_unlock(&rbLock);
			if (rbMe > 0) {
				LOGI("ロールバック通信：%dP として入りました。全員がそろうのを待っています", rbMe + 1);
			} else {
				LOGI("ロールバック通信：観戦します。ゲームの状態を待っています");
			}
		}
		break;
	case 'X':
		if (len >= 1 && data[0] == 3) LOGE("ロールバック通信：通信ケーブルのゲームの組み合わせが違うため、断られました");
		else LOGE("ロールバック通信：相手のゲーム（またはアプリの版）が違うため、断られました");
		break;
	case 'N': /* 1P → 観戦：空いている席がない */
		atomic_store(&rbJoinRefused, true);
		LOGI("ロールバック通信：空いている席がありません");
		break;
	case 'S': /* 1P → 入る人：状態 [フレーム 4][時計 8][名前つき 1][遅れ 1][人数 1][予備 1][ボタンの受け持ち 2 × 4][状態] */
		if (len >= RB_HDR) {
			pthread_mutex_lock(&rbLock);
			free(rbIncoming);
			rbIncomingSize = len - RB_HDR;
			rbIncoming = malloc(rbIncomingSize ? rbIncomingSize : 1);
			if (rbIncoming) memcpy(rbIncoming, data + RB_HDR, rbIncomingSize);
			rbIncomingExtra = rbGet32(data + 24);
			if (data[15] >= 1 && data[15] <= 4) rbSaveStride = data[15];
			rbIncomingFrame = rbGet32(data);
			rbIncomingRtc[0] = rbGet32(data + 4);
			rbIncomingRtc[1] = rbGet32(data + 8);
			rbIncomingKind = data[12];
			rbDelay = data[13];
			rbNumP = data[14] >= 1 && data[14] <= RB_MAXP ? data[14] : 2;
			for (int p = 0; p < RB_MAXP; ++p) rbMask[p] = (uint16_t) (data[16 + p * 2] | (data[17 + p * 2] << 8));
			if (rbMe < 0 && rbIncomingKind == 1) {
				/* 観戦：このすぐあとに届くボタンを受け取れるように、ここから記録する */
				memset(rbIn, 0, sizeof(rbIn));
				for (int p = 0; p < RB_MAXP; ++p) rbNext[p] = rbIncomingFrame;
				rbSpectFeed = true;
			} else if (rbIncomingKind == 2) {
				rbSpectFeed = false; /* 観戦をやめて遊ぶ人になる */
			}
			pthread_mutex_unlock(&rbLock);
		}
		break;
	case 'C': /* 1P → 入る人：状態の CRC [フレーム][CRC] */
		if (len >= 8) {
			pthread_mutex_lock(&rbLock);
			rbHostCrcFrame[rbHostCrcPos & 7] = rbGet32(data);
			rbHostCrc[rbHostCrcPos & 7] = rbGet32(data + 4);
			++rbHostCrcPos;
			pthread_mutex_unlock(&rbLock);
		}
		break;
	case 'I': /* 1P → 観戦：確定したボタン [最初のフレーム 4][数 2][人数 1][予備 1][ボタン（フレームごとに全員ぶん）] */
		if (len >= 8 && rbMe < 0) {
			uint32_t first = rbGet32(data);
			uint32_t count = (uint32_t) (data[4] | (data[5] << 8));
			int np = data[6];
			if (np < 1 || np > RB_MAXP || len < 8 + count * (uint32_t) np * 2) break;
			pthread_mutex_lock(&rbLock);
			if (rbSpectFeed && first <= rbNext[0] && first + count > rbNext[0]) {
				for (uint32_t f = rbNext[0]; f < first + count; ++f) {
					const uint8_t* k = data + 8 + (f - first) * (uint32_t) np * 2;
					for (int p = 0; p < np; ++p) rbIn[p][f & (RB_INPUTS - 1)] = (uint16_t) (k[p * 2] | (k[p * 2 + 1] << 8));
				}
				for (int p = 0; p < RB_MAXP; ++p) rbNext[p] = first + count;
			}
			pthread_mutex_unlock(&rbLock);
		}
		break;
	default:
		break;
	}
}

#ifdef MGBA_TEST_HOST
static uint16_t rbTestKeys[4096];
/* テスト用：届くのを遅らせる・なくす */
static int rbTestLagMs = 0, rbTestDrop = 0;
struct RbTestPkt { int64_t due; size_t n; NetAddr from; uint8_t b[RB_UDP_MAX]; };
static struct RbTestPkt rbTestQ[512];
static unsigned rbTestQh = 0, rbTestQt = 0;
static void rbTestQueue(const uint8_t* b, size_t n, const NetAddr* from) {
	if (rbTestDrop > 0 && rand() % 100 < rbTestDrop) return;
	if (rbTestQt - rbTestQh >= 512) return;
	struct RbTestPkt* p = &rbTestQ[rbTestQt++ % 512];
	p->due = nowNs() + (int64_t) rbTestLagMs * 1000000LL + (rand() % 3) * 1000000LL;
	p->n = n;
	p->from = *from;
	memcpy(p->b, b, n);
}
static void rbTestDeliver(void) {
	while (rbTestQh != rbTestQt && rbTestQ[rbTestQh % 512].due <= nowNs()) {
		struct RbTestPkt* p = &rbTestQ[rbTestQh % 512];
		if (rbRole == 0) rbHostUdpReceived(p->b, p->n, &p->from);
		else rbGuestUdpReceived(p->b, p->n);
		++rbTestQh;
	}
}
#endif

/* TCP の 1 つのメッセージを受け取る */
static bool rbRecvMessage(int fd, uint8_t* type, uint8_t** buf, size_t* bufCap, uint32_t* outLen) {
	uint8_t h[5];
	int64_t deadlineNs = nowNs() + (int64_t) RB_RECV_TOTAL_MS * 1000000;
	if (!rbRecvAll(fd, h, 5, deadlineNs)) return false;
	uint32_t len = rbGet32(h + 1);
	if (len > 64u * 1024 * 1024) return false;
	if (len > *bufCap) {
		uint8_t* nb = realloc(*buf, len);
		if (!nb) return false;
		*buf = nb;
		*bufCap = len;
	}
	if (len && !rbRecvAll(fd, *buf, len, deadlineNs)) return false;
	netQuickAck(fd); /* 第31弾 */
	*type = h[0];
	*outLen = len;
	return true;
}

static void* rbMain(void* arg) {
	timerSlackThisThread(); /* 第29弾 */
	(void) arg;
	uint8_t* buf = NULL;
	size_t bufCap = 0;
	int64_t lastHello = 0;
	while (atomic_load(&rbRunning)) {
		/* ---- つなぐ ---- */
		if (rbRole == 0) {
			if (rbListenFd < 0) {
				NetAddr a;
				int fd = netListenSocket(SOCK_STREAM, rbPort, &a, false);
				int u = netListenSocket(SOCK_DGRAM, rbPort, &a, false);
				if (fd < 0 || u < 0 || bind(fd, (struct sockaddr*) &a, netAddrLen(&a)) < 0 || listen(fd, RB_MAXC) < 0 || bind(u, (struct sockaddr*) &a, netAddrLen(&a)) < 0) {
					LOGE("ロールバック通信：部屋を作れませんでした（ポート %d が使えません）", rbPort);
					if (fd >= 0) close(fd);
					if (u >= 0) close(u);
					usleep(1000000);
					continue;
				}
				rbListenFd = fd;
				rbUdpFd = u;
				netTune(rbUdpFd); /* 第31弾：速さ優先の印・小さい送信バッファ */
				LOGI("ロールバック通信：部屋を作りました（ポート %d、TCP と UDP、%d 人で遊ぶ）。入る人を待っています", rbPort, rbPlayers);
			}
		} else if (rbTcpFd < 0) {
			NetAddr a;
			if (!netResolve(rbAddr, rbPort, &a)) {
				usleep(1000000);
				continue;
			}
			int fd = socket(a.ss_family, SOCK_STREAM, 0);
			if (fd < 0 || connect(fd, (struct sockaddr*) &a, netAddrLen(&a)) != 0) {
				if (fd >= 0) close(fd);
				usleep(1000000);
				continue;
			}
			netSetNoDelay(fd);
			if (rbUdpFd >= 0) close(rbUdpFd);
			rbUdpFd = socket(a.ss_family, SOCK_DGRAM, 0);
			netTune(rbUdpFd); /* 第31弾 */
			connect(rbUdpFd, (struct sockaddr*) &a, netAddrLen(&a));
			rbHostUdpAddr = a;
			rbHostUdpAddrOk = true;
			pthread_mutex_lock(&rbLock);
			rbToken = 0;
			pthread_mutex_unlock(&rbLock);
			pthread_mutex_lock(&rbTcpSendLock);
			rbTcpFd = fd;
			pthread_mutex_unlock(&rbTcpSendLock);
			uint8_t hello[14];
			rbPut32(hello, rbRomCrc());
			rbPut32(hello + 4, RB_VERSION);
			hello[8] = rbRole == 2;
			hello[9] = rbLink;
			rbPut32(hello + 10, rbLinkCoreCrc());
			if (rbLink) {
				/* 通信ケーブル：自分のゲームの今の状態（セーブを含む）を 1P に送る */
				void* blob = NULL;
				size_t bsize = 0;
				pthread_mutex_lock(&coreLock);
				blob = rbNamedStateOf(core, &bsize);
				pthread_mutex_unlock(&coreLock);
				rbTcpSendTo(-1, 'R', hello, sizeof(hello), blob, blob ? bsize : 0);
				free(blob);
			} else {
				rbTcpSendTo(-1, 'R', hello, sizeof(hello), NULL, 0);
			}
			atomic_store(&rbDisconnected, false);
			LOGI("ロールバック通信：部屋（%s）につながりました", rbAddr);
		}
		/* 入る人：1P が UDP の住所を知るまで空の送信をする */
		if (rbRole == 1 && rbUdpFd >= 0 && !rbSynced && nowNs() - lastHello > 100000000LL) {
			rbGuestSend();
			lastHello = nowNs();
		}

#ifdef MGBA_TEST_HOST
		rbTestDeliver();
#endif
		/* ---- 受け取る ---- */
		rbCellUpdate();
		rbMeshUpdate();
		if (rbRole == 0) rbHostSendMesh();
		struct pollfd pf[5 + RB_MAXC];
		int kinds[5 + RB_MAXC];
		int n = 0;
		if (rbMeshFd >= 0) { pf[n].fd = rbMeshFd; pf[n].events = POLLIN; kinds[n++] = -5; }
		if (rbCellFd >= 0) { pf[n].fd = rbCellFd; pf[n].events = POLLIN; kinds[n++] = -4; }
		if (rbListenFd >= 0) { pf[n].fd = rbListenFd; pf[n].events = POLLIN; kinds[n++] = -1; }
		if (rbTcpFd >= 0) { pf[n].fd = rbTcpFd; pf[n].events = POLLIN; kinds[n++] = -2; }
		if (rbUdpFd >= 0) { pf[n].fd = rbUdpFd; pf[n].events = POLLIN; kinds[n++] = -3; }
		if (rbRole == 0) {
			for (int i = 0; i < RB_MAXC; ++i) {
				if (rbCli[i].fd >= 0) { pf[n].fd = rbCli[i].fd; pf[n].events = POLLIN; kinds[n++] = i; }
			}
		}
		if (!n || poll(pf, (nfds_t) n, 1) <= 0) {
			if (!n) usleep(20000);
			continue;
		}
		for (int k = 0; k < n; ++k) {
			if (!(pf[k].revents & (POLLIN | POLLHUP | POLLERR))) continue;
			if (kinds[k] == -1) {
				NetAddr from;
				socklen_t fl = sizeof(from);
				int fd = accept(rbListenFd, (struct sockaddr*) &from, &fl);
				if (fd < 0) continue;
				netSetNoDelay(fd); /* 第31弾：入ってきた人の TCP にも */
				int slot = -1;
				for (int i = 0; i < RB_MAXC; ++i) {
					if (rbCli[i].fd < 0) { slot = i; break; }
				}
				if (slot < 0) {
					LOGE("ロールバック通信：つながっている人が多すぎるため断りました");
					close(fd);
					continue;
				}
				netSetNoDelay(fd);
				pthread_mutex_lock(&rbTcpSendLock);
				pthread_mutex_lock(&rbLock);
				memset(&rbCli[slot], 0, sizeof(rbCli[slot]));
				rbCli[slot].fd = fd;
				rbCli[slot].player = -1;
				pthread_mutex_unlock(&rbLock);
				pthread_mutex_unlock(&rbTcpSendLock);
				atomic_fetch_add(&rbConnected, 1);
			} else if (kinds[k] == -2) {
				uint8_t type;
				uint32_t len;
				if (!rbRecvMessage(rbTcpFd, &type, &buf, &bufCap, &len)) {
					LOGI("ロールバック通信：部屋との接続が切れました");
					rbCloseTcp();
					atomic_store(&rbDisconnected, true);
					usleep(1000000); /* すぐにつなぎ直さない（断られたときに繰り返さないため） */
					continue;
				}
				rbGuestTcpMessage(type, buf, len);
			} else if (kinds[k] == -5) {
				uint8_t b[RB_UDP_MAX];
				ssize_t r = recv(rbMeshFd, b, sizeof(b), 0);
				if (r > 0) rbMeshReceived(b, (size_t) r);
			} else if (kinds[k] == -4) {
				/* モバイル回線のソケットに届いた 1P の返事 */
				uint8_t b[RB_UDP_MAX];
				ssize_t r = recv(rbCellFd, b, sizeof(b), 0);
				if (r > 0 && rbRole == 1) {
					rbGuestUdpReceived(b, (size_t) r);
				}
			} else if (kinds[k] == -3) {
				uint8_t b[RB_UDP_MAX];
				NetAddr from;
				socklen_t fl = sizeof(from);
				ssize_t r = recvfrom(rbUdpFd, b, sizeof(b), 0, (struct sockaddr*) &from, &fl);
				if (r <= 0) continue;
#ifdef MGBA_TEST_HOST
				if (rbTestLagMs > 0 || rbTestDrop > 0) {
					rbTestQueue(b, (size_t) r, &from);
					continue;
				}
#endif
				if (rbRole == 0) rbHostUdpReceived(b, (size_t) r, &from);
				else rbGuestUdpReceived(b, (size_t) r);
			} else {
				int ci = kinds[k];
				if (rbCli[ci].fd < 0) continue;
				uint8_t type;
				uint32_t len;
				if (!rbRecvMessage(rbCli[ci].fd, &type, &buf, &bufCap, &len)) {
					rbDropClient(ci, "接続が切れた");
					continue;
				}
				rbHostTcpMessage(ci, type, buf, len);
			}
		}
	}
	free(buf);
	rbCloseTcp();
	for (int i = 0; i < RB_MAXC; ++i) {
		if (rbCli[i].fd >= 0) rbDropClient(i, "終わり");
	}
	if (rbListenFd >= 0) { close(rbListenFd); rbListenFd = -1; }
	if (rbUdpFd >= 0) { close(rbUdpFd); rbUdpFd = -1; }
	if (rbCellFd >= 0) { close(rbCellFd); rbCellFd = -1; }
	if (rbMeshFd >= 0) { close(rbMeshFd); rbMeshFd = -1; }
	memset(rbMeshPeerOk, 0, sizeof(rbMeshPeerOk));
	rbMeshHelloAt = 0;
	rbCellBound = 0;
	rbHostUdpAddrOk = false;
	return NULL;
}

/* ---------- 状態の保存・読み込み ---------- */
static int rbSlot(uint32_t f) { return (int) ((f / (uint32_t) rbSaveStride) % RB_RING); }

static bool rbEnsureStates(void) {
	size_t size = rbCoreStateSize();
	if (size == rbStateSize && rbStates[0]) return true;
	for (int i = 0; i < RB_RING; ++i) {
		free(rbStates[i]);
		rbStates[i] = malloc(size);
		if (!rbStates[i]) {
			rbStateSize = 0;
			return false;
		}
		rbStateFrame[i] = 0xFFFFFFFFu;
	}
	rbStateSize = size;
	return true;
}

static void rbSaveAt(uint32_t f) {
	if (f % (uint32_t) rbSaveStride) return; /* 間引く（戻るときは、その前の保存から計算し直す） */
	int i = rbSlot(f);
	if (rbCoreSave(rbStates[i])) {
		rbAfterSave();
		rbStateFrame[i] = f;
#ifdef MGBA_TEST_HOST
		if (getenv("RBDUMPF") && (uint32_t) atoi(getenv("RBDUMPF")) == f) { char n[64]; snprintf(n, sizeof n, "/tmp/rbs_%d_%u.bin", rbMe, f); FILE* fp = fopen(n, "wb"); fwrite(rbStates[i], 1, rbStateSize, fp); fclose(fp); }
#endif
	} else {
		rbStateFrame[i] = 0xFFFFFFFFu;
	}
}

static bool rbHaveState(uint32_t f) {
	return rbStateSize && rbStateFrame[rbSlot(f)] == f;
}

/* f 以前で、保存してあるいちばん新しいフレーム（なければ 0xFFFFFFFF） */
static uint32_t rbSavedAtOrBefore(uint32_t f) {
	uint32_t g = f - f % (uint32_t) rbSaveStride;
	for (int i = 0; i < RB_RING && g <= f; ++i) {
		if (rbHaveState(g)) return g;
		if (g < (uint32_t) rbSaveStride) break;
		g -= (uint32_t) rbSaveStride;
	}
	return 0xFFFFFFFFu;
}

static uint16_t rbCombine(const uint16_t* in) {
	uint16_t k = 0;
	for (int p = 0; p < rbNumP; ++p) k |= (uint16_t) (in[p] & rbMask[p]);
	return k;
}

/* 同期の始まり：全員が同じフレーム番号・同じ入力の記録から始める */
static void rbBegin(uint32_t frame) {
	rbFrame = frame;
	rbConfirmed = frame;
	rbLastCrcFrame = frame;
	memset(rbUsed, 0, sizeof(rbUsed));
	for (int i = 0; i < RB_RING; ++i) rbStateFrame[i] = 0xFFFFFFFFu;
	pthread_mutex_lock(&rbLock);
	if (rbMe >= 0) {
		/* はじめの「遅れ」の分は、全員ボタンなし（観戦は 1P から全部もらうので、ここでは消さない） */
		memset(rbIn, 0, sizeof(rbIn));
		for (int p = 0; p < RB_MAXP; ++p) rbNext[p] = frame + (uint32_t) rbDelay;
	}
	rbPeerAck = frame;
	rbHostCrcPos = 0;
	atomic_store(&rbAcceptInputs, true);
	pthread_mutex_unlock(&rbLock);
	rbSynced = true;
}

/* 1P：状態の前につける [フレーム 4][時計 8][名前つき 1][遅れ 1][人数 1][予備 1][受け持ち 2 × 4] */
static void rbStateHeader(uint8_t* h, uint32_t frame, int64_t rtc, int kind) {
	memset(h, 0, RB_HDR);
	h[15] = (uint8_t) rbSaveStride;
	rbPut32(h, frame);
	rbPut32(h + 4, (uint32_t) rtc);
	rbPut32(h + 8, (uint32_t) ((uint64_t) rtc >> 32));
	h[12] = (uint8_t) kind;
	h[13] = (uint8_t) rbDelay;
	h[14] = (uint8_t) rbNumP;
	for (int p = 0; p < RB_MAXP; ++p) {
		h[16 + p * 2] = (uint8_t) rbMask[p];
		h[17 + p * 2] = (uint8_t) (rbMask[p] >> 8);
	}
}

/* 今の状態を、セーブデータと時計を含めて取り出す */
static void* rbNamedState(size_t* size) {
	return rbNamedStateOf(core, size); /* rblink.c の同じ処理を使う */
}

/* 1P：全員がそろったので、今の状態を送って始める */
static void rbHostSendInitial(void) {
	/* 時計は「ゲームの中の時間で進む」にそろえる（全員で同じになるように） */
	int64_t epochMs = (int64_t) time(NULL) * 1000LL;
	uint64_t frames = core->frameCounter(core);
	epochMs -= (int64_t) (frames * (uint64_t) core->frameCycles(core) * 1000ULL / (uint64_t) core->frequency(core));
	core->rtc.override = RTC_FAKE_EPOCH;
	core->rtc.value = epochMs;
	rbNumP = rbPlayers;
	size_t size = 0;
	void* data = NULL;
	int kind = 1;
	if (rbLink) {
		/* 通信ケーブル：2P のゲームを 2P の状態にして、2 本の状態をまとめて送る */
		pthread_mutex_lock(&rbLock);
		void* blob = rbGuestBlob;
		size_t bsize = rbGuestBlobSize;
		rbGuestBlob = NULL;
		pthread_mutex_unlock(&rbLock);
		if (!blob) return;
		bool ok = rbLoadNamedInto(rbLinkCore, blob, bsize, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
		free(blob);
		if (!ok) return;
		rbLinkCore->rtc.override = RTC_FAKE_EPOCH;
		rbLinkCore->rtc.value = epochMs;
		memset(&rbLx, 0, sizeof(rbLx));
		rbLx.offset = (uint32_t) (rbLinkTime(1) - rbLinkTime(0));
		/* 先に、状態に入らない途中の値をそろえる（保存して読み直す）。その状態もそのまま送る */
		if (!rbEnsureStates() || !rbCoreSave(rbStates[0]) || !rbCoreLoad(rbStates[0])) return;
		size_t s0 = 0, s1 = 0;
		void* d0 = rbNamedStateOf(rbP[0], &s0);
		void* d1 = rbNamedStateOf(rbP[1], &s1);
		if (d0 && d1) {
			size = 8 + s0 + s1 + rbStateSize;
			data = malloc(size);
			if (data) {
				rbPut32(data, (uint32_t) s0);
				memcpy((uint8_t*) data + 4, d0, s0);
				rbPut32((uint8_t*) data + 4 + s0, (uint32_t) s1);
				memcpy((uint8_t*) data + 8 + s0, d1, s1);
				memcpy((uint8_t*) data + 8 + s0 + s1, rbStates[0], rbStateSize);
			}
		}
		free(d0);
		free(d1);
		kind = 3;
	} else {
		data = rbNamedState(&size);
	}
	if (!data) return;
	uint8_t h[RB_HDR];
	rbStateHeader(h, 0, epochMs, kind);
	/* 送った瞬間の状態から始める（読み直して、全員と完全に同じにする。セーブデータには触れない） */
	if (rbEnsureStates() && rbCoreSave(rbStates[0])) {
		rbCoreLoad(rbStates[0]);
	}
	memset(rbGone, 0, sizeof(rbGone));
	/* 先に「始めた」にしておく（このあと入る人は観戦になる） */
	atomic_store(&rbHostStarted, true);
	int sent = 0;
	for (int i = 0; i < RB_MAXC; ++i) {
		pthread_mutex_lock(&rbLock);
		bool go = rbCli[i].fd >= 0 && rbCli[i].ready && !rbCli[i].started;
		pthread_mutex_unlock(&rbLock);
		if (!go) continue;
		if (rbTcpSendTo(i, 'S', h, sizeof(h), data, size)) {
			pthread_mutex_lock(&rbLock);
			rbCli[i].started = true;
			memset(rbCli[i].ack, 0, sizeof(rbCli[i].ack));
			rbCli[i].specNext = 0;
			pthread_mutex_unlock(&rbLock);
			++sent;
		}
	}
	free(data);
	if (sent) {
		rbBegin(0);
		LOGI("ロールバック通信：%d 人で始めました（入力の遅れ %d フレーム）", rbNumP, rbDelay);
	} else {
		atomic_store(&rbHostStarted, false);
	}
}

/* 1P：途中から観戦する人に、確定している状態を送る */
static void* rbConfirmedNamedState(uint32_t* frameOut, size_t* size);

static void rbHostSendSpectatorStart(int ci) {
	uint32_t c;
	size_t size = 0;
	void* data = rbConfirmedNamedState(&c, &size);
	if (!data) return;
	uint8_t h[RB_HDR];
	rbStateHeader(h, c, core->rtc.value, 1);
	if (rbTcpSendTo(ci, 'S', h, sizeof(h), data, size)) {
		pthread_mutex_lock(&rbLock);
		rbCli[ci].started = true;
		rbCli[ci].specNext = c;
		pthread_mutex_unlock(&rbLock);
		LOGI("ロールバック通信：観戦の人に、フレーム %u から見せます", c);
	}
	free(data);
}

/* 確定しているところの状態（セーブ・時計を含む）。*frameOut にそのフレーム */
static void* rbConfirmedNamedState(uint32_t* frameOut, size_t* size) {
	uint32_t c = rbConfirmed;
	void* data = NULL;
	if (c == rbFrame) {
		data = rbNamedState(size);
	} else {
		c = rbSavedAtOrBefore(c);
		if (c == 0xFFFFFFFFu) return NULL;
		/* 確定したところに一度戻って取り出し、今の状態に戻す */
		void* now = malloc(rbStateSize);
		if (!now || !rbCoreSave(now)) {
			free(now);
			return NULL;
		}
		rbCoreLoad(rbStates[rbSlot(c)]);
		data = rbNamedState(size);
		rbCoreLoad(now);
		free(now);
	}
	*frameOut = c;
	return data;
}

/* 1P：観戦の人に、確定したボタンを送る */
static void rbHostFeedSpectators(void) {
	for (int i = 0; i < RB_MAXC; ++i) {
		pthread_mutex_lock(&rbLock);
		struct RbClient* c = &rbCli[i];
		bool spect = c->fd >= 0 && c->ready && c->player < 0;
		bool started = c->started;
		uint32_t from = c->specNext;
		pthread_mutex_unlock(&rbLock);
		if (!spect) continue;
		if (!started) {
			rbHostSendSpectatorStart(i);
			continue;
		}
		if (rbConfirmed <= from) continue;
		uint32_t count = rbConfirmed - from;
		if (count > RB_INPUTS / 2) count = RB_INPUTS / 2; /* 遅れすぎた分は次の回に */
		uint8_t m[8 + RB_INPUTS / 2 * RB_MAXP * 2];
		rbPut32(m, from);
		m[4] = (uint8_t) count;
		m[5] = (uint8_t) (count >> 8);
		m[6] = (uint8_t) rbNumP;
		m[7] = 0;
		pthread_mutex_lock(&rbLock);
		for (uint32_t f = 0; f < count; ++f) {
			for (int p = 0; p < rbNumP; ++p) {
				uint16_t k = rbIn[p][(from + f) & (RB_INPUTS - 1)];
				m[8 + (f * (uint32_t) rbNumP + (uint32_t) p) * 2] = (uint8_t) k;
				m[9 + (f * (uint32_t) rbNumP + (uint32_t) p) * 2] = (uint8_t) (k >> 8);
			}
		}
		pthread_mutex_unlock(&rbLock);
		if (rbTcpSendTo(i, 'I', m, 8 + count * (uint32_t) rbNumP * 2, NULL, 0)) {
			pthread_mutex_lock(&rbLock);
			rbCli[i].specNext = from + count;
			pthread_mutex_unlock(&rbLock);
		}
	}
}

/* 1P：ずれたと言われた人に、確定している状態を送り直す */
static void rbHostResync(void) {
	uint32_t c = rbSavedAtOrBefore(rbConfirmed);
	if (c == 0xFFFFFFFFu) return; /* 確定した状態がもう残っていない：次のフレームで */
	for (int i = 0; i < RB_MAXC; ++i) {
		pthread_mutex_lock(&rbLock);
		bool want = rbCli[i].fd >= 0 && rbCli[i].started && rbCli[i].wantResync;
		rbCli[i].wantResync = false;
		pthread_mutex_unlock(&rbLock);
		if (!want) continue;
		uint8_t h[RB_HDR];
		rbStateHeader(h, c, core->rtc.value, 0);
		rbTcpSendTo(i, 'S', h, sizeof(h), rbStates[rbSlot(c)], rbStateSize);
		LOGI("ロールバック通信：ずれた人に、フレーム %u の状態を送り直しました", c);
	}
}

/* 1 フレームぶん動かす（巻き戻しのやり直し中は音を捨てる） */
static void rbStep(uint32_t f, const uint16_t* in, bool resim) {
	rbSaveAt(f);
#ifdef MGBA_TEST_HOST
#endif
	for (int p = 0; p < RB_MAXP; ++p) rbUsed[p][f & (RB_INPUTS - 1)] = in[p];
	uint16_t k = rbCombine(in);
#ifdef MGBA_TEST_HOST
	if (f < 4096) rbTestKeys[f] = k | 0x8000;
#endif
	if (rbLink) {
		/* 通信ケーブル：1P のボタンは 1P のゲーム、2P のボタンは 2P のゲームへ */
		rbP[0]->setKeys(rbP[0], in[0]);
		rbP[1]->setKeys(rbP[1], in[1]);
		rbLinkRunFrame();
	} else {
		/* 第31弾：SGB の 2〜4 人プレイ（ゲームが人数を増やしたとき）：それぞれの人のボタンを、その人の番の SGB に渡す */
		if (atomic_load(&rbSgbMulti) && core->platform(core) == mPLATFORM_GB && ((struct GB*) core->board)->sgbControllers > 0) {
			extern uint8_t mgbaAndroidSgbKeys[4];
			for (int p = 1; p < 4; ++p) mgbaAndroidSgbKeys[p] = (uint8_t) (p < rbNumP ? in[p] : 0);
			k = in[0];
		}
		/* 第31弾：やり直し中は、最後の 1 フレーム以外は絵を描かない（軽くして、巻き戻しの引っかかりを減らす） */
		if (resim && f + 1 < rbFrame && atomic_load(&rbResimSkipDraw)) skipNextFrameDraw(core);
		core->setKeys(core, k);
		core->runFrame(core);
	}
	if (resim) {
		drainAudio(false);
	}
}

/* フレーム f で使うボタン：分かっていればそれ、分からなければ最後に届いたものと同じと予想 */
static void rbInputsFor(uint32_t f, uint16_t in[RB_MAXP], uint16_t (*all)[RB_INPUTS], const uint32_t* next) {
	for (int p = 0; p < RB_MAXP; ++p) {
		if (p >= rbNumP) in[p] = 0;
		else if (f < next[p]) in[p] = all[p][f & (RB_INPUTS - 1)];
		else in[p] = next[p] ? all[p][(next[p] - 1) & (RB_INPUTS - 1)] : 0;
	}
}

/* やり直す：from から rbFrame の手前まで、今わかっているボタンで計算し直す */
static void rbResimulate(uint32_t from, uint16_t (*all)[RB_INPUTS], const uint32_t* next) {
	from = rbSavedAtOrBefore(from); /* 間引いて保存しているので、その前の保存から */
	if (from == 0xFFFFFFFFu || rbFrame - from >= RB_INPUTS / 2) return;
	rbCoreLoad(rbStates[rbSlot(from)]);
	for (uint32_t f = from; f < rbFrame; ++f) {
		uint16_t in[RB_MAXP];
		rbInputsFor(f, in, all, next);
		rbStep(f, in, true);
	}
	uint32_t n = rbFrame - from;
	atomic_fetch_add(&rbRollbacks, 1);
	atomic_fetch_add(&rbRolledFrames, n);
	if (n > atomic_load(&rbMaxRolled)) atomic_store(&rbMaxRolled, n);
}

/* GB の状態のうち、音の出力の途中の値（コンデンサー・作りかけの音）はゲームの動きに関係なく、
 * 巻き戻すと 2 台で少しだけ違うことがあるので、ずれの確かめでは比べない */
static void rbMaskGbAudio(uint8_t* st) {
	struct GBSerializedState* g = (struct GBSerializedState*) st;
	memset(&g->audio.capLeft, 0, sizeof(g->audio.capLeft));
	memset(&g->audio.capRight, 0, sizeof(g->audio.capRight));
	memset(&g->audio2.currentSamples, 0, sizeof(g->audio2.currentSamples));
}

static uint32_t rbStateCrc(uint32_t f) {
	const uint8_t* st = rbStates[rbSlot(f)];
	bool gb = rbLink || (core && core->platform(core) == mPLATFORM_GB);
	if (!gb) return (uint32_t) crc32(0L, st, (uInt) rbStateSize);
	static uint8_t* tmp = NULL;
	static size_t tmpSize = 0;
	if (tmpSize < rbStateSize) {
		free(tmp);
		tmp = malloc(rbStateSize);
		tmpSize = tmp ? rbStateSize : 0;
		if (!tmp) return (uint32_t) crc32(0L, st, (uInt) rbStateSize);
	}
	memcpy(tmp, st, rbStateSize);
	if (rbLink) {
		rbMaskGbAudio(tmp);
		rbMaskGbAudio(tmp + rbP[0]->stateSize(rbP[0]));
	} else {
		rbMaskGbAudio(tmp);
	}
	return (uint32_t) crc32(0L, tmp, (uInt) rbStateSize);
}

static uint16_t rbCopyIn[RB_MAXP][RB_INPUTS];
static uint32_t rbCopyNext[RB_MAXP];
static void rbSnapshotInputs(void) {
	pthread_mutex_lock(&rbLock);
	memcpy(rbCopyIn, rbIn, sizeof(rbCopyIn));
	memcpy(rbCopyNext, rbNext, sizeof(rbCopyNext));
	pthread_mutex_unlock(&rbLock);
}

/* 入る人・観戦：届いた状態を使う（はじめ・合わせ直し） */
static bool rbGuestApplyIncoming(void) {
	pthread_mutex_lock(&rbLock);
	void* data = rbIncoming;
	size_t size = rbIncomingSize;
	uint32_t frame = rbIncomingFrame;
	int kind = rbIncomingKind;
	uint32_t extra = rbIncomingExtra;
	int64_t rtc = (int64_t) ((uint64_t) rbIncomingRtc[0] | ((uint64_t) rbIncomingRtc[1] << 32));
	rbIncoming = NULL;
	pthread_mutex_unlock(&rbLock);
	if (!data) return false;
	bool ok;
	core->rtc.override = RTC_FAKE_EPOCH;
	core->rtc.value = rtc;
	if (kind == 3) {
		/* 通信ケーブル：[1P のゲーム][2P のゲーム]。自分のゲームのセーブは自分のファイルに書く（内容は自分が送ったもの） */
		ok = false;
		if (rbLink && size >= 8) {
			uint32_t s0 = rbGet32(data);
			if (4 + (size_t) s0 + 4 <= size) {
				uint32_t s1 = rbGet32((uint8_t*) data + 4 + s0);
				if (8 + (size_t) s0 + s1 <= size) {
					int me = rbMe == 0 ? 0 : 1;
					(void) me;
					ok = rbLoadNamedInto(rbP[0], (uint8_t*) data + 4, s0, SAVESTATE_SAVEDATA | SAVESTATE_RTC) &&
						rbLoadNamedInto(rbP[1], (uint8_t*) data + 8 + s0, s1, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
				}
			}
		}
		if (ok) {
			rbP[0]->rtc.override = rbP[1]->rtc.override = RTC_FAKE_EPOCH;
			rbP[0]->rtc.value = rbP[1]->rtc.value = rtc;
			memset(&rbLx, 0, sizeof(rbLx));
			rbLx.offset = (uint32_t) (rbLinkTime(1) - rbLinkTime(0));
			/* 1P と完全に同じにする（ケーブルの途中のビットなど、名前つきの状態に入らない分も） */
			uint32_t s0 = rbGet32(data);
			uint32_t s1 = rbGet32((uint8_t*) data + 4 + s0);
			size_t rawAt = 8 + (size_t) s0 + s1;
			ok = rbEnsureStates() && size - rawAt == rbStateSize && rbCoreLoad((uint8_t*) data + rawAt);
		}
		if (ok && rbEnsureStates()) {
			rbBegin(frame);
			LOGI("ロールバック通信：通信ケーブルでつながりました（入力の遅れ %d フレーム）", rbDelay);
		}
	} else if (kind == 2) {
		/* 観戦から遊ぶ人へ：その時点の状態から、自分のボタンは extra のフレームから記録する */
		struct VFile* vf = VFileMemChunk(data, size);
		ok = vf && mCoreLoadStateNamed(core, vf, SAVESTATE_RTC);
		if (vf) vf->close(vf);
		pthread_mutex_lock(&rbLock);
		/* 'P' 側で範囲検査済みだが、rbMe への代入箇所でも正規の範囲だけ通す */
		if (rbPendingMe > 0 && rbPendingMe < RB_MAXP) rbMe = rbPendingMe;
		rbPendingMe = -1;
		pthread_mutex_unlock(&rbLock);
		if (ok && rbEnsureStates() && rbMe > 0) {
			rbBegin(frame);
			pthread_mutex_lock(&rbLock);
			for (int p = 0; p < RB_MAXP; ++p) rbNext[p] = frame;
			memset(rbIn, 0, sizeof(rbIn));
			rbNext[rbMe] = extra > frame ? extra : frame; /* そこまでは 1P が「何も押していない」にしていた */
			pthread_mutex_unlock(&rbLock);
			LOGI("ロールバック通信：%dP として遊び始めました（フレーム %u から）", rbMe + 1, frame);
		}
	} else if (kind == 1) {
		/* セーブデータはメモリーの中だけで使う（自分のセーブファイルは書き換えない） */
		struct VFile* vf = VFileMemChunk(data, size);
		ok = vf && mCoreLoadStateNamed(core, vf, SAVESTATE_RTC);
		if (vf) vf->close(vf);
		if (ok && rbEnsureStates()) {
			rbBegin(frame);
			if (rbMe >= 0) LOGI("ロールバック通信：%d 人で始めました（入力の遅れ %d フレーム）", rbNumP, rbDelay);
			else LOGI("ロールバック通信：観戦を始めました（フレーム %u から）", frame);
		}
	} else {
		/* 合わせ直し：その時点に戻って、手元のボタンの記録で今まで計算し直す */
		pthread_mutex_lock(&rbLock);
		uint32_t have = rbNext[0];
		pthread_mutex_unlock(&rbLock);
		if (rbMe < 0) {
			/* 観戦：その時点から、届いているボタンで追いつく */
			ok = rbSynced && size == rbStateSize && frame <= have && have - frame < RB_INPUTS / 2 && rbCoreLoad(data);
			if (ok) {
				rbFrame = frame;
				rbConfirmed = frame;
				LOGI("ロールバック通信：1P の状態に合わせ直しました（フレーム %u）", frame);
			}
			free(data);
			return ok;
		}
		ok = rbSynced && size == rbStateSize && frame <= rbFrame && rbFrame - frame < RB_INPUTS / 2 && rbCoreLoad(data);
		if (ok) {
			uint32_t now = rbFrame;
			rbFrame = frame;
			rbConfirmed = frame;
			rbSnapshotInputs();
			while (rbFrame < now) {
				uint16_t in[RB_MAXP];
				rbInputsFor(rbFrame, in, rbCopyIn, rbCopyNext);
				rbStep(rbFrame, in, true);
				++rbFrame;
			}
			LOGI("ロールバック通信：1P の状態に合わせ直しました（フレーム %u）", frame);
		}
	}
	free(data);
	return ok;
}

/* ずれていないか CRC で確かめる */
static void rbCheckDesync(void) {
	uint32_t c = rbConfirmed;
	if (c && !rbHaveState(c)) --c; /* 観戦：今のフレームの状態はまだ作っていない */
	uint32_t interval = 60;
#ifdef MGBA_TEST_HOST
	if (getenv("RBCRCINT")) interval = (uint32_t) atoi(getenv("RBCRCINT"));
#endif
	if (c < rbLastCrcFrame + interval || !rbHaveState(c)) return;
	if (rbRole == 0) {
		uint8_t m[8];
		rbPut32(m, c);
		rbPut32(m + 4, rbStateCrc(c));
#ifdef MGBA_TEST_HOST
		if (getenv("RBDUMPC")) { char n[64]; snprintf(n, sizeof n, "/tmp/rbc_0_%u.bin", c); FILE* fp = fopen(n, "wb"); fwrite(rbStates[rbSlot(c)], 1, rbStateSize, fp); fclose(fp); }
#endif
		for (int i = 0; i < RB_MAXC; ++i) {
			pthread_mutex_lock(&rbLock);
			bool go = rbCli[i].fd >= 0 && rbCli[i].started;
			pthread_mutex_unlock(&rbLock);
			if (go) rbTcpSendTo(i, 'C', m, sizeof(m), NULL, 0);
		}
		rbLastCrcFrame = c;
		return;
	}
	/* 入る人・観戦：1P から届いた CRC のうち、手元に確定した状態があるものと比べる */
	pthread_mutex_lock(&rbLock);
	uint32_t frames[8], crcs[8];
	unsigned n = rbHostCrcPos < 8 ? rbHostCrcPos : 8;
	for (unsigned i = 0; i < n; ++i) {
		frames[i] = rbHostCrcFrame[(rbHostCrcPos - 1 - i) & 7];
		crcs[i] = rbHostCrc[(rbHostCrcPos - 1 - i) & 7];
	}
	pthread_mutex_unlock(&rbLock);
	for (unsigned i = 0; i < n; ++i) {
		uint32_t f = frames[i];
		if (f <= rbLastCrcFrame || f > c || !rbHaveState(f)) continue;
		rbLastCrcFrame = f;
#ifdef MGBA_TEST_HOST
		if (getenv("RBDUMPC")) { char n[64]; snprintf(n, sizeof n, "/tmp/rbc_1_%u.bin", f); FILE* fp = fopen(n, "wb"); fwrite(rbStates[rbSlot(f)], 1, rbStateSize, fp); fclose(fp); }
#endif
		if (rbStateCrc(f) != crcs[i]) {
			atomic_fetch_add(&rbDesyncs, 1);
			LOGI("ロールバック通信：1P とずれました（フレーム %u）。合わせ直します", f);
			rbTcpSendTo(-1, 'D', NULL, 0, NULL, 0);
		}
		break;
	}
}

/* 動かさなかったフレームの分、無音を入れる（音に合わせて進むので、こうしないと時間が止まらず足並みがそろわない） */
static void rbStallFill(void) {
	static int16_t silence[32768 / 60 * 2 + 2];
	unsigned n = raInputRate / 60;
	if (n > sizeof(silence) / (2 * sizeof(int16_t))) n = sizeof(silence) / (2 * sizeof(int16_t));
	/* まだ音がたまっていれば何も足さない（たまりで間に合う） */
	if (atomic_load(&rbStallSmooth) && ringAvail() > n * 2) return;
	raSubmitDrop(silence, n);
}

/* 観戦：確定したボタンで動かす（遅れていたら少し速く進めて追いつく） */
static bool rbSpectatorFrame(void) {
	pthread_mutex_lock(&rbLock);
	uint32_t avail = rbNext[0];
	pthread_mutex_unlock(&rbLock);
	if (rbFrame >= avail) {
		atomic_fetch_add(&rbStalls, 1);
		rbStallFill();
		return false;
	}
	uint32_t behind = avail - rbFrame;
	int extra = behind > 30 ? 4 : behind > 6 ? 1 : 0;
	rbSnapshotInputs();
	for (int i = 0; i <= extra && rbFrame < avail; ++i) {
		uint16_t in[RB_MAXP];
		rbInputsFor(rbFrame, in, rbCopyIn, rbCopyNext);
		rbStep(rbFrame, in, i < extra); /* 最後の 1 フレームだけ音を出す */
		++rbFrame;
	}
	rbConfirmed = rbFrame;
	rbCheckDesync();
	return true;
}

/* 1P：まだ同期していない人・抜けた人を確かめる */
static int rbHostCountPlaying(void) {
	int n = 0;
	pthread_mutex_lock(&rbLock);
	for (int i = 0; i < RB_MAXC; ++i) {
		if (rbCli[i].fd >= 0 && rbCli[i].started) ++n;
	}
	pthread_mutex_unlock(&rbLock);
	return n;
}

static int rbHostCountReadyPlayers(void) {
	int n = 0;
	pthread_mutex_lock(&rbLock);
	for (int i = 0; i < RB_MAXC; ++i) {
		if (rbCli[i].fd >= 0 && rbCli[i].ready && rbCli[i].player > 0) ++n;
	}
	pthread_mutex_unlock(&rbLock);
	return n;
}

/* 入力の遅れ：相手のボタンが、使うフレームより前に届くだけの遅れにする */
static void rbAutoDelay(void) {
	int ping = atomic_load(&rbPingUs);
	if (ping <= 0) return;
	int jitter = atomic_load(&rbJitterUs);
	/* 片道（3 人以上で 1P 以外は、1P を通るので往復ぶん）＋揺れの 2 倍 */
	int oneWay = (rbRole != 0 && rbNumP > 2) ? ping : ping / 2;
	int need = (oneWay + jitter * 2 + 16741) / 16742;
	if (need < 0) need = 0;
	if (need > 6) need = 6;
	if (need > rbDelay) {
		rbDelay = rbDelay + 1; /* 増やすのはすぐ（1 つずつ） */
		rbDelayLowCount = 0;
		LOGI("ロールバック通信：入力の遅れを %d フレームにしました（往復 %.1fms・揺れ %.1fms）", rbDelay, ping / 1000.0, jitter / 1000.0);
	} else if (need < rbDelay) {
		if (++rbDelayLowCount >= 3) { /* 減らすのは、しばらく続いてから */
			rbDelay = rbDelay - 1;
			rbDelayLowCount = 0;
			LOGI("ロールバック通信：入力の遅れを %d フレームにしました", rbDelay);
		}
	} else {
		rbDelayLowCount = 0;
	}
}

/* 1P：空いた席に入りたい観戦の人を、遊ぶ人にする */
static void rbHostProcessJoins(void) {
	for (int i = 0; i < RB_MAXC; ++i) {
		pthread_mutex_lock(&rbLock);
		bool want = rbCli[i].fd >= 0 && rbCli[i].wantJoin;
		rbCli[i].wantJoin = false;
		int seat = -1;
		if (want) {
			for (int p = 1; p < rbNumP && seat < 0; ++p) {
				if (!rbGone[p]) continue;
				bool taken = false;
				for (int j = 0; j < RB_MAXC; ++j) if (rbCli[j].fd >= 0 && rbCli[j].player == p) taken = true;
				if (!taken) seat = p;
			}
		}
		pthread_mutex_unlock(&rbLock);
		if (!want) continue;
		if (seat < 0 || rbLink) {
			rbTcpSendTo(i, 'N', NULL, 0, NULL, 0);
			continue;
		}
		uint32_t c;
		size_t size = 0;
		/* 抜けた人の本当のボタンが残っている所より後から始める（そこまでは確定するのを待つ） */
		void* data = rbSavedAtOrBefore(rbConfirmed) != 0xFFFFFFFFu && rbSavedAtOrBefore(rbConfirmed) >= rbGoneFrom[seat] ? rbConfirmedNamedState(&c, &size) : NULL;
		if (data && c < rbGoneFrom[seat]) {
			free(data);
			data = NULL;
		}
		if (!data) {
			pthread_mutex_lock(&rbLock);
			rbCli[i].wantJoin = true; /* 次のフレームでもう一度 */
			pthread_mutex_unlock(&rbLock);
			continue;
		}
		pthread_mutex_lock(&rbLock);
		uint32_t from = rbNext[seat];  /* ここからは本人のボタンを待つ */
		rbGone[seat] = false;
		rbCli[i].player = seat;
		rbCli[i].udpKnown = false;
		for (int p = 0; p < RB_MAXP; ++p) rbCli[i].ack[p] = c;
		uint32_t token = rbCli[i].token;
		pthread_mutex_unlock(&rbLock);
		uint8_t m[5];
		m[0] = (uint8_t) seat;
		rbPut32(m + 1, token);
		uint8_t h[RB_HDR];
		rbStateHeader(h, c, core->rtc.value, 2);
		rbPut32(h + 24, from);
		rbTcpSendTo(i, 'P', m, sizeof(m), NULL, 0);
		rbTcpSendTo(i, 'S', h, sizeof(h), data, size);
		free(data);
		LOGI("ロールバック通信：観戦の人が %dP として入りました", seat + 1);
	}
}

/* 観戦：空いた席に入りたいと 1P に頼む */
static void rbRequestJoin(void) {
	if (!rbActive || rbMe >= 0) return;
	atomic_store(&rbJoinRefused, false);
	rbTcpSendTo(-1, 'J', NULL, 0, NULL, 0);
}

/* 1 フレーム（runOneFrame から呼ばれる）。動かさなかったら false */
static bool rbRunFrame(unsigned localKeys) {
	if (rbRole != 0 && atomic_load(&rbDisconnected) && rbSynced) {
		rbSynced = false;
		atomic_store(&rbAcceptInputs, false);
		LOGI("ロールバック通信：ひとりで続けます");
	}
	if (rbRole == 0 && rbSynced && rbHostCountPlaying() == 0) {
		rbSynced = false;
		atomic_store(&rbAcceptInputs, false);
		atomic_store(&rbHostStarted, false);
		LOGI("ロールバック通信：誰もいなくなったので、ひとりで続けます");
	}
	if (rbRole != 0) {
		if (rbGuestApplyIncoming() && !rbSynced) {
			return false;
		}
		if (!rbSynced) {
			return false; /* 1P の状態が届くまで止まっている */
		}
		if (rbMe < 0) {
			return rbSpectatorFrame();
		}
	} else if (!rbSynced) {
		if (rbHostCountReadyPlayers() >= rbPlayers - 1 && rbEnsureStates()) {
			rbHostSendInitial();
		}
		if (!rbSynced) {
			core->setKeys(core, (uint16_t) localKeys);
			core->runFrame(core);
			return true;
		}
	}
	if (!rbEnsureStates()) return false;
	if (rbRole == 0) {
		rbHostResync();
	}

	uint32_t F = rbFrame;
	/* 0. 入力の遅れを往復時間と揺れから決める（自分の分だけ。ほかの人に知らせる必要はない） */
	if (rbDelayAuto && F % 120 == 60) rbAutoDelay();
	/* 1. 自分のボタンを「遅れ」の先のフレームに記録して送る */
	uint32_t target = F + (uint32_t) rbDelay;
	pthread_mutex_lock(&rbLock);
	if (target > rbNext[rbMe] && rbNext[rbMe] > 0 && target - rbNext[rbMe] < RB_INPUTS / 4) {
		/* 遅れを増やした：間のフレームは直前のボタンのまま */
		uint16_t last = rbIn[rbMe][(rbNext[rbMe] - 1) & (RB_INPUTS - 1)];
		while (rbNext[rbMe] < target) {
			rbIn[rbMe][rbNext[rbMe] & (RB_INPUTS - 1)] = last;
			++rbNext[rbMe];
		}
	}
	if (target >= rbNext[rbMe]) {
		/* 一度送ったボタンは変えない（待っていて同じフレームをもう一度通るときのため） */
		rbIn[rbMe][target & (RB_INPUTS - 1)] = (uint16_t) localKeys;
		rbNext[rbMe] = target + 1;
	}
	if (rbRole == 0) {
		/* 抜けた人の分は「何も押していない」を 1P が決めて配る */
		for (int p = 1; p < rbNumP; ++p) {
			if (!rbGone[p]) continue;
			while (rbNext[p] <= target) {
				rbIn[p][rbNext[p] & (RB_INPUTS - 1)] = 0;
				++rbNext[p];
			}
		}
	}
	pthread_mutex_unlock(&rbLock);
	if (rbRole == 0) rbHostSendAll(-1);
	else rbGuestSend();

	/* 2. ほかの人より進みすぎたら待つ */
	int64_t waitUntil = nowNs() + 12000000LL;
	uint32_t minNext;
	for (;;) {
		minNext = 0xFFFFFFFFu;
		pthread_mutex_lock(&rbLock);
		for (int p = 0; p < rbNumP; ++p) {
			if (p != rbMe && rbNext[p] < minNext) minNext = rbNext[p];
		}
		if (minNext == 0xFFFFFFFFu) minNext = F + 1;
		if (F < minNext + (uint32_t) rbMaxRollback || !atomic_load(&running) || atomic_load(&paused) || nowNs() > waitUntil) {
			pthread_mutex_unlock(&rbLock);
			break;
		}
		/* 第29弾：届くまで眠り、届いたらすぐ起きる（念のため 0.5ms で見直す） */
		struct timespec ts;
		clock_gettime(CLOCK_REALTIME, &ts);
		ts.tv_nsec += 500000;
		if (ts.tv_nsec >= 1000000000L) {
			ts.tv_nsec -= 1000000000L;
			ts.tv_sec += 1;
		}
		pthread_cond_timedwait(&rbArrive, &rbLock, &ts);
		pthread_mutex_unlock(&rbLock);
	}
	if (F >= minNext + (uint32_t) rbMaxRollback) {
		atomic_fetch_add(&rbStalls, 1);
		rbStallFill();
		return false;
	}
	/* 少しだけ先に進んでいるなら、ときどき 1 フレーム待って足並みをそろえる */
	int pingFrames = atomic_load(&rbPingUs) / 16742;
	/* 第29弾：GGPO と同じ「時間合わせ」：相手より進んでいる量（フレーム）をならして見て、
	 *   1 フレームまるごと止める代わりに、毎フレーム少しだけ（最大 1ms）ゆっくりにする。
	 *   止まって見えず、音も途切れにくく、巻き戻しも減る。大きくずれたときだけ、今までどおり 1 フレーム待つ。 */
	if (atomic_load(&rbTimeSync)) {
		double adv = (double) F - ((double) minNext + pingFrames / 2.0 + rbDelay);
		rbAdvAvg = rbAdvAvg * 0.9 + adv * 0.1;
		if (rbAdvAvg > 0.5) {
			int64_t extra = (int64_t) ((rbAdvAvg - 0.5) * 1000000.0); /* 1 フレーム進みすぎ → 0.5ms */
			if (extra > 1000000) extra = 1000000;
			struct timespec ts = { 0, (long) extra };
			nanosleep(&ts, NULL);
		}
		if (minNext + 4 + (uint32_t) (pingFrames / 2) + (uint32_t) rbDelay < F && (rbPaceToggle++ & 3) == 0) {
			atomic_fetch_add(&rbStalls, 1);
			rbStallFill();
			return false;
		}
	} else if (minNext + 2 + (uint32_t) (pingFrames / 2) + (uint32_t) rbDelay < F && (rbPaceToggle++ & 3) == 0) {
		atomic_fetch_add(&rbStalls, 1);
		rbStallFill();
		return false;
	}

#ifdef MGBA_TEST_HOST
	if (getenv("RBDEBUG") && F % 30 == 0) printf("[%d] F=%u min=%u ping=%d stalls=%u\n", rbMe, F, minNext, atomic_load(&rbPingUs), atomic_load(&rbStalls));
#endif
	/* 3. 予想が外れていたら巻き戻す */
	rbSnapshotInputs();
	minNext = 0xFFFFFFFFu;
	uint32_t maxNext = 0;
	for (int p = 0; p < rbNumP; ++p) {
		if (p == rbMe) continue;
		if (rbCopyNext[p] < minNext) minNext = rbCopyNext[p];
		if (rbCopyNext[p] > maxNext) maxNext = rbCopyNext[p];
	}
	if (minNext == 0xFFFFFFFFu) minNext = maxNext = F;
	uint32_t upto = maxNext < F ? maxNext : F;
	for (uint32_t f = rbConfirmed; f < upto; ++f) {
		bool wrong = false;
		for (int p = 0; p < rbNumP && !wrong; ++p) {
			if (p == rbMe || f >= rbCopyNext[p]) continue;
			if (rbUsed[p][f & (RB_INPUTS - 1)] != rbCopyIn[p][f & (RB_INPUTS - 1)]) wrong = true;
		}
		if (wrong) {
			rbResimulate(f, rbCopyIn, rbCopyNext);
			break;
		}
	}
	uint32_t known = minNext < F ? minNext : F;
	if (known > rbConfirmed) rbConfirmed = known;

	/* 1P：観戦の人に確定した分を送る */
	if (rbRole == 0) {
		rbHostFeedSpectators();
		rbHostProcessJoins();
	}

	/* 4. このフレームを動かす（未着のボタンは、最後に届いたものと同じと予想） */
	uint16_t in[RB_MAXP];
	rbInputsFor(F, in, rbCopyIn, rbCopyNext);
	rbStep(F, in, false);
	rbFrame = F + 1;

	/* 5. ときどきずれを確かめる */
	rbCheckDesync();
	return true;
}

static bool rbStart(int role, const char* addr, int port) {
	rbRole = role;
	snprintf(rbAddr, sizeof(rbAddr), "%s", addr ? addr : "");
	rbPort = port > 0 ? port : RB_PORT_DEFAULT;
	if (rbDelay < 0) rbDelay = 0;
	if (rbDelay > 8) rbDelay = 8;
	if (rbMaxRollback < 1) rbMaxRollback = 1;
	if (rbMaxRollback > RB_RING - 4) rbMaxRollback = RB_RING - 4;
	if (rbPlayers < 2) rbPlayers = 2;
	if (rbPlayers > RB_MAXP) rbPlayers = RB_MAXP;
	if (rbSaveStride < 1) rbSaveStride = 1;
	if (rbSaveStride > 4) rbSaveStride = 4;
	if (rbLinkRom[0]) {
		/* 通信ケーブル：2 人だけ・観戦なし */
		if (role == 2 || !rbLinkPrepare(role)) {
			LOGE("ロールバック通信：通信ケーブルの用意ができませんでした（GB・GBC のゲームどうしだけ使えます）");
		}
		rbPlayers = 2;
	}
	rbNumP = rbPlayers;
	rbMe = role == 0 ? 0 : role == 1 ? 1 : -1;
	rbDelayLowCount = 0;
	rbPendingMe = -1;
	atomic_store(&rbJitterUs, 0);
	rbToken = 0;
	rbSynced = false;
	rbSpectFeed = false;
	for (int i = 0; i < RB_MAXC; ++i) {
		memset(&rbCli[i], 0, sizeof(rbCli[i]));
		rbCli[i].fd = -1;
	}
	memset(rbGone, 0, sizeof(rbGone));
	atomic_store(&rbHostStarted, false);
	atomic_store(&rbConnected, 0);
	atomic_store(&rbAcceptInputs, false);
	atomic_store(&rbDisconnected, false);
	atomic_store(&rbRollbacks, 0);
	atomic_store(&rbRolledFrames, 0);
	atomic_store(&rbStalls, 0);
	atomic_store(&rbDesyncs, 0);
	atomic_store(&rbMaxRolled, 0);
	atomic_store(&rbPingUs, 0);
	atomic_store(&rbRunning, true);
	if (pthread_create(&rbThread, NULL, rbMain, NULL) != 0) {
		atomic_store(&rbRunning, false);
		return false;
	}
	rbThreadStarted = true;
	rbActive = true;
	{ extern int mgbaAndroidClockPct; mgbaAndroidClockPct = 100; } /* オーバークロックの端数は状態に残らないので、2 台がずれないよう使わない */
	return true;
}

static void rbStop(void) {
	if (!rbActive) return;
	atomic_store(&rbRunning, false);
	if (rbThreadStarted) {
		pthread_join(rbThread, NULL);
		rbThreadStarted = false;
	}
	for (int i = 0; i < RB_RING; ++i) {
		free(rbStates[i]);
		rbStates[i] = NULL;
	}
	rbStateSize = 0;
	pthread_mutex_lock(&rbLock);
	free(rbIncoming);
	rbIncoming = NULL;
	free(rbGuestBlob);
	rbGuestBlob = NULL;
	pthread_mutex_unlock(&rbLock);
	rbLinkStop();
	rbSynced = false;
	rbActive = false;
}

#endif
