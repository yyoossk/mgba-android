/*
 * mGBA for Android - BGB の通信ケーブルのやり方（BGB link protocol 1.4）で、ほかのエミュレーターとつなぐ（第25弾）
 *   BGB・SameBoy（の一部の版）・Emulicious など、このやり方に対応したパソコンのエミュレーターと GB の通信ケーブルでつなぐ。
 *   設定「BGB の通信（相手）」：「アドレス:ポート」なら相手につなぐ、「:ポート」なら待ち受ける（ふつうは 8765）。
 *   compat3.c から #include される。
 *
 *   1 つの合図は 8 バイト：b1（種類）・b2・b3・b4・i1（時刻。2MiHz の数）
 *     1 = 版（1.4）、104 = 親が送る（b2 = 値、b3 = SC）、105 = 子の返事（b2 = 値）、
 *     106 = 時刻合わせ（b2 = 0）／子の準備ができていない（b2 = 1）、108 = 状態、109 = 切る
 */
#ifndef BGB_C_INCLUDED
#define BGB_C_INCLUDED

#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <fcntl.h>
#include <poll.h>
#include <errno.h>
#include <unistd.h>

static char bgbTarget[160];        /* 設定 */
static int bgbListenFd = -1;
static int bgbFd = -1;
static bool bgbActive = false;
static bool bgbGreeted = false;    /* 相手の版を受け取った */
static uint32_t bgbTime = 0;       /* こちらの時刻（2MiHz の数） */
static struct GBSIODriver bgbDriver;

static void bgbClose(void) {
	if (bgbFd >= 0) close(bgbFd);
	bgbFd = -1;
	bgbGreeted = false;
}

/* 送信の詰まり対策：bgbFd はブロッキングのままなので、読まない相手が送信
 * バッファを満たすと単発 send が戻らず、エミュレーションスレッドが無期限に
 * 止まる。受信側（bgbRecv）と同じ流儀で、poll で送信可能を待ってから
 * MSG_DONTWAIT で送り、進みが BGB_SEND_STALL_MS の間まったく無ければ
 * 未送信として戻る（切断はしない。bgbRecv がストール時に未受信として返す
 * 扱いと同じ）。1 包み 8 バイト固定で進みは最大 7 回しか起きないため、
 * 少しずつ読む相手でも全体の待ちはストール上限×8 回分で bounded になる。
 * 途中まで送れた後に止まった場合は、包みの途中までが相手に届いているため
 * 未送信にはできず、従来どおり切断扱いにする。fd 自体はブロッキングのまま
 * 変えない。少しずつでも送れている間は待ち続けるので、正規の相手の挙動は
 * 変わらない。 */
#define BGB_SEND_STALL_MS 1000

static bool bgbSend(uint8_t b1, uint8_t b2, uint8_t b3, uint8_t b4, uint32_t i1) {
	if (bgbFd < 0) return false;
	uint8_t p[8] = { b1, b2, b3, b4, (uint8_t) i1, (uint8_t) (i1 >> 8), (uint8_t) (i1 >> 16), (uint8_t) (i1 >> 24) };
	struct pollfd pf = { .fd = bgbFd, .events = POLLOUT };
	int64_t lastProgress = nowNs();
	size_t sent = 0;
	while (sent < 8) {
		int64_t leftMs = BGB_SEND_STALL_MS - (nowNs() - lastProgress) / 1000000;
		if (leftMs <= 0) break;
		int r = poll(&pf, 1, (int) leftMs);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) break;
		ssize_t n = send(bgbFd, p + sent, 8 - sent, MSG_NOSIGNAL | MSG_DONTWAIT);
		if (n <= 0) {
			if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
			LOGI("BGB の通信が切れました");
			bgbClose();
			return false;
		}
		sent += (size_t) n;
		lastProgress = nowNs();
	}
	if (sent == 8) return true;
	if (sent > 0) {
		/* 途中まで届いている：包みの境界がずれるため切断扱い */
		LOGI("BGB の通信が切れました");
		bgbClose();
	}
	return false;
}

static void bgbHello(void) {
	int one = 1;
	setsockopt(bgbFd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
	bgbSend(1, 1, 4, 0, 0);          /* 版 1.4 */
	bgbSend(108, 1, 0, 0, 0);        /* 状態：動いている */
}

/* 1 つ受け取る。timeoutMs のあいだ待つ（0 = 待たない）。届いたら true。
 * データ側ソケットはブロッキングのままなので、相手が 8 バイトの一部だけ送って
 * 無言で接続を保つと recv で無期限に止まってしまう。SO_RCVTIMEO の前例は
 * コードベース内に無いため poll の流儀に合わせ、進みが BGB_RECV_STALL_MS の間
 * まったく無ければ、切断はせず未受信として返す（従来の EAGAIN 抜けと同じ扱い）。
 * 少しずつでも届いている間は待ち続けるので、正規の相手の挙動は変わらない。
 * さらに、timeoutMs が正のときは 1 回の呼び出し全体が timeoutMs を超えない
 * （呼び出し側の期限が総量の上限）。ストール判定だけだと、相手が 1 バイト
 * 送って以降 1000ms 未満の間隔で少しずつ送れば、bgbDrvWriteSC の設計期限
 * 150ms に対して 1 回の bgbRecv が最大約 7.15 秒戻らなかった。timeoutMs = 0
 * （bgbPoll の「待たない」呼び出し）には呼び出し側の期限が無いため、従来どおり
 * ストール判定だけが上限になる。 */
#define BGB_RECV_STALL_MS 1000

static bool bgbRecv(uint8_t p[8], int timeoutMs) {
	if (bgbFd < 0) return false;
	struct pollfd pf = { .fd = bgbFd, .events = POLLIN };
	int64_t startNs = nowNs();
	if (poll(&pf, 1, timeoutMs) <= 0) return false;
	int64_t lastProgress = nowNs();
	size_t got = 0;
	while (got < 8) {
		int64_t leftMs = BGB_RECV_STALL_MS - (nowNs() - lastProgress) / 1000000;
		if (timeoutMs > 0) {
			int64_t totalLeftMs = timeoutMs - (nowNs() - startNs) / 1000000;
			if (totalLeftMs < leftMs) leftMs = totalLeftMs;
		}
		if (leftMs <= 0) break;
		int r = poll(&pf, 1, (int) leftMs);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) break;
		ssize_t n = recv(bgbFd, p + got, 8 - got, 0);
		if (n <= 0) {
			if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
			LOGI("BGB の通信が切れました");
			bgbClose();
			return false;
		}
		got += (size_t) n;
		lastProgress = nowNs();
	}
	return got == 8;
}

/* 親から送られてきた（こちらは子）：受ける準備ができていれば交換し、なければ「まだ」と返す */
static void bgbOnSync1(struct GB* gb, uint8_t value) {
	uint8_t sc = gb->memory.io[GB_REG_SC];
	if (GBRegisterSCIsEnable(sc) && !GBRegisterSCIsShiftClock(sc)) {
		bgbSend(105, gb->memory.io[GB_REG_SB], 0x80, 0, 0);
		gb->memory.io[GB_REG_SB] = value;
		gb->memory.io[GB_REG_SC] = GBRegisterSCClearEnable(sc);
		gb->memory.io[GB_REG_IF] |= (1 << GB_IRQ_SIO);
		GBUpdateIRQs(gb);
	} else {
		bgbSend(106, 1, 0, 0, 0);
	}
}

/* 届いたものを処理する。親として返事を待っているときは、その返事を返す（-1 = まだ） */
static int bgbHandle(struct GB* gb, const uint8_t p[8]) {
	switch (p[0]) {
	case 1:
		if (p[1] != 1 || p[2] != 4) {
			LOGI("BGB の通信：版が違います（%d.%d）", p[1], p[2]);
			bgbClose();
			return -1;
		}
		bgbGreeted = true;
		LOGI("BGB の通信でつながりました");
		break;
	case 104:
		bgbOnSync1(gb, p[1]);
		break;
	case 105:
		return p[1];
	case 106:
		if (p[1] == 1) return 0x1FF; /* 子の準備ができていない：0xFF を受け取ったことにする */
		break;
	case 108:
		if (!(p[1] & 1)) {
			/* 相手が止まっている：こちらは止めない（返事が来なければ 0xFF） */
		}
		break;
	case 109:
		LOGI("BGB の通信：相手が切りました");
		bgbClose();
		break;
	default:
		break; /* 101（ボタン）などは使わない */
	}
	return -1;
}

static void bgbAccept(void) {
	if (bgbFd >= 0 || bgbListenFd < 0) return;
	int fd = accept(bgbListenFd, NULL, NULL);
	if (fd < 0) return;
	bgbFd = fd;
	LOGI("BGB の通信：相手がつないできました");
	bgbHello();
}

/* 毎フレーム：つなぐ・届いたものを処理・時刻を知らせる */
static void bgbPoll(void) {
	if (!bgbActive || core->platform(core) != mPLATFORM_GB) return;
	struct GB* gb = core->board;
	bgbAccept();
	uint8_t p[8];
	for (int i = 0; i < 64 && bgbRecv(p, 0); ++i) {
		bgbHandle(gb, p);
	}
	bgbTime += 35112; /* 1 フレーム分（2MiHz） */
	if (bgbFd >= 0 && bgbGreeted) bgbSend(106, 0, 0, 0, bgbTime & 0x7FFFFFFF);
}

static bool bgbDrvInit(struct GBSIODriver* d) { (void) d; return true; }
static void bgbDrvDeinit(struct GBSIODriver* d) { (void) d; }
static void bgbDrvWriteSB(struct GBSIODriver* d, uint8_t v) { (void) d; (void) v; }

static uint8_t bgbDrvWriteSC(struct GBSIODriver* d, uint8_t sc) {
	struct GB* gb = d->p->p;
	if (!GBRegisterSCIsEnable(sc) || !GBRegisterSCIsShiftClock(sc)) {
		return sc; /* 子として待つ：親から届いたとき（bgbPoll）に交換する */
	}
	/* 親として送り、返事を待つ（最大 150ms。来なければ 0xFF） */
	d->p->pendingSB = 0xFF;
	if (bgbFd < 0 || !bgbGreeted) return sc;
	if (!bgbSend(104, gb->memory.io[GB_REG_SB], (uint8_t) (sc | 0x80), 0, bgbTime & 0x7FFFFFFF)) return sc;
	int64_t until = nowNs() + 150000000LL;
	uint8_t p[8];
	while (bgbFd >= 0) {
		int64_t left = (until - nowNs()) / 1000000;
		if (left <= 0) break;
		if (!bgbRecv(p, (int) left)) continue;
		int r = bgbHandle(gb, p);
		if (r >= 0) {
			d->p->pendingSB = (uint8_t) (r & 0xFF);
			break;
		}
	}
	return sc;
}

static bool bgbStart(void) {
	if (!bgbTarget[0] || core->platform(core) != mPLATFORM_GB) return false;
	char host[128] = { 0 };
	int port = 8765;
	const char* colon = strrchr(bgbTarget, ':');
	if (colon) {
		size_t n = (size_t) (colon - bgbTarget);
		if (n >= sizeof(host)) n = sizeof(host) - 1;
		memcpy(host, bgbTarget, n);
		port = atoi(colon + 1);
	} else {
		snprintf(host, sizeof(host), "%s", bgbTarget);
	}
	if (port <= 0 || port > 65535) port = 8765;
	if (!host[0]) {
		/* 待ち受ける */
		bgbListenFd = socket(AF_INET, SOCK_STREAM, 0);
		if (bgbListenFd < 0) return false;
		int one = 1;
		setsockopt(bgbListenFd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
		struct sockaddr_in a = { .sin_family = AF_INET, .sin_port = htons((uint16_t) port), .sin_addr.s_addr = htonl(INADDR_ANY) };
		if (bind(bgbListenFd, (struct sockaddr*) &a, sizeof(a)) < 0 || listen(bgbListenFd, 1) < 0) {
			LOGI("BGB の通信：ポート %d で待ち受けられませんでした", port);
			close(bgbListenFd);
			bgbListenFd = -1;
			return false;
		}
		fcntl(bgbListenFd, F_SETFL, fcntl(bgbListenFd, F_GETFL) | O_NONBLOCK);
		LOGI("BGB の通信：ポート %d で待ち受けています", port);
	} else {
		struct addrinfo hints, *res = NULL;
		memset(&hints, 0, sizeof(hints));
		hints.ai_family = AF_UNSPEC;
		hints.ai_socktype = SOCK_STREAM;
		char ps[8];
		snprintf(ps, sizeof(ps), "%d", port);
		if (getaddrinfo(host, ps, &hints, &res) != 0 || !res) {
			LOGI("BGB の通信：%s が見つかりませんでした", host);
			return false;
		}
		int fd = socket(res->ai_family, SOCK_STREAM, 0);
		if (fd < 0 || connect(fd, res->ai_addr, res->ai_addrlen) < 0) {
			LOGI("BGB の通信：%s:%d につなげませんでした", host, port);
			if (fd >= 0) close(fd);
			freeaddrinfo(res);
			return false;
		}
		freeaddrinfo(res);
		bgbFd = fd;
		bgbHello();
	}
	struct GB* gb = core->board;
	memset(&bgbDriver, 0, sizeof(bgbDriver));
	bgbDriver.init = bgbDrvInit;
	bgbDriver.deinit = bgbDrvDeinit;
	bgbDriver.writeSB = bgbDrvWriteSB;
	bgbDriver.writeSC = bgbDrvWriteSC;
	GBSIOSetDriver(&gb->sio, &bgbDriver);
	bgbActive = true;
	bgbTime = 0;
	runAhead = 0; /* 先読みで同じ値を 2 回送らないようにする */
	return true;
}

static void bgbStop(void) {
	if (bgbFd >= 0) bgbSend(109, 0, 0, 0, 0);
	bgbClose();
	if (bgbListenFd >= 0) close(bgbListenFd);
	bgbListenFd = -1;
	bgbActive = false;
}

#endif
