/*
 * mGBA for Android - 通信ケーブル（Wi-Fi・中継サーバー・UDP）。mgba_jni.c から #include する
 *
 *   部屋を作る側（ホスト）が 1P（ID 0）。入る側は ID 1〜3（GBA マルチプレイは 4 人まで、GB は 2 人）。
 *   つなぎ方：
 *     0 = TCP で直接（同じ Wi-Fi。Wi-Fi Direct・Bluetooth もアプリ側でこの形につなぐ）
 *     1 = UDP で直接（届かなかったら送り直す。少しだけ速い）
 *     2 = 中継サーバー経由（インターネット越し。tools/relay_server.py）
 *   通信の種類：
 *     GB / GBC        ：シリアル通信。子が「受ける準備ができた値」を先に送っておき（先回り）、
 *                       親はそれがあれば待たずに送る。なければ返事を待つ
 *     GBA マルチプレイ：親（ホスト）が全員に送り、全員の値を集めてから全員に配る
 *     GBA ノーマル    ：8 / 32 ビット。送る側が相手の値をもらう
 *   メッセージ（12 バイト）：[種類][番号][送り主][宛先][値 4 バイト][通し番号 2 バイト][予備 2 バイト]
 */

#ifndef NET_C_INCLUDED
#define NET_C_INCLUDED

/* 開発版の名前に合わせる定義は mgba_jni.c（ノーマルモードの共通の読み書きの前） */

#define NET_PORT_DEFAULT 7777
#define NET_MAX_PEERS 4
#define NET_MSG_SIZE 12

enum {
	NM_ASSIGN = 'I',     /* ホスト → 入った人：あなたの ID */
	NM_HELLO = 'H',      /* 中継サーバー・UDP：あいさつ */
	NM_JOIN = 'J',       /* 中継サーバー → ホスト：ID n の人が入った */
	NM_LEAVE = 'L',      /* 中継サーバー → ホスト：ID n の人が抜けた */
	NM_ACK = 'K',        /* UDP：受け取った */
	NM_GB_READY = 'S',   /* GB：子として受ける準備ができた（値つき） */
	NM_GB_XFER = 'X',    /* GB：親として送る（返事がほしい） */
	NM_GB_XFER_USE = 'Y',/* GB：親として送る（先回りの値を使ったので返事はいらない） */
	NM_GB_REPLY = 'R',
	NM_MULTI_XFER = 'M', /* GBA マルチ：ホスト → 全員 */
	NM_MULTI_REPLY = 'N',
	NM_MULTI_FINAL_A = 'F', /* GBA マルチ：全員の値（0・1 番） */
	NM_MULTI_FINAL_B = 'G', /* GBA マルチ：全員の値（2・3 番） */
	NM_NORMAL_XFER = 'O',
	NM_NORMAL_REPLY = 'P',
	NM_MULTI_ANNOUNCE = 'A', /* GBA マルチ（先回り）：入る側 → ホスト：次に送る値 */
	NM_PING = 'Q',       /* 往復の時間を測る（値 = 送った時刻） */
	NM_PONG = 'W',
	NM_ENDPOINT = 'E',   /* 中継サーバー（UDP）→ 相手の住所（値 = IPv4、通し番号 = ポート） */
	NM_PUNCH = 'Z',      /* 穴あけ：相手のルーターを通れるようにする空の送信 */
	NM_UART = 'T',       /* GBA の UART モード：1 バイト */
};

/* つなぎ方 */
#define NET_T_TCP 0
#define NET_T_UDP 1
#define NET_T_RELAY 2
#define NET_T_AUTO 3   /* 自動：入る側が UDP を試して、だめなら TCP */
#define NET_T_PUNCH 4  /* 穴あけ：中継サーバーで住所を交換して、あとは直接 UDP */

struct NetMsg {
	uint8_t type, seq, from, to;
	uint32_t value;
	uint16_t id;
};

static void netEncode(const struct NetMsg* m, uint8_t* b) {
	b[0] = m->type;
	b[1] = m->seq;
	b[2] = m->from;
	b[3] = m->to;
	b[4] = (uint8_t) m->value;
	b[5] = (uint8_t) (m->value >> 8);
	b[6] = (uint8_t) (m->value >> 16);
	b[7] = (uint8_t) (m->value >> 24);
	b[8] = (uint8_t) m->id;
	b[9] = (uint8_t) (m->id >> 8);
	b[10] = b[11] = 0;
}

static void netDecode(const uint8_t* b, struct NetMsg* m) {
	m->type = b[0];
	m->seq = b[1];
	m->from = b[2];
	m->to = b[3];
	m->value = (uint32_t) b[4] | ((uint32_t) b[5] << 8) | ((uint32_t) b[6] << 16) | ((uint32_t) b[7] << 24);
	m->id = (uint16_t) (b[8] | (b[9] << 8));
}

/* ---------- 状態 ---------- */
static int netRole = 0;          /* 0 = 部屋を作る、1 = 入る */
static int netTransport = 0;     /* 0 = TCP、1 = UDP、2 = 中継 */
static uint32_t netRoom = 0;     /* 中継サーバーの部屋番号 */
static bool netSpeculate = true; /* GB の先回り */
static bool netMultiSpeculate = false; /* GBA マルチの先回り（実験的） */
static bool netPunch = false;    /* 穴あけで直接つないでいる（netTransport は UDP として動く） */
static int netAskedTransport = 0;  /* 選ばれたつなぎ方（自動・穴あけを含む） */
typedef struct sockaddr_storage NetAddr;
static socklen_t netAddrLen(const NetAddr* a);
static NetAddr netRelayAddr; /* 穴あけ：中継サーバー（UDP） */
static bool netRelayAddrOk = false;
static bool netEndpointKnown = false; /* 穴あけ（入る側）：ホストの住所が分かった */
static NetAddr netPunchTargets[NET_MAX_PEERS]; /* 穴あけ（ホスト）：まだ入ってきていない相手 */
static bool netPunchTargetUsed[NET_MAX_PEERS];
static atomic_int netPingUs[NET_MAX_PEERS]; /* 往復の時間（マイクロ秒、なめらかにした値）。0 = まだ */
static atomic_int netJitterUs[NET_MAX_PEERS]; /* 往復の時間の揺れ（マイクロ秒） */

/* UDP：届いていないものを送り直すまでの時間（往復＋揺れの 4 倍。8〜150ms） */
static int64_t netResendAfterNs(int to) {
	if (to < 0 || to >= NET_MAX_PEERS) return 30000000LL;
	int p = atomic_load(&netPingUs[to]);
	if (p <= 0) return 30000000LL;
	int64_t t = ((int64_t) p + 4LL * atomic_load(&netJitterUs[to])) * 1000LL;
	if (t < 8000000LL) t = 8000000LL;
	if (t > 150000000LL) t = 150000000LL;
	return t;
}
static int netAutoProbeUs = -1;      /* 自動：UDP で測った往復の時間（-1 = だめだった） */
static char netAddr[128];
static int netPort = NET_PORT_DEFAULT;
static atomic_int netMyId = 0;

struct NetPeer {
	bool used;
	int fd;                  /* TCP 直接のとき */
	NetAddr addr; /* UDP のとき */
	int64_t lastSeen;
};
static struct NetPeer netPeers[NET_MAX_PEERS];
static int netMainFd = -1;   /* 入る側の TCP・中継・UDP のソケット */
static int netListenFd = -1; /* ホストの TCP 待ち受け */
static bool netMainDgram = false; /* netMainFd が UDP */
static pthread_mutex_t netSendLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t netLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_t netThread;
static bool netThreadStarted = false;
static atomic_bool netRunning = false;
static atomic_uint netExchanges = 0;
static uint16_t netNextId = 1;

/* 受け取ったメッセージ（エミュレーションのスレッドで処理する） */
#define NET_QUEUE 128
static struct NetMsg netQueue[NET_QUEUE];
static unsigned netQHead = 0, netQTail = 0;
static pthread_cond_t netArrive = PTHREAD_COND_INITIALIZER; /* 第29弾：メッセージが届いたら知らせる */

/* UDP：届いたか分からないメッセージ（送り直す） */
#define NET_PENDING 64
struct NetPending {
	bool used;
	int to;
	struct NetMsg msg;
	int64_t sentAt;
	int64_t firstAt;
};
static struct NetPending netPending[NET_PENDING];
/* UDP：同じメッセージを 2 回処理しないよう、最近の通し番号を覚える */
static uint16_t netSeen[NET_MAX_PEERS][64];
static unsigned netSeenPos[NET_MAX_PEERS];

static int netPeerOf(void) {
	/* 1 対 1 の通信（GB・GBA ノーマル）の相手 */
	return atomic_load(&netMyId) == 0 ? 1 : 0;
}

static int netConnectedCount(void) {
	int n = 0;
	pthread_mutex_lock(&netLock);
	for (int i = 0; i < NET_MAX_PEERS; ++i) {
		if (i != atomic_load(&netMyId) && netPeers[i].used) {
			++n;
		}
	}
	pthread_mutex_unlock(&netLock);
	return n;
}

static bool netPeerConnected(int id) {
	pthread_mutex_lock(&netLock);
	bool c = id >= 0 && id < NET_MAX_PEERS && netPeers[id].used;
	pthread_mutex_unlock(&netLock);
	return c;
}

/* 第28弾：Wi-Fi とモバイル回線の両方から送る（片方が途切れても、もう片方で届く）
 *   Kotlin がモバイル回線の Network を見つけたら、その番号（getNetworkHandle）を渡す。
 *   2 本目の UDP のソケットをモバイル回線に結び、UDP で送るものを同じ相手へもう一度送る。
 *   受け取る側は通し番号で 2 回目を捨てる（netSeen）。 */
static atomic_bool netDualPath = false;   /* 設定 */
static atomic_llong netCellHandle = 0;   /* モバイル回線（0 = なし） */
static int netCellFd = -1;
static long long netCellBound = 0;

static void netCellClose(void) {
	if (netCellFd >= 0) close(netCellFd);
	netCellFd = -1;
	netCellBound = 0;
}

/* モバイル回線に結んだ UDP のソケットを作る（できなければ -1） */
static int netCellSocket(int fam, long long h) {
	static int (*setNet)(uint64_t, int) = NULL;
	static bool looked = false;
	if (!looked) {
		looked = true;
		void* lib = dlopen("libandroid.so", RTLD_NOW);
		if (lib) setNet = (int (*)(uint64_t, int)) dlsym(lib, "android_setsocknetwork");
	}
	if (!setNet || !h) return -1;
	int fd = socket(fam, SOCK_DGRAM, 0);
	if (fd < 0) return -1;
	if (setNet((uint64_t) h, fd) != 0) {
		close(fd);
		LOGE("モバイル回線にソケットを結べませんでした");
		atomic_store(&netCellHandle, 0);
		return -1;
	}
	int fl = fcntl(fd, F_GETFL, 0);
	fcntl(fd, F_SETFL, fl | O_NONBLOCK);
	return fd;
}

/* 通信のスレッドから呼ぶ：モバイル回線のソケットを用意する・片づける */
static void netCellUpdate(void) {
	long long h = atomic_load(&netCellHandle);
	if (!atomic_load(&netDualPath) || netTransport != 1 || netMainFd < 0 || h == 0) {
		pthread_mutex_lock(&netSendLock);
		netCellClose();
		pthread_mutex_unlock(&netSendLock);
		return;
	}
	if (netCellFd >= 0 && netCellBound == h) return;
	struct sockaddr_storage me;
	socklen_t ml = sizeof(me);
	int fam = AF_INET;
	if (getsockname(netMainFd, (struct sockaddr*) &me, &ml) == 0) fam = me.ss_family;
	int fd = netCellSocket(fam, h);
	if (fd < 0) return;
	pthread_mutex_lock(&netSendLock);
	netCellClose();
	netCellFd = fd;
	netCellBound = h;
	pthread_mutex_unlock(&netSendLock);
	LOGI("Wi-Fi とモバイル回線の両方から送ります");
}

/* ---------- 送る ---------- */
/* 送信の詰まり対策：TCP の相手が受信を止めると送信バッファが満ち、ブロッキング
 * send のままでは netSendLock を握ったまま無期限に止まり、通信スレッドと
 * netSend を呼ぶエミュレーションスレッドの双方が止まる。受信側（netReadMsg）と
 * 同じ流儀で、poll で送信可能を待ってから send し、進みが NET_SEND_STALL_MS の間
 * まったく無ければ諦める（戻り値は従来どおり呼び出し側で見ない）。send 自体にも
 * MSG_DONTWAIT を付ける：poll で送信可能を見た後でも、大きなブロッキング send は
 * 全量がバッファに入るまで戻らないことがあるため。fd 自体はブロッキングのまま
 * 変えない。少しずつでも送れている間は待ち続けるので、正規の相手の挙動は
 * 変わらない（ただし下記の 1 通全体の期限が上限になる）。 */
#define NET_SEND_STALL_MS 10000

/* 1 通全体の期限：進み基準のストール判定だけだと、相手がストール上限未満の
 * 間隔で少しずつ読み続ければ進み判定が延び続ける。受信側（NET_RECV_TOTAL_MS
 * 30000）と対称に、送信も 1 通全体に同じ 30 秒の上限を置く。netSendAllTcp の
 * 呼び出しは 1 通（固定 12 バイト）単位なので、期限は呼び出しごとに作る
 * （受信側 netReadMsg が 1 通ごとに startNs を取る形と同じ）。 */
#define NET_SEND_TOTAL_MS 30000

static void netSendAllTcp(int fd, const uint8_t* p, size_t len) {
	int64_t lastProgress = nowNs();
	int64_t startNs = lastProgress;
	while (len) {
		int64_t leftMs = NET_SEND_STALL_MS - (nowNs() - lastProgress) / 1000000;
		int64_t totalLeftMs = NET_SEND_TOTAL_MS - (nowNs() - startNs) / 1000000;
		if (totalLeftMs < leftMs) leftMs = totalLeftMs;
		if (leftMs <= 0) return;
		struct pollfd pf = { .fd = fd, .events = POLLOUT };
		int r = poll(&pf, 1, (int) leftMs);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) return;
		ssize_t n = send(fd, p, len, MSG_NOSIGNAL | MSG_DONTWAIT);
		if (n <= 0) {
			if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
			return;
		}
		p += n;
		len -= (size_t) n;
		lastProgress = nowNs();
	}
}

static void netRawSend(int to, const struct NetMsg* m) {
	uint8_t b[NET_MSG_SIZE];
	netEncode(m, b);
	pthread_mutex_lock(&netSendLock);
	if (netTransport == 1) {
		if (to >= 0 && to < NET_MAX_PEERS && netPeers[to].used && netMainFd >= 0) {
			sendto(netMainFd, b, sizeof(b), 0, (struct sockaddr*) &netPeers[to].addr, netAddrLen(&netPeers[to].addr));
			if (netCellFd >= 0) (void) sendto(netCellFd, b, sizeof(b), 0, (struct sockaddr*) &netPeers[to].addr, netAddrLen(&netPeers[to].addr));
		}
	} else if (netTransport == 2 || netRole == 1) {
		if (netMainFd >= 0) {
			netSendAllTcp(netMainFd, b, sizeof(b));
		}
	} else if (to >= 0 && to < NET_MAX_PEERS && netPeers[to].used && netPeers[to].fd >= 0) {
		netSendAllTcp(netPeers[to].fd, b, sizeof(b));
	}
	pthread_mutex_unlock(&netSendLock);
}

static atomic_bool netRedundant = true; /* 設定：UDP で同じものを 2 回送る */

static void netSend(int to, uint8_t type, uint8_t seq, uint32_t value) {
	struct NetMsg m = { .type = type, .seq = seq, .from = (uint8_t) atomic_load(&netMyId), .to = (uint8_t) to, .value = value };
	pthread_mutex_lock(&netLock);
	m.id = netNextId++;
	if (to < 0 || to >= NET_MAX_PEERS || !netPeers[to].used) {
		/* 相手がいない：送らない（あとで入ってきた人に古いものを送り直さないように） */
		pthread_mutex_unlock(&netLock);
		return;
	}
	if (netTransport == 1 && type != NM_ACK && type != NM_HELLO) {
		/* UDP：届いた返事（ACK）が来るまで送り直す */
		for (int i = 0; i < NET_PENDING; ++i) {
			if (!netPending[i].used) {
				netPending[i].used = true;
				netPending[i].to = to;
				netPending[i].msg = m;
				netPending[i].sentAt = netPending[i].firstAt = nowNs();
				break;
			}
		}
	}
	pthread_mutex_unlock(&netLock);
	netRawSend(to, &m);
	/* UDP：同じものをすぐもう 1 回送る（片方がなくなっても、送り直しを待たずに届く。受け取る側は同じ番号を捨てる） */
	if (netTransport == 1 && atomic_load(&netRedundant) && type != NM_ACK && type != NM_HELLO) {
		netRawSend(to, &m);
	}
}

/* ---------- つなぐ・切る ---------- */
static void netCloseAll(void) {
	pthread_mutex_lock(&netSendLock);
	pthread_mutex_lock(&netLock);
	for (int i = 0; i < NET_MAX_PEERS; ++i) {
		if (netPeers[i].used && netPeers[i].fd >= 0) {
			close(netPeers[i].fd);
		}
		netPeers[i].used = false;
		netPeers[i].fd = -1;
	}
	if (netMainFd >= 0) {
		close(netMainFd);
		netMainFd = -1;
	}
	netMainDgram = false;
	if (netListenFd >= 0) {
		close(netListenFd);
		netListenFd = -1;
	}
	memset(netPending, 0, sizeof(netPending));
	pthread_mutex_unlock(&netLock);
	pthread_mutex_unlock(&netSendLock);
}

static void netPeerLeft(int id) {
	pthread_mutex_lock(&netLock);
	if (id >= 0 && id < NET_MAX_PEERS && netPeers[id].used) {
		if (netPeers[id].fd >= 0 && netTransport == 0 && netRole == 0) {
			close(netPeers[id].fd);
		}
		netPeers[id].used = false;
		netPeers[id].fd = -1;
		atomic_store(&netPingUs[id], 0);
		atomic_store(&netJitterUs[id], 0);
		LOGI("通信相手（%dP）が抜けました", id + 1);
	}
	pthread_mutex_unlock(&netLock);
}

/* ---------- 住所（IPv4・IPv6 のどちらも入る） ---------- */
static bool netIpv6 = false; /* 設定：IPv6 も使う */

static socklen_t netAddrLen(const NetAddr* a) {
	return a->ss_family == AF_INET6 ? (socklen_t) sizeof(struct sockaddr_in6) : (socklen_t) sizeof(struct sockaddr_in);
}

/* IP だけ同じか */
static bool netIpEq(const NetAddr* a, const NetAddr* b) {
	if (a->ss_family != b->ss_family) return false;
	if (a->ss_family == AF_INET6) {
		return !memcmp(&((const struct sockaddr_in6*) a)->sin6_addr, &((const struct sockaddr_in6*) b)->sin6_addr, 16);
	}
	return ((const struct sockaddr_in*) a)->sin_addr.s_addr == ((const struct sockaddr_in*) b)->sin_addr.s_addr;
}

static uint16_t netAddrPort(const NetAddr* a) {
	return a->ss_family == AF_INET6 ? ((const struct sockaddr_in6*) a)->sin6_port : ((const struct sockaddr_in*) a)->sin_port;
}

/* IP とポートが同じか */
static bool netAddrEq(const NetAddr* a, const NetAddr* b) {
	return netIpEq(a, b) && netAddrPort(a) == netAddrPort(b);
}

static const char* netAddrStr(const NetAddr* a, char* buf, size_t n) {
	if (a->ss_family == AF_INET6) inet_ntop(AF_INET6, &((const struct sockaddr_in6*) a)->sin6_addr, buf, (socklen_t) n);
	else inet_ntop(AF_INET, &((const struct sockaddr_in*) a)->sin_addr, buf, (socklen_t) n);
	return buf;
}

/* 待ち受け用：どこからでも（IPv6 のときは IPv4 も受ける） */
/* 第27弾：通信の速さ優先の印（DSCP EF）と、送る側の入れ物を小さくする（たまって遅れないように） */
static bool netDscp = true;
static bool netSmallSndBuf = true;
static void netTune(int fd) {
	if (fd < 0) return;
	if (netDscp) {
		int tos = 0xB8; /* DSCP 46（EF：音声・ゲームなど遅れに弱いもの） */
		setsockopt(fd, IPPROTO_IP, IP_TOS, &tos, sizeof(tos));
#ifdef IPV6_TCLASS
		setsockopt(fd, IPPROTO_IPV6, IPV6_TCLASS, &tos, sizeof(tos));
#endif
#ifdef SO_PRIORITY
		int prio = 6;
		setsockopt(fd, SOL_SOCKET, SO_PRIORITY, &prio, sizeof(prio));
#endif
	}
	if (netSmallSndBuf) {
		int sz = 16384;
		setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sz, sizeof(sz));
	}
}

static int netListenSocket(int type, int port, NetAddr* out, bool v4only) {
	bool v6 = netIpv6 && !v4only;
	int fd = socket(v6 ? AF_INET6 : AF_INET, type, 0);
	if (fd < 0 && v6) {
		/* この端末・ネットワークでは IPv6 が使えない：IPv4 だけにする */
		v6 = false;
		fd = socket(AF_INET, type, 0);
	}
	if (fd < 0) return -1;
	int one = 1;
	setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
	netTune(fd);
	memset(out, 0, sizeof(*out));
	if (v6) {
		int zero = 0;
		setsockopt(fd, IPPROTO_IPV6, IPV6_V6ONLY, &zero, sizeof(zero));
		struct sockaddr_in6* a = (struct sockaddr_in6*) out;
		a->sin6_family = AF_INET6;
		a->sin6_addr = in6addr_any;
		a->sin6_port = htons((uint16_t) port);
	} else {
		struct sockaddr_in* a = (struct sockaddr_in*) out;
		a->sin_family = AF_INET;
		a->sin_addr.s_addr = htonl(INADDR_ANY);
		a->sin_port = htons((uint16_t) port);
	}
	return fd;
}

static bool netResolveEx(const char* host, int port, NetAddr* out, bool v4only) {
	struct addrinfo hints, *res = NULL;
	memset(&hints, 0, sizeof(hints));
	hints.ai_family = (netIpv6 && !v4only) ? AF_UNSPEC : AF_INET;
	char ps[8];
	snprintf(ps, sizeof(ps), "%d", port);
	if (getaddrinfo(host, ps, &hints, &res) != 0 || !res) {
		return false;
	}
	/* IPv6 を使うときは IPv6 の住所を先に選ぶ */
	struct addrinfo* pick = res;
	if (netIpv6 && !v4only) {
		for (struct addrinfo* r = res; r; r = r->ai_next) {
			if (r->ai_family == AF_INET6) { pick = r; break; }
		}
	}
	memset(out, 0, sizeof(*out));
	memcpy(out, pick->ai_addr, pick->ai_addrlen);
	freeaddrinfo(res);
	return true;
}

static bool netResolve(const char* host, int port, NetAddr* out) {
	return netResolveEx(host, port, out, false);
}

/* 第31弾：受け取ったら確認の返事（ACK）をすぐ返す（まとめて遅らせない）。受け取るたびに付け直す */
static bool netQuickAckOn = true; /* 設定 */
static void netQuickAck(int fd) {
#ifdef TCP_QUICKACK
	if (!netQuickAckOn || fd < 0) return;
	int one = 1;
	setsockopt(fd, IPPROTO_TCP, TCP_QUICKACK, &one, sizeof(one));
#else
	(void) fd;
#endif
}

static void netSetNoDelay(int fd) {
	int one = 1;
	setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
	netTune(fd);
	netQuickAck(fd);
}

/* 届いたメッセージを振り分ける（受け取り用スレッド） */
static void netPongReceived(int from, uint32_t sentUs) {
	if (from < 0 || from >= NET_MAX_PEERS) return;
	uint32_t rtt = (uint32_t) (nowNs() / 1000) - sentUs;
	if (rtt > 5000000u) return;
	int old = atomic_load(&netPingUs[from]);
	atomic_store(&netPingUs[from], old ? (old * 3 + (int) rtt) / 4 : (int) rtt);
	if (old) {
		int j = atomic_load(&netJitterUs[from]);
		int d = abs((int) rtt - old);
		atomic_store(&netJitterUs[from], j ? (j * 3 + d) / 4 : d);
	}
}

static bool netIsControl(uint8_t t) {
	return t == NM_ACK || t == NM_HELLO || t == NM_PING || t == NM_PONG || t == NM_ENDPOINT || t == NM_PUNCH;
}

static void netSendTo(const NetAddr* a, const struct NetMsg* m) {
	uint8_t b[NET_MSG_SIZE];
	netEncode(m, b);
	pthread_mutex_lock(&netSendLock);
	if (netMainFd >= 0) {
		sendto(netMainFd, b, sizeof(b), 0, (const struct sockaddr*) a, netAddrLen(a));
	}
	pthread_mutex_unlock(&netSendLock);
}

static void netReceived(const struct NetMsg* m, const NetAddr* fromAddr) {
	/* 往復の時間・穴あけ：ここで片づける */
	switch (m->type) {
	case NM_PING: {
		struct NetMsg w = { .type = NM_PONG, .from = (uint8_t) atomic_load(&netMyId), .to = m->from, .value = m->value };
		if (fromAddr && netMainFd >= 0 && (netTransport == NET_T_UDP || netTransport == NET_T_AUTO)) {
			netSendTo(fromAddr, &w);
		} else {
			netRawSend(m->from, &w);
		}
		return;
	}
	case NM_PONG:
		netPongReceived(netTransport == NET_T_TCP && netRole == 1 ? 0 : m->from, m->value);
		return;
	case NM_PUNCH:
		return;
	case NM_ENDPOINT:
		if (netPunch && fromAddr && netRelayAddrOk && netAddrEq(fromAddr, &netRelayAddr)) {
			NetAddr a;
			memset(&a, 0, sizeof(a));
			struct sockaddr_in* a4 = (struct sockaddr_in*) &a;
			a4->sin_family = AF_INET;
			a4->sin_addr.s_addr = htonl(m->value);
			a4->sin_port = htons(m->id);
			char ab[64];
			pthread_mutex_lock(&netLock);
			if (netRole == 1) {
				if (!netEndpointKnown) LOGI("ホストの住所が分かりました（%s:%u）。直接つなぎます", netAddrStr(&a, ab, sizeof(ab)), m->id);
				netPeers[0].addr = a;
				netEndpointKnown = true;
			} else if (m->from > 0 && m->from < NET_MAX_PEERS) {
				netPunchTargets[m->from] = a;
				netPunchTargetUsed[m->from] = true;
				LOGI("%dP の住所が分かりました（%s:%u）。穴をあけます", m->from + 1, netAddrStr(&a, ab, sizeof(ab)), m->id);
			}
			pthread_mutex_unlock(&netLock);
		}
		return;
	default:
		break;
	}
	if (netTransport == 1 && !netIsControl(m->type)) {
		/* UDP：受け取ったことを返し、同じものは捨てる */
		struct NetMsg ack = { .type = NM_ACK, .from = (uint8_t) atomic_load(&netMyId), .to = m->from, .id = m->id };
		netRawSend(m->from, &ack);
		int f = m->from < NET_MAX_PEERS ? m->from : 0;
		pthread_mutex_lock(&netLock);
		for (int i = 0; i < 64; ++i) {
			if (netSeen[f][i] == m->id && m->id != 0) {
				pthread_mutex_unlock(&netLock);
				return;
			}
		}
		netSeen[f][netSeenPos[f]++ % 64] = m->id;
		pthread_mutex_unlock(&netLock);
	}
	switch (m->type) {
	case NM_ACK:
		pthread_mutex_lock(&netLock);
		for (int i = 0; i < NET_PENDING; ++i) {
			if (netPending[i].used && netPending[i].msg.id == m->id && netPending[i].to == m->from) {
				netPending[i].used = false;
			}
		}
		pthread_mutex_unlock(&netLock);
		return;
	case NM_HELLO:
		/* UDP のホスト：新しい人に ID を割り当てる */
		if (netTransport == 1 && netRole == 0 && fromAddr) {
			int id = -1;
			pthread_mutex_lock(&netLock);
			for (int i = 1; i < NET_MAX_PEERS; ++i) {
				if (netPeers[i].used && netAddrEq(&netPeers[i].addr, fromAddr)) {
					id = i;
				}
			}
			if (id < 0) {
				for (int i = 1; i < NET_MAX_PEERS; ++i) {
					if (!netPeers[i].used) {
						id = i;
						netPeers[i].used = true;
						netPeers[i].fd = -1;
						netPeers[i].addr = *fromAddr;
						break;
					}
				}
			}
			if (id > 0) {
				netPeers[id].lastSeen = nowNs();
				for (int i = 0; i < NET_MAX_PEERS; ++i) {
					if (netPunchTargetUsed[i] && netAddrEq(&netPunchTargets[i], fromAddr)) {
						netPunchTargetUsed[i] = false;
					}
				}
			}
			pthread_mutex_unlock(&netLock);
			if (id > 0) {
				struct NetMsg a = { .type = NM_ASSIGN, .from = 0, .to = (uint8_t) id };
				netRawSend(id, &a);
				LOGI("%dP が入りました（UDP）", id + 1);
			}
		}
		return;
	case NM_ASSIGN:
		if (netRole == 1) {
			if (atomic_load(&netMyId) != m->to) {
				LOGI("部屋に入りました（%dP）", m->to + 1);
			}
			atomic_store(&netMyId, m->to);
			pthread_mutex_lock(&netLock);
			netPeers[0].used = true;
			pthread_mutex_unlock(&netLock);
		}
		return;
	case NM_JOIN:
		if (netRole == 0 && m->from < NET_MAX_PEERS) {
			pthread_mutex_lock(&netLock);
			netPeers[m->from].used = true;
			netPeers[m->from].fd = -1;
			pthread_mutex_unlock(&netLock);
			LOGI("%dP が入りました（中継）", m->from + 1);
		}
		return;
	case NM_LEAVE:
		netPeerLeft(m->from);
		return;
	default:
		break;
	}
	pthread_mutex_lock(&netLock);
	if (netQTail - netQHead < NET_QUEUE) {
		netQueue[netQTail++ % NET_QUEUE] = *m;
	}
	pthread_cond_broadcast(&netArrive); /* 第29弾：返事を待っているエミュのスレッドをすぐ起こす */
	pthread_mutex_unlock(&netLock);
}

/* 受信の止まり対策：相手が一部だけ送って無言で接続を保つと、ブロッキング recv の
 * ままでは通信スレッド全体が無期限に止まる。SO_RCVTIMEO の前例はコードベース内に
 * 無いため、既存の流儀（poll で可読を待ってから recv）に合わせ、進みが
 * NET_RECV_STALL_MS の間まったく無い場合だけ切断扱いにする。 */
#define NET_RECV_STALL_MS 10000

/* 1 通全体の期限：進み基準のストール判定だけだと、相手がストール上限未満の間隔で
 * 少しずつ送れば 1 通（固定 12 バイト）でも最大約 110 秒かかり、反復すれば netMain
 * ループで他の相手が無期限に飢餓する。メッセージは正規の相手が 1 回の send で
 * 送る 12 バイト固定なので、全体の上限はストール上限の 3 倍で十分に余裕がある。
 * 期限切れは受信失敗となり、呼び出し側の既存処理でその相手は切断される。 */
#define NET_RECV_TOTAL_MS 30000

/* TCP から 1 メッセージ分読む。切れたら false */
static bool netReadMsg(int fd, struct NetMsg* m) {
	uint8_t b[NET_MSG_SIZE];
	size_t got = 0;
	int64_t lastProgress = nowNs();
	int64_t startNs = lastProgress;
	while (got < sizeof(b)) {
		int64_t leftMs = NET_RECV_STALL_MS - (nowNs() - lastProgress) / 1000000;
		int64_t totalLeftMs = NET_RECV_TOTAL_MS - (nowNs() - startNs) / 1000000;
		if (totalLeftMs < leftMs) leftMs = totalLeftMs;
		if (leftMs <= 0) return false;
		struct pollfd pf = { .fd = fd, .events = POLLIN };
		int r = poll(&pf, 1, (int) leftMs);
		if (r < 0 && errno == EINTR) continue;
		if (r <= 0) return false;
		ssize_t n = recv(fd, b + got, sizeof(b) - got, 0);
		if (n <= 0) {
			if (n < 0 && errno == EINTR) continue;
			return false;
		}
		got += (size_t) n;
		lastProgress = nowNs();
	}
	netQuickAck(fd); /* 第31弾 */
	netDecode(b, m);
	return true;
}


/* 自動（入る側）：UDP で往復の時間を測り、届けば UDP、だめなら TCP にする */
static void netAutoProbe(void) {
	NetAddr a;
	if (!netResolve(netAddr, netPort, &a)) {
		usleep(1000000);
		return;
	}
	int fd = socket(a.ss_family, SOCK_DGRAM, 0);
	int got = 0;
	int64_t sum = 0;
	for (int i = 0; i < 6 && atomic_load(&netRunning); ++i) {
		struct NetMsg q = { .type = NM_PING, .from = 0xFF, .value = (uint32_t) (nowNs() / 1000) };
		uint8_t b[NET_MSG_SIZE];
		netEncode(&q, b);
		sendto(fd, b, sizeof(b), 0, (struct sockaddr*) &a, netAddrLen(&a));
		int64_t until = nowNs() + 120000000LL;
		while (nowNs() < until) {
			struct pollfd pf = { .fd = fd, .events = POLLIN };
			if (poll(&pf, 1, 20) <= 0) continue;
			struct NetMsg w;
			if (recv(fd, b, sizeof(b), 0) == NET_MSG_SIZE) {
				netDecode(b, &w);
				if (w.type == NM_PONG) {
					++got;
					sum += (uint32_t) (nowNs() / 1000) - w.value;
				}
			}
		}
	}
	close(fd);
	if (got >= 4) {
		netAutoProbeUs = (int) (sum / got);
		netTransport = NET_T_UDP;
		LOGI("自動：UDP を使います（往復 %.1fms・%d/6 回届いた）", netAutoProbeUs / 1000.0, got);
	} else {
		netAutoProbeUs = -1;
		netTransport = NET_T_TCP;
		LOGI("自動：UDP が届きにくいので TCP を使います（%d/6 回届いた）", got);
	}
}

/* 穴あけ：中継サーバーに自分の住所を知らせる（UDP） */
static void netPunchRegister(void) {
	if (!netRelayAddrOk || netMainFd < 0) return;
	struct NetMsg h = { .type = NM_HELLO, .to = (uint8_t) netRole, .value = netRoom };
	netSendTo(&netRelayAddr, &h);
}

static void* netMain(void* arg) {
	(void) arg;
	timerSlackThisThread(); /* 第29弾 */
	int64_t lastHello = 0;
	int64_t lastPing = 0;
	int64_t lastRegister = 0;
	int64_t lastPunch = 0;
	while (atomic_load(&netRunning)) {
		/* ---- つなぐ ---- */
		if (netTransport == NET_T_AUTO && netRole == 1) {
			netAutoProbe();
			continue;
		}
		if (netPunch && !netRelayAddrOk) {
			netRelayAddrOk = netResolveEx(netAddr, netPort, &netRelayAddr, true); /* 穴あけは IPv4 だけ */
			if (!netRelayAddrOk) {
				LOGE("中継サーバー（%s）が見つかりません", netAddr);
				usleep(1000000);
				continue;
			}
		}
		if (netTransport == NET_T_AUTO && netRole == 0 && netMainFd < 0) {
			/* 自動（ホスト）：TCP と UDP の両方で待ち、先に来たほうに決める */
			NetAddr a;
			int fd = netListenSocket(SOCK_DGRAM, netPort, &a, false);
			if (fd >= 0 && bind(fd, (struct sockaddr*) &a, netAddrLen(&a)) == 0) {
				netMainFd = fd;
				netMainDgram = true;
			} else {
				close(fd);
			}
		}
		if ((netTransport == NET_T_TCP || netTransport == NET_T_AUTO) && netRole == 0) {
			if (netListenFd < 0) {
				NetAddr a;
				int fd = netListenSocket(SOCK_STREAM, netPort, &a, false);
				if (fd < 0 || bind(fd, (struct sockaddr*) &a, netAddrLen(&a)) < 0 || listen(fd, 3) < 0) {
					LOGE("部屋を作れませんでした（ポート %d が使えません）", netPort);
					close(fd);
					usleep(1000000);
					continue;
				}
				netListenFd = fd;
				LOGI("部屋を作りました（ポート %d）。相手を待っています", netPort);
			}
		} else if (netMainFd < 0) {
			if (netTransport == 1) {
				int fd = -1;
				if (netPunch) {
					fd = socket(AF_INET, SOCK_DGRAM, 0); /* 穴あけは IPv4 */
					netTune(fd);
					/* 穴あけ：どのポートでもよい（中継サーバーが外から見た住所を教えてくれる） */
					LOGI("中継サーバー（%s）で相手の住所を探しています（部屋 %u）", netAddr, netRoom);
				} else if (netRole == 0) {
					NetAddr a;
					fd = netListenSocket(SOCK_DGRAM, netPort, &a, false);
					if (fd < 0 || bind(fd, (struct sockaddr*) &a, netAddrLen(&a)) < 0) {
						LOGE("部屋を作れませんでした（UDP ポート %d が使えません）", netPort);
						close(fd);
						usleep(1000000);
						continue;
					}
					LOGI("部屋を作りました（UDP ポート %d）", netPort);
				} else {
					pthread_mutex_lock(&netLock);
					bool ok = netResolve(netAddr, netPort, &netPeers[0].addr);
					int fam = netPeers[0].addr.ss_family;
					pthread_mutex_unlock(&netLock);
					if (!ok) {
						usleep(1000000);
						continue;
					}
					fd = socket(fam, SOCK_DGRAM, 0);
					netTune(fd);
				}
				netMainFd = fd;
				netMainDgram = true;
			} else {
				/* TCP で入る・中継サーバーにつなぐ */
				NetAddr a;
				if (!netResolve(netAddr, netPort, &a)) {
					usleep(1000000);
					continue;
				}
				int fd = socket(a.ss_family, SOCK_STREAM, 0);
				if (connect(fd, (struct sockaddr*) &a, netAddrLen(&a)) != 0) {
					close(fd);
					usleep(1000000);
					continue;
				}
				netSetNoDelay(fd);
				pthread_mutex_lock(&netSendLock);
				netMainFd = fd;
				pthread_mutex_unlock(&netSendLock);
				if (netTransport == 2) {
					struct NetMsg h = { .type = NM_HELLO, .to = (uint8_t) netRole, .value = netRoom };
					netRawSend(0, &h);
					LOGI("中継サーバーにつなぎました（部屋 %u）", netRoom);
				} else {
					LOGI("部屋（%s）につながりました", netAddr);
				}
				if (netRole == 0) {
					atomic_store(&netMyId, 0);
				}
			}
		}

		/* UDP で入る側：ID をもらうまであいさつを送る */
		if (netTransport == 1 && netRole == 1 && netMainFd >= 0 && nowNs() - lastHello > (netPunch ? 150000000LL : 500000000LL)) {
			bool assigned;
			pthread_mutex_lock(&netLock);
			assigned = netPeers[0].used;
			bool canHello = !netPunch || netEndpointKnown;
			pthread_mutex_unlock(&netLock);
			if (!assigned && canHello) {
				struct NetMsg h = { .type = NM_HELLO };
				uint8_t b[NET_MSG_SIZE];
				netEncode(&h, b);
				pthread_mutex_lock(&netSendLock);
				sendto(netMainFd, b, sizeof(b), 0, (struct sockaddr*) &netPeers[0].addr, netAddrLen(&netPeers[0].addr));
				pthread_mutex_unlock(&netSendLock);
			}
			lastHello = nowNs();
		}

		/* 穴あけ：中継サーバーへの登録（はじめは早めに、つながってからはルーターの記憶が消えないよう時々） */
		if (netPunch && netMainFd >= 0) {
			int64_t now = nowNs();
			bool waiting = netRole == 1 ? !netEndpointKnown : netConnectedCount() == 0;
			if (now - lastRegister > (waiting ? 1000000000LL : 10000000000LL)) {
				netPunchRegister();
				lastRegister = now;
			}
			if (netRole == 0 && now - lastPunch > 100000000LL) {
				NetAddr t[NET_MAX_PEERS];
				int nt = 0;
				pthread_mutex_lock(&netLock);
				for (int i = 0; i < NET_MAX_PEERS; ++i) {
					if (netPunchTargetUsed[i]) t[nt++] = netPunchTargets[i];
				}
				pthread_mutex_unlock(&netLock);
				struct NetMsg z = { .type = NM_PUNCH };
				for (int i = 0; i < nt; ++i) netSendTo(&t[i], &z);
				lastPunch = now;
			}
		}

		/* 往復の時間を 1 秒ごとに測る */
		if (nowNs() - lastPing > 1000000000LL && netTransport != NET_T_AUTO) {
			int me = atomic_load(&netMyId);
			for (int i = 0; i < NET_MAX_PEERS; ++i) {
				if (i != me && netPeerConnected(i)) {
					struct NetMsg q = { .type = NM_PING, .from = (uint8_t) me, .to = (uint8_t) i, .value = (uint32_t) (nowNs() / 1000) };
					netRawSend(i, &q);
				}
			}
			lastPing = nowNs();
		}

		/* UDP：届いていないものを送り直す（2 秒であきらめる） */
		if (netTransport == 1) {
			int64_t now = nowNs();
			struct NetPending resend[NET_PENDING];
			int nr = 0;
			pthread_mutex_lock(&netLock);
			for (int i = 0; i < NET_PENDING; ++i) {
				if (!netPending[i].used) continue;
				if (now - netPending[i].firstAt > 2000000000LL) {
					netPending[i].used = false;
				} else if (now - netPending[i].sentAt > netResendAfterNs(netPending[i].to)) {
					netPending[i].sentAt = now;
					resend[nr++] = netPending[i];
				}
			}
			pthread_mutex_unlock(&netLock);
			for (int i = 0; i < nr; ++i) {
				netRawSend(resend[i].to, &resend[i].msg);
			}
		}

		/* ---- 読む ---- */
		netCellUpdate();
		struct pollfd pf[NET_MAX_PEERS + 3];
		int ids[NET_MAX_PEERS + 3];
		int n = 0;
		if (netCellFd >= 0) {
			pf[n].fd = netCellFd;
			pf[n].events = POLLIN;
			ids[n++] = -3;
		}
		if (netListenFd >= 0) {
			pf[n].fd = netListenFd;
			pf[n].events = POLLIN;
			ids[n++] = -2;
		}
		if (netMainFd >= 0) {
			pf[n].fd = netMainFd;
			pf[n].events = POLLIN;
			ids[n++] = -1;
		}
		if (netTransport == 0 && netRole == 0) {
			pthread_mutex_lock(&netLock);
			for (int i = 1; i < NET_MAX_PEERS; ++i) {
				if (netPeers[i].used && netPeers[i].fd >= 0) {
					pf[n].fd = netPeers[i].fd;
					pf[n].events = POLLIN;
					ids[n++] = i;
				}
			}
			pthread_mutex_unlock(&netLock);
		}
		if (n == 0) {
			usleep(100000);
			continue;
		}
		if (poll(pf, (nfds_t) n, 20) <= 0) {
			continue;
		}
		for (int k = 0; k < n; ++k) {
			if (!(pf[k].revents & (POLLIN | POLLHUP | POLLERR))) {
				continue;
			}
			if (ids[k] == -2) {
				/* 新しく入ってきた人に ID を割り当てる */
				int fd = accept(netListenFd, NULL, NULL);
				if (fd < 0) continue;
				netSetNoDelay(fd);
				if (netTransport == NET_T_AUTO) {
					/* 自動：TCP で来たので TCP に決める */
					pthread_mutex_lock(&netSendLock);
					if (netMainFd >= 0) close(netMainFd);
					netMainFd = -1;
					netMainDgram = false;
					netTransport = NET_T_TCP;
					pthread_mutex_unlock(&netSendLock);
					LOGI("自動：相手が TCP で来たので TCP を使います");
				}
				int id = -1;
				pthread_mutex_lock(&netLock);
				for (int i = 1; i < NET_MAX_PEERS; ++i) {
					if (!netPeers[i].used) {
						id = i;
						netPeers[i].used = true;
						netPeers[i].fd = fd;
						break;
					}
				}
				pthread_mutex_unlock(&netLock);
				if (id < 0) {
					close(fd);
					LOGE("部屋がいっぱいです（4 人まで）");
					continue;
				}
				struct NetMsg a = { .type = NM_ASSIGN, .from = 0, .to = (uint8_t) id };
				netRawSend(id, &a);
				LOGI("%dP が入りました", id + 1);
			} else if (ids[k] == -3) {
				/* モバイル回線のソケットに届いたもの（相手の返事など）。住所を覚える種類のものは使わない */
				uint8_t b[NET_MSG_SIZE];
				ssize_t r = recv(netCellFd, b, sizeof(b), 0);
				if (r == NET_MSG_SIZE) {
					struct NetMsg m;
					netDecode(b, &m);
					if (m.type != NM_HELLO && m.type != NM_ENDPOINT && m.type != NM_PUNCH && m.type != NM_PING) {
						netReceived(&m, NULL);
					}
				}
			} else if (ids[k] == -1 && netMainDgram) {
				uint8_t b[NET_MSG_SIZE];
				NetAddr from;
				socklen_t fl = sizeof(from);
				ssize_t r = recvfrom(netMainFd, b, sizeof(b), 0, (struct sockaddr*) &from, &fl);
				if (r == NET_MSG_SIZE) {
					struct NetMsg m;
					netDecode(b, &m);
					if (netTransport == NET_T_AUTO && m.type == NM_HELLO) {
						/* 自動：UDP で来たので UDP に決める */
						pthread_mutex_lock(&netSendLock);
						if (netListenFd >= 0) close(netListenFd);
						netListenFd = -1;
						netTransport = NET_T_UDP;
						pthread_mutex_unlock(&netSendLock);
						LOGI("自動：相手が UDP で来たので UDP を使います");
					}
					netReceived(&m, &from);
				}
			} else {
				struct NetMsg m;
				int fd = pf[k].fd;
				if (!netReadMsg(fd, &m)) {
					if (ids[k] >= 0) {
						netPeerLeft(ids[k]);
					} else {
						/* ホスト・中継サーバーとの接続が切れた → つなぎ直す */
						pthread_mutex_lock(&netSendLock);
						close(netMainFd);
						netMainFd = -1;
						pthread_mutex_unlock(&netSendLock);
						pthread_mutex_lock(&netLock);
						for (int i = 0; i < NET_MAX_PEERS; ++i) {
							netPeers[i].used = false;
						}
						pthread_mutex_unlock(&netLock);
						LOGI("通信相手との接続が切れました");
					}
					continue;
				}
				if (ids[k] >= 0) {
					m.from = (uint8_t) ids[k]; /* TCP 直接：送り主はソケットで決まる */
				}
				if (netTransport == 0 && netRole == 1 && m.type != NM_ASSIGN) {
					m.from = 0;
				}
				netReceived(&m, NULL);
			}
		}
	}
	netCloseAll();
	return NULL;
}

/* ---------- エミュレーションのスレッドで、届いたメッセージを処理する ---------- */
/* 返事などの待ち合わせ用 */
struct NetWait {
	bool ready;
	uint8_t seq;
	uint32_t value;
};
static struct NetWait netReply[NET_MAX_PEERS];
static bool netGbReadyValid = false; /* GB：相手が先回りで送ってきた値 */
static uint8_t netGbReadyValue = 0xFF;
static uint8_t netSeq = 0;
static bool netUartHave = false; /* UART：受け取ったバイトがある */
/* GBA マルチ（入る側）：配られる全員の値 */
static uint8_t multiFinalSeq = 0;
static bool multiHaveA = false, multiHaveB = false;
static uint16_t multiFinal[4];
/* GBA マルチの先回り */
static uint16_t netMultiAnn[NET_MAX_PEERS];      /* ホスト：入る側が知らせてきた次の値 */
static bool netMultiAnnFresh[NET_MAX_PEERS];
static uint8_t netAnnSeq = 0;
static int netAnnLast = -1;                        /* 入る側：最後に知らせた値 */
static bool netAnnAfterFinal = false;              /* 入る側：やりとりが終わってから、まだ知らせていない */
static atomic_uint netSpecHits = 0, netSpecWaits = 0, netSpecMiss = 0;

/* 入る側：次に送る値を先にホストへ知らせる */
static void netMultiAnnounce(uint16_t v) {
	if (!netMultiSpeculate || netRole != 1 || !netPeerConnected(0)) return;
	netSend(0, NM_MULTI_ANNOUNCE, ++netAnnSeq, v);
	netAnnLast = v;
	netAnnAfterFinal = false;
}

/* 入る側：値が変わっていたら知らせる（開発版は書き込みを直接知れないので、こまめに見る） */
static void netMultiPoll(bool frameEnd) {
	if (!netMultiSpeculate || netRole != 1 || core->platform(core) != mPLATFORM_GBA) return;
	struct GBA* gba = core->board;
	if (gba->sio.mode != SIO_MULTI) return;
	uint16_t v = gba->memory.io[REG_SIOMLT_SEND >> 1];
	if ((int) v != netAnnLast || (frameEnd && netAnnAfterFinal)) {
		netMultiAnnounce(v);
	}
}

static bool netPop(struct NetMsg* m) {
	pthread_mutex_lock(&netLock);
	bool ok = netQHead != netQTail;
	if (ok) {
		*m = netQueue[netQHead++ % NET_QUEUE];
	}
	pthread_mutex_unlock(&netLock);
	return ok;
}

static void netApplyMultiFinal(void);
static void netSlaveGbXfer(const struct NetMsg* m, bool reply, uint16_t* received);
static void netSlaveNormal(const struct NetMsg* m);

/* 1 つ処理する。received には「相手から受け取った値」（両方が親になったとき用）を入れる */
static void netService(void);
#include "dmg07.c"
#include "rfu.c"

static void netHandle(const struct NetMsg* m, bool* gbReceived, uint16_t* gbValue) {
	if (d7Handle(m)) {
		return;
	}
	if (rfuNetHandle(m)) {
		return;
	}
	switch (m->type) {
	case NM_GB_READY:
		netGbReadyValid = true;
		netGbReadyValue = (uint8_t) m->value;
		break;
	case NM_GB_XFER:
		netSlaveGbXfer(m, true, gbValue);
		if (gbReceived) *gbReceived = true;
		break;
	case NM_GB_XFER_USE:
		netSlaveGbXfer(m, false, NULL);
		break;
	case NM_GB_REPLY:
	case NM_MULTI_REPLY:
	case NM_NORMAL_REPLY:
		if (m->from < NET_MAX_PEERS) {
			netReply[m->from].ready = true;
			netReply[m->from].seq = m->seq;
			netReply[m->from].value = m->value;
		}
		break;
	case NM_MULTI_ANNOUNCE:
		if (m->from < NET_MAX_PEERS) {
			netMultiAnn[m->from] = (uint16_t) m->value;
			netMultiAnnFresh[m->from] = true;
		}
		break;
	case NM_MULTI_XFER:
		if (core->platform(core) == mPLATFORM_GBA) {
			struct GBA* gba = core->board;
			uint16_t mine = gba->memory.io[REG_SIOMLT_SEND >> 1];
			netSend(0, NM_MULTI_REPLY, m->seq, gba->sio.mode == SIO_MULTI ? mine : 0xFFFF);
			if (multiFinalSeq != m->seq) {
				multiFinalSeq = m->seq;
				multiHaveA = multiHaveB = false;
			}
		}
		break;
	case NM_MULTI_FINAL_A:
	case NM_MULTI_FINAL_B:
		if (multiFinalSeq != m->seq) {
			multiFinalSeq = m->seq;
			multiHaveA = multiHaveB = false;
		}
		if (m->type == NM_MULTI_FINAL_A) {
			multiFinal[0] = (uint16_t) m->value;
			multiFinal[1] = (uint16_t) (m->value >> 16);
			multiHaveA = true;
		} else {
			multiFinal[2] = (uint16_t) m->value;
			multiFinal[3] = (uint16_t) (m->value >> 16);
			multiHaveB = true;
		}
		if (multiHaveA && multiHaveB) {
			multiHaveA = multiHaveB = false;
			netApplyMultiFinal();
		}
		break;
	case NM_NORMAL_XFER:
		netSlaveNormal(m);
		if (gbReceived) *gbReceived = false;
		break;
#ifndef MGBA_DEV
	case NM_UART:
		if (core->platform(core) == mPLATFORM_GBA) {
			struct GBA* gba = core->board;
			if (gba->sio.mode == SIO_UART) {
				gba->memory.io[REG_SIODATA8 >> 1] = (uint16_t) (m->value & 0xFF);
				netUartHave = true;
				gba->sio.siocnt &= ~0x0020; /* 受け取った（空ではない） */
				gba->memory.io[REG_SIOCNT >> 1] = gba->sio.siocnt;
				if (gba->sio.siocnt & 0x4000) GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
			}
		}
		break;
#endif
	default:
		break;
	}
	atomic_fetch_add(&netExchanges, 1);
}

static void netService(void) {
	struct NetMsg m;
	while (netPop(&m)) {
		netHandle(&m, NULL, NULL);
	}
}

/* 相手の返事を待つ（最大 1.5 秒）。待っている間も届いたものは処理する */
/* 第27弾：相手を待った時間（音を多めにためる目安） */
static bool netWaitReplyInner(int from, uint8_t seq, uint32_t* out, uint8_t gbMine, bool* gbConflict, uint16_t* gbConflictValue);
static bool netWaitReply(int from, uint8_t seq, uint32_t* out, uint8_t gbMine, bool* gbConflict, uint16_t* gbConflictValue) {
	bool r = netWaitReplyInner(from, seq, out, gbMine, gbConflict, gbConflictValue);
	return r;
}

static bool netWaitReplyInner(int from, uint8_t seq, uint32_t* out, uint8_t gbMine, bool* gbConflict, uint16_t* gbConflictValue) {
	int64_t deadline = nowNs() + 1500000000LL;
	while (nowNs() < deadline && atomic_load(&running) && netPeerConnected(from)) {
		if (netReply[from].ready && netReply[from].seq == seq) {
			netReply[from].ready = false;
			*out = netReply[from].value;
			return true;
		}
		struct NetMsg m;
		while (netPop(&m)) {
			if (gbConflict && m.type == NM_GB_XFER) {
				/* 両方が親になった：相手の値を受け取ったことにして、自分の値を返す */
				netSend(m.from, NM_GB_REPLY, m.seq, gbMine);
				*gbConflict = true;
				*gbConflictValue = (uint16_t) m.value;
				atomic_fetch_add(&netExchanges, 1);
				return true;
			}
			netHandle(&m, NULL, NULL);
			if (netReply[from].ready && netReply[from].seq == seq) {
				netReply[from].ready = false;
				*out = netReply[from].value;
				return true;
			}
		}
		/* 第29弾：届くまで眠り、届いたらすぐ起きる（念のため 1ms で見直す） */
		pthread_mutex_lock(&netLock);
		if (netQHead == netQTail) {
			struct timespec ts;
			clock_gettime(CLOCK_REALTIME, &ts);
			ts.tv_nsec += 1000000;
			if (ts.tv_nsec >= 1000000000L) {
				ts.tv_nsec -= 1000000000L;
				ts.tv_sec += 1;
			}
			pthread_cond_timedwait(&netArrive, &netLock, &ts);
		}
		pthread_mutex_unlock(&netLock);
	}
	return false;
}

/* ======================================================================
 * GB のシリアル通信
 * ====================================================================== */
static void netSlaveGbXfer(const struct NetMsg* m, bool reply, uint16_t* received) {
	if (core->platform(core) != mPLATFORM_GB) {
		if (reply) netSend(m->from, NM_GB_REPLY, m->seq, 0xFF);
		return;
	}
	struct GB* gb = core->board;
	uint8_t mine = gb->memory.io[GB_REG_SB];
	uint8_t sc = gb->memory.io[GB_REG_SC];
	if (reply) {
		netSend(m->from, NM_GB_REPLY, m->seq, mine);
	}
	gb->memory.io[GB_REG_SB] = (uint8_t) m->value;
	if (GBRegisterSCIsEnable(sc) && !GBRegisterSCIsShiftClock(sc)) {
		gb->memory.io[GB_REG_SC] = GBRegisterSCClearEnable(sc);
		gb->memory.io[GB_REG_IF] |= (1 << GB_IRQ_SIO);
		GBUpdateIRQs(gb);
	}
	if (received) *received = (uint16_t) m->value;
}

static struct GBSIODriver netGbDriver;

static bool netGbInit(struct GBSIODriver* d) { (void) d; return true; }
static void netGbDeinit(struct GBSIODriver* d) { (void) d; }

/* 子として受ける準備ができたら、先回りして相手に値を知らせる */
static void netGbAnnounce(struct GB* gb) {
	uint8_t sc = gb->memory.io[GB_REG_SC];
	if (netSpeculate && netTransport != 1 && GBRegisterSCIsEnable(sc) && !GBRegisterSCIsShiftClock(sc)) {
		netSend(netPeerOf(), NM_GB_READY, 0, gb->memory.io[GB_REG_SB]);
	}
}

static void netGbWriteSB(struct GBSIODriver* d, uint8_t v) {
	struct GB* gb = d->p->p;
	(void) v;
	/* SB の書き込みはこの関数のあとに反映されるので、ここでは送らない（SC の書き込みで送る） */
	(void) gb;
}

static uint8_t netGbWriteSC(struct GBSIODriver* d, uint8_t sc) {
	struct GB* gb = d->p->p;
	if (GBRegisterSCIsEnable(sc) && GBRegisterSCIsShiftClock(sc)) {
		/* 親として送る */
		uint8_t mine = gb->memory.io[GB_REG_SB];
		int peer = netPeerOf();
		netService();
		if (netGbReadyValid) {
			/* 相手が先回りで値を送ってくれている → 待たずに送る */
			netGbReadyValid = false;
			d->p->pendingSB = netGbReadyValue;
			netSend(peer, NM_GB_XFER_USE, 0, mine);
			atomic_fetch_add(&netExchanges, 1);
			return sc;
		}
		uint8_t seq = ++netSeq;
		uint32_t theirs = 0xFF;
		bool conflict = false;
		uint16_t conflictValue = 0xFF;
		netReply[peer].ready = false;
		netSend(peer, NM_GB_XFER, seq, mine);
		if (netWaitReply(peer, seq, &theirs, mine, &conflict, &conflictValue)) {
			d->p->pendingSB = conflict ? (uint8_t) conflictValue : (uint8_t) theirs;
		} else {
			d->p->pendingSB = 0xFF;
		}
	} else if (GBRegisterSCIsEnable(sc)) {
		/* 子として待つ：SC はこのあと書き込まれるので、書き込み後の値で知らせる */
		uint8_t old = gb->memory.io[GB_REG_SC];
		gb->memory.io[GB_REG_SC] = sc;
		netGbAnnounce(gb);
		gb->memory.io[GB_REG_SC] = old;
	}
	return sc;
}

/* ======================================================================
 * GBA（マルチプレイ・ノーマル）
 * ====================================================================== */
static uint16_t netGbaRecv[4];
static uint32_t netNormalRecv;
/* ノーマルモードの受ける側：まだ受ける準備をしていないうちに届いた値（準備したらすぐ終わらせる） */
static bool netNormalPending = false;
static uint32_t netNormalPendingValue = 0;

static void netApplyMultiFinal(void) {
	if (core->platform(core) != mPLATFORM_GBA) {
		return;
	}
	struct GBA* gba = core->board;
	struct GBASIO* sio = &gba->sio;
	if (sio->mode != SIO_MULTI) {
		return;
	}
	if (netMultiSpeculate) {
		/* 先回りの値がホストで使われた：今の値と違っていたら数える（取り消しはできない） */
		int me = atomic_load(&netMyId);
		if (me >= 0 && me < 4 && multiFinal[me] != gba->memory.io[REG_SIOMLT_SEND >> 1]) {
			if (atomic_fetch_add(&netSpecMiss, 1) == 0) {
				LOGI("GBA マルチの先回り：値が食い違いました（うまく動かないときは先回りを切ってください）");
			}
		}
		netAnnAfterFinal = true;
	}
#ifndef MGBA_DEV
	for (int i = 0; i < 4; ++i) {
		gba->memory.io[(REG_SIOMULTI0 >> 1) + i] = multiFinal[i];
	}
	sio->siocnt = GBASIOMultiplayerClearBusy(sio->siocnt);
	sio->siocnt = GBASIOMultiplayerSetId(sio->siocnt, atomic_load(&netMyId));
	gba->memory.io[REG_SIOCNT >> 1] = sio->siocnt;
	if (GBASIOMultiplayerIsIrq(sio->siocnt)) {
		GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
	}
#else
	uint16_t data[4] = { multiFinal[0], multiFinal[1], multiFinal[2], multiFinal[3] };
	GBASIOMultiplayerFinishTransfer(sio, data, 0);
#endif
}

/* ホストとして全員に送り、全員の値を集めて配る */
static void netMultiMaster(uint16_t mine) {
	uint8_t seq = ++netSeq;
	netGbaRecv[0] = mine;
	for (int i = 1; i < 4; ++i) {
		netGbaRecv[i] = 0xFFFF;
		netReply[i].ready = false;
	}
	if (netMultiSpeculate) {
		/* 全員が先に値を知らせてくれていれば、待たずに配る */
		bool all = true;
		int n = 0;
		for (int i = 1; i < NET_MAX_PEERS; ++i) {
			if (netPeerConnected(i)) {
				++n;
				if (!netMultiAnnFresh[i]) all = false;
			}
		}
		if (all && n > 0) {
			for (int i = 1; i < NET_MAX_PEERS; ++i) {
				if (netPeerConnected(i)) {
					netGbaRecv[i] = netMultiAnn[i];
					netMultiAnnFresh[i] = false;
				}
			}
			for (int i = 1; i < NET_MAX_PEERS; ++i) {
				if (netPeerConnected(i)) {
					netSend(i, NM_MULTI_FINAL_A, seq, (uint32_t) netGbaRecv[0] | ((uint32_t) netGbaRecv[1] << 16));
					netSend(i, NM_MULTI_FINAL_B, seq, (uint32_t) netGbaRecv[2] | ((uint32_t) netGbaRecv[3] << 16));
				}
			}
			atomic_fetch_add(&netSpecHits, 1);
			atomic_fetch_add(&netExchanges, 1);
			return;
		}
		atomic_fetch_add(&netSpecWaits, 1);
		for (int i = 1; i < NET_MAX_PEERS; ++i) netMultiAnnFresh[i] = false;
	}
	for (int i = 1; i < NET_MAX_PEERS; ++i) {
		if (netPeerConnected(i)) {
			netSend(i, NM_MULTI_XFER, seq, mine);
		}
	}
	for (int i = 1; i < NET_MAX_PEERS; ++i) {
		if (netPeerConnected(i)) {
			uint32_t v = 0xFFFF;
			if (netWaitReply(i, seq, &v, 0, NULL, NULL)) {
				netGbaRecv[i] = (uint16_t) v;
			}
		}
	}
	for (int i = 1; i < NET_MAX_PEERS; ++i) {
		if (netPeerConnected(i)) {
			netSend(i, NM_MULTI_FINAL_A, seq, (uint32_t) netGbaRecv[0] | ((uint32_t) netGbaRecv[1] << 16));
			netSend(i, NM_MULTI_FINAL_B, seq, (uint32_t) netGbaRecv[2] | ((uint32_t) netGbaRecv[3] << 16));
		}
	}
}

/* ノーマルモード：送る側として相手の値をもらう */
static uint32_t netNormalMaster(uint32_t mine) {
	int peer = netPeerOf();
	uint8_t seq = ++netSeq;
	netReply[peer].ready = false;
	netSend(peer, NM_NORMAL_XFER, seq, mine);
	uint32_t theirs = 0xFFFFFFFFu;
	if (!netWaitReply(peer, seq, &theirs, 0, NULL, NULL)) {
		theirs = 0xFFFFFFFFu;
	}
	return theirs;
}

static void netSlaveNormal(const struct NetMsg* m) {
	if (core->platform(core) != mPLATFORM_GBA) {
		netSend(m->from, NM_NORMAL_REPLY, m->seq, 0xFFFFFFFFu);
		return;
	}
	struct GBA* gba = core->board;
	struct GBASIO* sio = &gba->sio;
	bool is32 = sio->mode == SIO_NORMAL_32;
	uint32_t mine = linkNormalRead(gba, is32);
	if (sio->mode != SIO_NORMAL_32 && sio->mode != SIO_NORMAL_8) {
		netSend(m->from, NM_NORMAL_REPLY, m->seq, 0xFFFFFFFFu);
		return;
	}
	netSend(m->from, NM_NORMAL_REPLY, m->seq, mine);
	if (!GBASIONormalIsStart(sio->siocnt)) {
		/* まだ受ける準備をしていない：準備したらすぐ終わらせる */
		netNormalPending = true;
		netNormalPendingValue = m->value;
		return;
	}
	netNormalPending = false;
#ifndef MGBA_DEV
	linkNormalWrite(gba, is32, m->value);
	linkNormalFinish(gba, sio);
#else
	if (is32) {
		GBASIONormal32FinishTransfer(sio, m->value, 0);
	} else {
		GBASIONormal8FinishTransfer(sio, (uint8_t) m->value, 0);
	}
#endif
}

#ifndef MGBA_DEV
/* ---- 安定版（mGBA 0.10）のドライバー ---- */
static struct GBASIODriver netGbaDriver;
static struct mTimingEvent netGbaEvent;

static void netGbaFinish(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	(void) timing;
	(void) cyclesLate;
	struct GBASIO* sio = context;
	struct GBA* gba = sio->p;
	for (int i = 0; i < 4; ++i) {
		gba->memory.io[(REG_SIOMULTI0 >> 1) + i] = netGbaRecv[i];
	}
	sio->siocnt = GBASIOMultiplayerClearBusy(sio->siocnt);
	sio->siocnt = GBASIOMultiplayerSetId(sio->siocnt, 0);
	gba->memory.io[REG_SIOCNT >> 1] = sio->siocnt;
	if (GBASIOMultiplayerIsIrq(sio->siocnt)) {
		GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
	}
}

static bool netGbaInit(struct GBASIODriver* d) { (void) d; return true; }
static void netGbaDeinit(struct GBASIODriver* d) { (void) d; }
static bool netGbaLoad(struct GBASIODriver* d) {
	struct GBASIO* sio = d->p;
	if (sio->mode == SIO_MULTI) {
		bool connected = netConnectedCount() > 0;
		sio->siocnt = GBASIOMultiplayerSetReady(sio->siocnt, connected);
		if (netRole) {
			sio->rcnt |= 4;
			sio->siocnt = GBASIOMultiplayerFillSlave(sio->siocnt);
		} else {
			sio->rcnt &= ~4;
			sio->siocnt = GBASIOMultiplayerClearSlave(sio->siocnt);
		}
	}
	return true;
}
static bool netGbaUnload(struct GBASIODriver* d) {
	struct GBASIO* sio = d->p;
	if (mTimingIsScheduled(&sio->p->timing, &netGbaEvent)) {
		mTimingDeschedule(&sio->p->timing, &netGbaEvent);
	}
	return true;
}
static uint16_t netGbaWriteRegister(struct GBASIODriver* d, uint32_t address, uint16_t value) {
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
#ifndef MGBA_DEV
	if (sio->mode == SIO_UART) {
		/* UART モード（簡易）：書いた 1 バイトをすぐ相手へ送る。送り終わりの割り込みも出す */
		if (address == REG_SIODATA8) {
			if (netConnectedCount() > 0) netSend(netPeerOf(), NM_UART, 0, value & 0xFF);
			if (sio->siocnt & 0x4000) GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
			return value;
		}
		if (address == REG_SIOCNT) {
			/* 送る側はいつも空き（bit 4 = 0）、受け取った分があれば bit 5 = 0 */
			value &= ~0x0010;
			value = (value & ~0x0020) | (netUartHave ? 0 : 0x0020);
			return value;
		}
		return value;
	}
#endif
	if (address == REG_SIOMLT_SEND && sio->mode == SIO_MULTI) {
		netMultiAnnounce(value); /* 先回り：書き込まれた値をすぐ知らせる */
		return value;
	}
	if (address != REG_SIOCNT) {
		return value;
	}
	bool connected = netConnectedCount() > 0;
	if (sio->mode == SIO_MULTI) {
		sio->siocnt = GBASIOMultiplayerSetReady(sio->siocnt, connected);
		sio->siocnt = GBASIOMultiplayerSetSlave(sio->siocnt, netRole || !connected);
		if ((value & 0x0080) && !netRole && connected && !mTimingIsScheduled(&gba->timing, &netGbaEvent)) {
			netService();
			netMultiMaster(gba->memory.io[REG_SIOMLT_SEND >> 1]);
			sio->siocnt = GBASIOMultiplayerFillBusy(sio->siocnt);
			int players = netConnectedCount() + 1;
			int cycles = GBASIOCyclesPerTransfer[GBASIOMultiplayerGetBaud(sio->siocnt)][players > 4 ? 3 : players - 1];
			netGbaEvent.context = sio;
			netGbaEvent.name = "GBA SIO Net";
			netGbaEvent.callback = netGbaFinish;
			netGbaEvent.priority = 0x80;
			mTimingSchedule(&gba->timing, &netGbaEvent, cycles);
			value |= 0x0080;
		} else {
			value &= ~0x0080;
			if (mTimingIsScheduled(&gba->timing, &netGbaEvent)) {
				value |= 0x0080;
			}
		}
		value &= 0xFF83;
		value |= sio->siocnt & 0x00FC;
	} else if (sio->mode == SIO_NORMAL_8 || sio->mode == SIO_NORMAL_32) {
		/* ノーマルモード：内部クロック（送る側）で開始したら相手と交換してすぐ終わらせる */
		value |= 0x0004; /* SI（相手がいる） */
		if ((value & 0x0081) == 0x0081 && connected) {
			netService();
			bool is32 = sio->mode == SIO_NORMAL_32;
			linkNormalWrite(gba, is32, netNormalMaster(linkNormalRead(gba, is32)));
			value &= ~0x0080;
			if (value & 0x4000) {
				GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
			}
		} else if ((value & 0x0081) == 0x0080 && netNormalPending) {
			/* 受ける側：先に届いていた値で、すぐ終わらせる */
			netNormalPending = false;
			linkNormalWrite(gba, sio->mode == SIO_NORMAL_32, netNormalPendingValue);
			value &= ~0x0080;
			if (value & 0x4000) {
				GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
			}
		} else if ((value & 0x0081) == 0x0081) {
			/* 相手がいない：すぐ終わる（受け取る値は全部 1） */
			value &= ~0x0080;
		}
	}
	return value;
}

static void netGbaAttach(struct GBA* gba) {
	memset(&netGbaDriver, 0, sizeof(netGbaDriver));
	netGbaDriver.init = netGbaInit;
	netGbaDriver.deinit = netGbaDeinit;
	netGbaDriver.load = netGbaLoad;
	netGbaDriver.unload = netGbaUnload;
	netGbaDriver.writeRegister = netGbaWriteRegister;
	GBASIOSetDriver(&gba->sio, &netGbaDriver, SIO_MULTI);
	GBASIOSetDriver(&gba->sio, &netGbaDriver, SIO_NORMAL_8);
	GBASIOSetDriver(&gba->sio, &netGbaDriver, SIO_NORMAL_32);
}

static void netGbaDetach(struct GBA* gba) {
	GBASIOSetDriver(&gba->sio, NULL, SIO_MULTI);
	GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_8);
	GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_32);
}
#else
/* ---- 開発版（mGBA master）のドライバー：開始時に交換し、終わりで値を渡す ---- */
static struct GBASIODriver netGbaDriver;
static bool netGbaHandles(struct GBASIODriver* d, enum GBASIOMode mode) {
	(void) d;
	return mode == GBA_SIO_MULTI || mode == GBA_SIO_NORMAL_8 || mode == GBA_SIO_NORMAL_32;
}
static int netGbaConnected(struct GBASIODriver* d) {
	(void) d;
	return netConnectedCount();
}
static int netGbaDeviceId(struct GBASIODriver* d) {
	(void) d;
	return atomic_load(&netMyId);
}
static bool netGbaStart(struct GBASIODriver* d) {
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
	if (netRole && sio->mode == GBA_SIO_MULTI) {
		return false; /* マルチプレイは親（ホスト）だけが始める */
	}
	netService();
	if (sio->mode == GBA_SIO_MULTI) {
		netMultiMaster(gba->memory.io[GBA_REG(SIOMLT_SEND)]);
	} else if (!GBASIONormalGetSc(sio->siocnt)) {
		/* 受ける側（外部クロック）：先に届いていればすぐ終わる。なければ相手から届いたときに終わる */
		if (netNormalPending) {
			netNormalPending = false;
			netNormalRecv = netNormalPendingValue;
			return true;
		}
		return false;
	} else {
		bool is32 = sio->mode == GBA_SIO_NORMAL_32;
		uint32_t mine = is32 ? ((uint32_t) gba->memory.io[GBA_REG(SIODATA32_LO)] | ((uint32_t) gba->memory.io[GBA_REG(SIODATA32_HI)] << 16))
		                     : gba->memory.io[GBA_REG(SIODATA8)] & 0xFF;
		netNormalRecv = netNormalMaster(mine);
	}
	return true;
}
static void netGbaFinishMulti(struct GBASIODriver* d, uint16_t data[4]) {
	(void) d;
	for (int i = 0; i < 4; ++i) {
		data[i] = netGbaRecv[i];
	}
}
static uint8_t netGbaFinish8(struct GBASIODriver* d) {
	(void) d;
	return (uint8_t) netNormalRecv;
}
static uint32_t netGbaFinish32(struct GBASIODriver* d) {
	(void) d;
	return netNormalRecv;
}
static void netGbaAttach(struct GBA* gba) {
	memset(&netGbaDriver, 0, sizeof(netGbaDriver));
	netGbaDriver.handlesMode = netGbaHandles;
	netGbaDriver.connectedDevices = netGbaConnected;
	netGbaDriver.deviceId = netGbaDeviceId;
	netGbaDriver.start = netGbaStart;
	netGbaDriver.finishMultiplayer = netGbaFinishMulti;
	netGbaDriver.finishNormal8 = netGbaFinish8;
	netGbaDriver.finishNormal32 = netGbaFinish32;
	GBASIOSetDriver(&gba->sio, &netGbaDriver);
}
static void netGbaDetach(struct GBA* gba) {
	GBASIOSetDriver(&gba->sio, NULL);
}
#endif

/* 1 フレーム：細かい区切りごとに、届いたメッセージを処理する */
static void netRunFrame(void) {
	uint32_t start = core->frameCounter(core);
	while (core->frameCounter(core) == start && atomic_load(&running)) {
		netService();
		core->runLoop(core);
#ifdef MGBA_DEV
		netMultiPoll(false);
#endif
	}
	netMultiPoll(true);
	rfuNetFrame();
}

static bool netStart(int role, const char* addr, int port) {
	netRole = role;
	snprintf(netAddr, sizeof(netAddr), "%s", addr ? addr : "");
	netPort = port > 0 ? port : NET_PORT_DEFAULT;
	atomic_store(&netMyId, role == 0 ? 0 : 1);
	memset(netPeers, 0, sizeof(netPeers));
	for (int i = 0; i < NET_MAX_PEERS; ++i) {
		netPeers[i].fd = -1;
	}
	memset(netReply, 0, sizeof(netReply));
	memset(netSeen, 0, sizeof(netSeen));
	memset(netPending, 0, sizeof(netPending));
	netQHead = netQTail = 0;
	netGbReadyValid = false;
	netNormalPending = false;
	atomic_store(&netExchanges, 0);
	netAskedTransport = netTransport;
	netPunch = netTransport == NET_T_PUNCH;
	if (netPunch) {
		netTransport = NET_T_UDP;
	}
	netRelayAddrOk = false;
	netEndpointKnown = false;
	netMainDgram = false;
	netAutoProbeUs = -1;
	memset(netPunchTargetUsed, 0, sizeof(netPunchTargetUsed));
	memset(netMultiAnnFresh, 0, sizeof(netMultiAnnFresh));
	netAnnLast = -1;
	netAnnAfterFinal = false;
	atomic_store(&netSpecHits, 0);
	atomic_store(&netSpecWaits, 0);
	atomic_store(&netSpecMiss, 0);
	for (int i = 0; i < NET_MAX_PEERS; ++i) atomic_store(&netPingUs[i], 0);
	if (core->platform(core) == mPLATFORM_GBA) {
		netGbaAttach(core->board);
		rfuNetAttach(core->board); /* ワイヤレスアダプタを使うときはノーマルモードを差し替える */
	} else if (d7Enabled) {
		/* 4 人用アダプタ（DMG-07）：アダプタが時計を出すので、ふつうの GB の通信は使わない */
		netActive = true;
		d7Start();
		netActive = false;
	} else {
		memset(&netGbDriver, 0, sizeof(netGbDriver));
		netGbDriver.init = netGbInit;
		netGbDriver.deinit = netGbDeinit;
		netGbDriver.writeSB = netGbWriteSB;
		netGbDriver.writeSC = netGbWriteSC;
		struct GB* gb = core->board;
		GBSIOSetDriver(&gb->sio, &netGbDriver);
	}
	atomic_store(&netRunning, true);
	if (pthread_create(&netThread, NULL, netMain, NULL) != 0) {
		atomic_store(&netRunning, false);
		return false;
	}
	netThreadStarted = true;
	netActive = true;
	return true;
}

static void netStop(void) {
	if (!netActive) {
		return;
	}
	rfuNetStop();
	atomic_store(&netRunning, false);
	if (netThreadStarted) {
		pthread_join(netThread, NULL);
		netThreadStarted = false;
	}
	netCellClose();
	if (core) {
		if (core->platform(core) == mPLATFORM_GBA) {
			netGbaDetach(core->board);
		} else if (d7Active) {
			d7Stop();
		} else {
			struct GB* gb = core->board;
			GBSIOSetDriver(&gb->sio, NULL);
		}
	}
	netActive = false;
}

#endif
