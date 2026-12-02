/*
 * ロールバック通信（1 本のゲームを、離れた 2 人で一緒に遊ぶ）
 *
 *   通信ケーブルを使わないゲームでも、2 台が同じゲームを同じように動かし、
 *   ボタンだけを送り合う。1P（部屋を作る人）と 2P のボタンを合わせて 1 つのゲームに入れる
 *   （どのボタンを誰が受け持つかは選べる。両方とも全部にすると「2 人で 1 つのコントローラー」）。
 *
 *   相手のボタンが届くまで待つと遅くなるので、届いていない間は「前と同じ」と予想して進め、
 *   予想が外れていたら、保存しておいた状態に戻って正しいボタンで計算し直す（ロールバック）。
 *
 *   ・はじめに、部屋を作った側がゲームの状態（セーブデータ・時計を含む）を TCP で送る。
 *     入った側のセーブデータは上書きしない（メモリーの中だけで使う）。
 *   ・ボタンは毎フレーム UDP で送る（まだ届いたと言われていない分をまとめて送るので、なくなっても平気）。
 *   ・ときどき状態の CRC を比べ、ずれていたら部屋を作った側の状態に合わせ直す。
 *
 * mgba_jni.c から #include される（net.c のあと）。
 */
#ifndef ROLLBACK_C_INCLUDED
#define ROLLBACK_C_INCLUDED

#include <zlib.h>

#define RB_RING 32        /* 保存しておく状態の数（戻れるのは RB_RING - 2 フレームまで） */
#define RB_INPUTS 256     /* ボタンの記録（2 のべき乗） */
#define RB_PACKET_MAX 32  /* 1 回の UDP で送るボタンの数 */
#define RB_PORT_DEFAULT 7778

static bool rbActive = false;
static int rbRole = 0;                /* 0 = 部屋を作る（1P）、1 = 入る（2P） */
static char rbAddr[128];
static int rbPort = RB_PORT_DEFAULT;
static int rbDelay = 1;               /* 入力の遅れ（フレーム）。大きいほど巻き戻しが減る */
static int rbMaxRollback = 10;        /* これより先には進まず相手を待つ */
static uint16_t rbHostMask = 0x3FF;   /* 1P が受け持つボタン */
static uint16_t rbGuestMask = 0x3FF;  /* 2P が受け持つボタン */

static pthread_t rbThread;
static bool rbThreadStarted = false;
static atomic_bool rbRunning = false;
static pthread_mutex_t rbLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t rbTcpSendLock = PTHREAD_MUTEX_INITIALIZER;
static int rbListenFd = -1, rbTcpFd = -1, rbUdpFd = -1;
static struct sockaddr_in rbPeerUdp;
static bool rbPeerUdpKnown = false;
static atomic_bool rbPeerReady = false;   /* 1P：2P がつながり、同じゲームだと分かった */
static atomic_bool rbDisconnected = false;

/* エミュレーションのスレッドが使う */
static bool rbSynced = false;
static uint32_t rbFrame = 0;              /* 次に動かすフレーム */
static uint32_t rbConfirmed = 0;          /* これより前のフレームは相手のボタンも確定 */
static uint16_t rbLocal[RB_INPUTS];
static uint32_t rbLocalNext = 0;          /* 次に記録する自分のボタンのフレーム */
static uint16_t rbUsedRemote[RB_INPUTS];  /* 実際に使った相手のボタン（予想を含む） */
static void* rbStates[RB_RING];
static uint32_t rbStateFrame[RB_RING];
static size_t rbStateSize = 0;
static uint32_t rbStallCount = 0;
static uint32_t rbLastCrcFrame = 0;
static int rbPaceToggle = 0;

/* 受け取り用スレッドが書き、エミュレーションのスレッドが読む（rbLock） */
static uint16_t rbRemote[RB_INPUTS];
static uint32_t rbRemoteNext = 0;   /* ここより前の相手のボタンはそろっている */
static uint32_t rbPeerAck = 0;      /* 相手は自分のボタンをここより前まで受け取った */
static uint32_t rbEchoUs = 0;       /* 相手が最後に送ってきた時刻 */
static int64_t rbEchoAt = 0;        /* それを受け取った時刻 */
static atomic_int rbPingUs = 0;
static void* rbIncoming = NULL;     /* 2P：届いた状態（まだ使っていない） */
static size_t rbIncomingSize = 0;
static uint32_t rbIncomingFrame = 0;
static uint32_t rbIncomingRtc[2];
static bool rbIncomingNamed = false;
static uint32_t rbHostCrcFrame[8], rbHostCrc[8]; /* 2P：1P から届いた CRC */
static unsigned rbHostCrcPos = 0;
static atomic_bool rbResyncWanted = false;      /* 1P：2P からずれたと言われた */
static atomic_bool rbAcceptInputs = false;      /* 始めるまでは相手のボタンを受け取らない */

/* 統計 */
static atomic_uint rbRollbacks = 0, rbRolledFrames = 0, rbStalls = 0, rbDesyncs = 0, rbMaxRolled = 0;

/* ---------- TCP：[種類][長さ 4 バイト][中身] ---------- */
static bool rbSendAll(int fd, const void* data, size_t len) {
	const uint8_t* p = data;
	while (len) {
		ssize_t n = send(fd, p, len, MSG_NOSIGNAL);
		if (n <= 0) {
			if (n < 0 && errno == EINTR) continue;
			return false;
		}
		p += n;
		len -= (size_t) n;
	}
	return true;
}

static bool rbRecvAll(int fd, void* data, size_t len) {
	uint8_t* p = data;
	while (len) {
		ssize_t n = recv(fd, p, len, 0);
		if (n <= 0) {
			if (n < 0 && errno == EINTR) continue;
			return false;
		}
		p += n;
		len -= (size_t) n;
	}
	return true;
}

static bool rbTcpSend(uint8_t type, const void* a, size_t alen, const void* b, size_t blen) {
	uint8_t h[5] = { type, (uint8_t) (alen + blen), (uint8_t) ((alen + blen) >> 8), (uint8_t) ((alen + blen) >> 16), (uint8_t) ((alen + blen) >> 24) };
	pthread_mutex_lock(&rbTcpSendLock);
	int fd = rbTcpFd;
	bool ok = fd >= 0 && rbSendAll(fd, h, sizeof(h)) && (!alen || rbSendAll(fd, a, alen)) && (!blen || rbSendAll(fd, b, blen));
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

/* ---------- UDP：ボタンを送る ---------- */
/* ['U'][数][予備 2][最後のフレーム 4][受け取った 4][時刻 4][相手の時刻 4][その経過 4][ボタン × 数] */
static void rbSendInputs(uint32_t last, uint32_t first) {
	if (rbUdpFd < 0) return;
	uint8_t b[24 + RB_PACKET_MAX * 2];
	if (last + 1 < first) first = last + 1;
	uint32_t count = last + 1 - first;
	if (count > RB_PACKET_MAX) count = RB_PACKET_MAX;
	b[0] = 'U';
	b[1] = (uint8_t) count;
	b[2] = b[3] = 0;
	pthread_mutex_lock(&rbLock);
	uint32_t ack = rbRemoteNext;
	uint32_t echo = rbEchoUs;
	uint32_t age = rbEchoAt ? (uint32_t) ((nowNs() - rbEchoAt) / 1000) : 0xFFFFFFFFu;
	struct sockaddr_in peer = rbPeerUdp;
	bool known = rbPeerUdpKnown;
	pthread_mutex_unlock(&rbLock);
	rbPut32(b + 4, last);
	rbPut32(b + 8, ack);
	rbPut32(b + 12, (uint32_t) (nowNs() / 1000));
	rbPut32(b + 16, echo);
	rbPut32(b + 20, age);
	for (uint32_t i = 0; i < count; ++i) {
		uint16_t k = rbLocal[(last - count + 1 + i) & (RB_INPUTS - 1)];
		b[24 + i * 2] = (uint8_t) k;
		b[25 + i * 2] = (uint8_t) (k >> 8);
	}
	if (rbRole == 1) {
		send(rbUdpFd, b, 24 + count * 2, MSG_NOSIGNAL);
	} else if (known) {
		sendto(rbUdpFd, b, 24 + count * 2, 0, (struct sockaddr*) &peer, sizeof(peer));
	}
}

static void rbUdpReceived(const uint8_t* b, size_t n) {
	if (n < 24 || b[0] != 'U') return;
	uint32_t count = b[1];
	if (count > RB_PACKET_MAX || n < 24 + count * 2) return;
	uint32_t last = rbGet32(b + 4);
	uint32_t ack = rbGet32(b + 8);
	uint32_t theirTime = rbGet32(b + 12);
	uint32_t echo = rbGet32(b + 16);
	uint32_t age = rbGet32(b + 20);
	pthread_mutex_lock(&rbLock);
	if (count && atomic_load(&rbAcceptInputs)) {
		uint32_t first = last + 1 - count;
		/* そろっている所の続きだけ使う（その先は、間が届くまで待つ） */
		if (first <= rbRemoteNext && last + 1 > rbRemoteNext && last + 1 - rbRemoteNext < RB_INPUTS / 2) {
			for (uint32_t f = rbRemoteNext; f <= last; ++f) {
				uint32_t i = f - first;
				rbRemote[f & (RB_INPUTS - 1)] = (uint16_t) (b[24 + i * 2] | (b[25 + i * 2] << 8));
			}
			rbRemoteNext = last + 1;
		}
	}
	if (ack > rbPeerAck) rbPeerAck = ack;
	rbEchoUs = theirTime;
	rbEchoAt = nowNs();
	pthread_mutex_unlock(&rbLock);
	if (age != 0xFFFFFFFFu && echo) {
		uint32_t rtt = (uint32_t) (nowNs() / 1000) - echo - age;
		if (rtt < 5000000u) {
			int old = atomic_load(&rbPingUs);
			atomic_store(&rbPingUs, old ? (old * 7 + (int) rtt) / 8 : (int) rtt);
		}
	}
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

static void rbTcpMessage(uint8_t type, uint8_t* data, uint32_t len) {
	switch (type) {
	case 'R': /* 2P → 1P：あいさつ（ゲームの CRC） */
		if (rbRole == 0 && len >= 4) {
			uint32_t theirs = rbGet32(data);
			if (theirs != rbRomCrc()) {
				LOGE("ロールバック通信：相手のゲームが違います（同じ ROM を使ってください）");
				rbTcpSend('X', NULL, 0, NULL, 0);
				rbCloseTcp();
				return;
			}
			LOGI("ロールバック通信：2P がつながりました。ゲームの状態を送ります");
			atomic_store(&rbPeerReady, true);
		}
		break;
	case 'X':
		LOGE("ロールバック通信：相手のゲームが違うため、断られました");
		break;
	case 'S': /* 1P → 2P：状態 [フレーム 4][時計 8][名前つき 1][遅れ 1][1P のボタン 2][2P のボタン 2][予備 1][状態] */
		if (rbRole == 1 && len >= 20) {
			pthread_mutex_lock(&rbLock);
			free(rbIncoming);
			rbIncomingSize = len - 20;
			rbIncoming = malloc(rbIncomingSize ? rbIncomingSize : 1);
			if (rbIncoming) memcpy(rbIncoming, data + 20, rbIncomingSize);
			rbIncomingFrame = rbGet32(data);
			rbIncomingRtc[0] = rbGet32(data + 4);
			rbIncomingRtc[1] = rbGet32(data + 8);
			rbIncomingNamed = data[12] != 0;
			rbDelay = data[13];
			rbHostMask = (uint16_t) (data[14] | (data[15] << 8));
			rbGuestMask = (uint16_t) (data[16] | (data[17] << 8));
			pthread_mutex_unlock(&rbLock);
		}
		break;
	case 'C': /* 1P → 2P：状態の CRC [フレーム][CRC] */
		if (rbRole == 1 && len >= 8) {
			pthread_mutex_lock(&rbLock);
			rbHostCrcFrame[rbHostCrcPos & 7] = rbGet32(data);
			rbHostCrc[rbHostCrcPos & 7] = rbGet32(data + 4);
			++rbHostCrcPos;
			pthread_mutex_unlock(&rbLock);
		}
		break;
	case 'D': /* 2P → 1P：ずれた */
		if (rbRole == 0) atomic_store(&rbResyncWanted, true);
		break;
	default:
		break;
	}
}

#ifdef MGBA_TEST_HOST
static uint16_t rbTestKeys[4096];
/* テスト用：届くのを遅らせる・なくす */
static int rbTestLagMs = 0, rbTestDrop = 0;
struct RbTestPkt { int64_t due; size_t n; uint8_t b[24 + RB_PACKET_MAX * 2]; };
static struct RbTestPkt rbTestQ[512];
static unsigned rbTestQh = 0, rbTestQt = 0;
static void rbTestQueue(const uint8_t* b, size_t n) {
	if (rbTestDrop > 0 && rand() % 100 < rbTestDrop) return;
	if (rbTestQt - rbTestQh >= 512) return;
	struct RbTestPkt* p = &rbTestQ[rbTestQt++ % 512];
	p->due = nowNs() + (int64_t) rbTestLagMs * 1000000LL + (rand() % 3) * 1000000LL;
	p->n = n;
	memcpy(p->b, b, n);
}
static void rbTestDeliver(void) {
	while (rbTestQh != rbTestQt && rbTestQ[rbTestQh % 512].due <= nowNs()) {
		rbUdpReceived(rbTestQ[rbTestQh % 512].b, rbTestQ[rbTestQh % 512].n);
		++rbTestQh;
	}
}
#endif

static void* rbMain(void* arg) {
	(void) arg;
	uint8_t* buf = NULL;
	size_t bufCap = 0;
	int64_t lastHello = 0;
	while (atomic_load(&rbRunning)) {
		/* ---- つなぐ ---- */
		if (rbRole == 0) {
			if (rbListenFd < 0) {
				int fd = socket(AF_INET, SOCK_STREAM, 0);
				int one = 1;
				setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
				struct sockaddr_in a;
				memset(&a, 0, sizeof(a));
				a.sin_family = AF_INET;
				a.sin_addr.s_addr = htonl(INADDR_ANY);
				a.sin_port = htons((uint16_t) rbPort);
				int u = socket(AF_INET, SOCK_DGRAM, 0);
				setsockopt(u, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
				if (bind(fd, (struct sockaddr*) &a, sizeof(a)) < 0 || listen(fd, 1) < 0 || bind(u, (struct sockaddr*) &a, sizeof(a)) < 0) {
					LOGE("ロールバック通信：部屋を作れませんでした（ポート %d が使えません）", rbPort);
					close(fd);
					close(u);
					usleep(1000000);
					continue;
				}
				rbListenFd = fd;
				rbUdpFd = u;
				LOGI("ロールバック通信：部屋を作りました（ポート %d、TCP と UDP）。2P を待っています", rbPort);
			}
		} else if (rbTcpFd < 0) {
			struct sockaddr_in a;
			if (!netResolve(rbAddr, rbPort, &a)) {
				usleep(1000000);
				continue;
			}
			int fd = socket(AF_INET, SOCK_STREAM, 0);
			if (connect(fd, (struct sockaddr*) &a, sizeof(a)) != 0) {
				close(fd);
				usleep(1000000);
				continue;
			}
			netSetNoDelay(fd);
			if (rbUdpFd >= 0) close(rbUdpFd);
			rbUdpFd = socket(AF_INET, SOCK_DGRAM, 0);
			connect(rbUdpFd, (struct sockaddr*) &a, sizeof(a));
			pthread_mutex_lock(&rbTcpSendLock);
			rbTcpFd = fd;
			pthread_mutex_unlock(&rbTcpSendLock);
			uint8_t hello[8];
			rbPut32(hello, rbRomCrc());
			rbPut32(hello + 4, 1); /* 版 */
			rbTcpSend('R', hello, sizeof(hello), NULL, 0);
			atomic_store(&rbDisconnected, false);
			LOGI("ロールバック通信：部屋（%s）につながりました。ゲームの状態を待っています", rbAddr);
		}
		/* 2P：1P が UDP の住所を知るまで空の送信をする */
		if (rbRole == 1 && rbUdpFd >= 0 && !rbSynced && nowNs() - lastHello > 100000000LL) {
			rbSendInputs(0, 1);
			lastHello = nowNs();
		}

#ifdef MGBA_TEST_HOST
		rbTestDeliver();
#endif
		/* ---- 受け取る ---- */
		struct pollfd pf[3];
		int kinds[3];
		int n = 0;
		if (rbListenFd >= 0 && rbTcpFd < 0) { pf[n].fd = rbListenFd; pf[n].events = POLLIN; kinds[n++] = 0; }
		if (rbTcpFd >= 0) { pf[n].fd = rbTcpFd; pf[n].events = POLLIN; kinds[n++] = 1; }
		if (rbUdpFd >= 0) { pf[n].fd = rbUdpFd; pf[n].events = POLLIN; kinds[n++] = 2; }
		if (!n || poll(pf, (nfds_t) n, 1) <= 0) {
			if (!n) usleep(20000);
			continue;
		}
		for (int k = 0; k < n; ++k) {
			if (!(pf[k].revents & (POLLIN | POLLHUP | POLLERR))) continue;
			if (kinds[k] == 0) {
				struct sockaddr_in from;
				socklen_t fl = sizeof(from);
				int fd = accept(rbListenFd, (struct sockaddr*) &from, &fl);
				if (fd < 0) continue;
				netSetNoDelay(fd);
				pthread_mutex_lock(&rbLock);
				rbPeerUdpKnown = false;
				rbPeerUdp = from; /* UDP のポートは最初の送信で分かる。IP だけ覚える */
				pthread_mutex_unlock(&rbLock);
				pthread_mutex_lock(&rbTcpSendLock);
				rbTcpFd = fd;
				pthread_mutex_unlock(&rbTcpSendLock);
				atomic_store(&rbDisconnected, false);
			} else if (kinds[k] == 1) {
				uint8_t h[5];
				if (!rbRecvAll(rbTcpFd, h, 5)) {
					LOGI("ロールバック通信：相手との接続が切れました");
					rbCloseTcp();
					atomic_store(&rbPeerReady, false);
					atomic_store(&rbDisconnected, true);
					continue;
				}
				uint32_t len = rbGet32(h + 1);
				if (len > 64u * 1024 * 1024) {
					rbCloseTcp();
					atomic_store(&rbDisconnected, true);
					continue;
				}
				if (len > bufCap) {
					uint8_t* nb = realloc(buf, len);
					if (!nb) { rbCloseTcp(); continue; }
					buf = nb;
					bufCap = len;
				}
				if (len && !rbRecvAll(rbTcpFd, buf, len)) {
					rbCloseTcp();
					atomic_store(&rbPeerReady, false);
					atomic_store(&rbDisconnected, true);
					continue;
				}
				rbTcpMessage(h[0], buf, len);
			} else {
				uint8_t b[24 + RB_PACKET_MAX * 2];
				struct sockaddr_in from;
				socklen_t fl = sizeof(from);
				ssize_t r = recvfrom(rbUdpFd, b, sizeof(b), 0, (struct sockaddr*) &from, &fl);
				if (r <= 0) continue;
				if (rbRole == 0) {
					pthread_mutex_lock(&rbLock);
					bool ok = rbTcpFd >= 0 && from.sin_addr.s_addr == rbPeerUdp.sin_addr.s_addr;
					if (ok && (!rbPeerUdpKnown || rbPeerUdp.sin_port != from.sin_port)) {
						rbPeerUdp = from;
						rbPeerUdpKnown = true;
					}
					pthread_mutex_unlock(&rbLock);
					if (!ok) continue;
				}
#ifdef MGBA_TEST_HOST
				if (rbTestLagMs > 0 || rbTestDrop > 0) {
					rbTestQueue(b, (size_t) r);
					continue;
				}
#endif
				rbUdpReceived(b, (size_t) r);
			}
		}
	}
	free(buf);
	rbCloseTcp();
	if (rbListenFd >= 0) { close(rbListenFd); rbListenFd = -1; }
	if (rbUdpFd >= 0) { close(rbUdpFd); rbUdpFd = -1; }
	return NULL;
}

/* ---------- 状態の保存・読み込み ---------- */
static bool rbEnsureStates(void) {
	size_t size = core->stateSize(core);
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
	int i = (int) (f % RB_RING);
	if (core->saveState(core, rbStates[i])) {
		rbStateFrame[i] = f;
	} else {
		rbStateFrame[i] = 0xFFFFFFFFu;
	}
}

static bool rbHaveState(uint32_t f) {
	return rbStateSize && rbStateFrame[f % RB_RING] == f;
}

static uint16_t rbCombine(uint16_t local, uint16_t remote) {
	uint16_t host = rbRole == 0 ? local : remote;
	uint16_t guest = rbRole == 0 ? remote : local;
	return (uint16_t) ((host & rbHostMask) | (guest & rbGuestMask));
}

/* 同期の始まり：両方が同じフレーム番号・同じ入力の記録から始める */
static void rbBegin(uint32_t frame) {
	rbFrame = frame;
	rbConfirmed = frame;
	rbLastCrcFrame = frame;
	memset(rbLocal, 0, sizeof(rbLocal));
	rbLocalNext = frame + (uint32_t) rbDelay;
	memset(rbUsedRemote, 0, sizeof(rbUsedRemote));
	for (int i = 0; i < RB_RING; ++i) rbStateFrame[i] = 0xFFFFFFFFu;
	pthread_mutex_lock(&rbLock);
	memset(rbRemote, 0, sizeof(rbRemote));
	rbRemoteNext = frame + (uint32_t) rbDelay; /* はじめの「遅れ」の分は、どちらもボタンなし */
	rbPeerAck = frame;
	rbHostCrcPos = 0;
	atomic_store(&rbAcceptInputs, true);
	pthread_mutex_unlock(&rbLock);
	rbSynced = true;
}

/* 1P：今の状態（セーブデータ・時計を含む）を送って始める */
static void rbHostSendInitial(void) {
	/* 時計は「ゲームの中の時間で進む」にそろえる（両方で同じになるように） */
	int64_t epochMs = (int64_t) time(NULL) * 1000LL;
	uint64_t frames = core->frameCounter(core);
	epochMs -= (int64_t) (frames * (uint64_t) core->frameCycles(core) * 1000ULL / (uint64_t) core->frequency(core));
	core->rtc.override = RTC_FAKE_EPOCH;
	core->rtc.value = epochMs;
	struct VFile* vf = VFileMemChunk(NULL, 0);
	if (!vf) return;
	if (!mCoreSaveStateNamed(core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC)) {
		vf->close(vf);
		return;
	}
	size_t size = (size_t) vf->size(vf);
	void* data = malloc(size ? size : 1);
	vf->seek(vf, 0, SEEK_SET);
	vf->read(vf, data, size);
	vf->close(vf);
	uint8_t h[20] = { 0 };
	rbPut32(h, 0);
	rbPut32(h + 4, (uint32_t) epochMs);
	rbPut32(h + 8, (uint32_t) ((uint64_t) epochMs >> 32));
	h[12] = 1;
	h[13] = (uint8_t) rbDelay;
	h[14] = (uint8_t) rbHostMask;
	h[15] = (uint8_t) (rbHostMask >> 8);
	h[16] = (uint8_t) rbGuestMask;
	h[17] = (uint8_t) (rbGuestMask >> 8);
	/* 送った瞬間の状態から始める（読み直して、2P と完全に同じにする。セーブデータには触れない） */
	if (rbEnsureStates() && core->saveState(core, rbStates[0])) {
		core->loadState(core, rbStates[0]);
	}
	bool ok = rbTcpSend('S', h, sizeof(h), data, size);
	free(data);
	if (ok) {
		rbBegin(0);
		LOGI("ロールバック通信：始めました（入力の遅れ %d フレーム）", rbDelay);
	}
}

/* 1P：ずれたと言われたので、確定している状態を送り直す */
static void rbHostResync(void) {
	uint32_t c = rbConfirmed;
	if (!rbHaveState(c)) {
		/* 確定した状態がもう残っていない：今の状態を確定させてから送る（次のフレームで） */
		return;
	}
	atomic_store(&rbResyncWanted, false);
	uint8_t h[20] = { 0 };
	rbPut32(h, c);
	rbPut32(h + 4, (uint32_t) core->rtc.value);
	rbPut32(h + 8, (uint32_t) ((uint64_t) core->rtc.value >> 32));
	h[12] = 0;
	h[13] = (uint8_t) rbDelay;
	h[14] = (uint8_t) rbHostMask;
	h[15] = (uint8_t) (rbHostMask >> 8);
	h[16] = (uint8_t) rbGuestMask;
	h[17] = (uint8_t) (rbGuestMask >> 8);
	rbTcpSend('S', h, sizeof(h), rbStates[c % RB_RING], rbStateSize);
	LOGI("ロールバック通信：2P とずれたので、フレーム %u の状態を送り直しました", c);
}

/* 1 フレームぶん動かす（巻き戻しのやり直し中は音を捨てる） */
static void rbStep(uint32_t f, uint16_t remote, bool resim) {
	rbSaveAt(f);
#ifdef MGBA_TEST_HOST
	if (getenv("RBDUMP") && (f == 0 || f == 1 || f == 30)) { char n[64]; snprintf(n, sizeof n, "/tmp/rbs_%d_%u.bin", rbRole, f); FILE* fp = fopen(n, "wb"); fwrite(rbStates[f % RB_RING], 1, rbStateSize, fp); fclose(fp); }
#endif
	rbUsedRemote[f & (RB_INPUTS - 1)] = remote;
	core->setKeys(core, rbCombine(rbLocal[f & (RB_INPUTS - 1)], remote));
#ifdef MGBA_TEST_HOST
	if (f < 4096) rbTestKeys[f] = rbCombine(rbLocal[f & (RB_INPUTS - 1)], remote) | 0x8000;
#endif
	core->runFrame(core);
	if (resim) {
		drainAudio(false);
	}
}

/* やり直す：from から rbFrame の手前まで、今わかっている相手のボタンで計算し直す */
static void rbResimulate(uint32_t from, const uint16_t* remote, uint32_t remoteNext, uint16_t predicted) {
	if (!rbHaveState(from)) return;
	core->loadState(core, rbStates[from % RB_RING]);
	for (uint32_t f = from; f < rbFrame; ++f) {
		uint16_t r = f < remoteNext ? remote[f & (RB_INPUTS - 1)] : predicted;
		rbStep(f, r, true);
	}
	uint32_t n = rbFrame - from;
	atomic_fetch_add(&rbRollbacks, 1);
	atomic_fetch_add(&rbRolledFrames, n);
	if (n > atomic_load(&rbMaxRolled)) atomic_store(&rbMaxRolled, n);
}

static uint32_t rbStateCrc(uint32_t f) {
	return (uint32_t) crc32(0L, rbStates[f % RB_RING], (uInt) rbStateSize);
}

/* 2P：届いた状態を使う（はじめ・合わせ直し） */
static bool rbGuestApplyIncoming(void) {
	pthread_mutex_lock(&rbLock);
	void* data = rbIncoming;
	size_t size = rbIncomingSize;
	uint32_t frame = rbIncomingFrame;
	bool named = rbIncomingNamed;
	int64_t rtc = (int64_t) ((uint64_t) rbIncomingRtc[0] | ((uint64_t) rbIncomingRtc[1] << 32));
	rbIncoming = NULL;
	pthread_mutex_unlock(&rbLock);
	if (!data) return false;
	bool ok;
	core->rtc.override = RTC_FAKE_EPOCH;
	core->rtc.value = rtc;
	if (named) {
		/* セーブデータはメモリーの中だけで使う（2P のセーブファイルは書き換えない） */
		struct VFile* vf = VFileMemChunk(data, size);
		ok = vf && mCoreLoadStateNamed(core, vf, SAVESTATE_RTC);
		if (vf) vf->close(vf);
		if (ok) {
			rbBegin(frame);
			LOGI("ロールバック通信：始めました（入力の遅れ %d フレーム）", rbDelay);
		}
	} else {
		/* 合わせ直し：その時点に戻って、手元のボタンの記録で今まで計算し直す */
		ok = size == rbStateSize && core->loadState(core, data);
		if (ok && rbSynced && frame <= rbFrame && rbFrame - frame < RB_INPUTS / 2) {
			uint32_t now = rbFrame;
			rbFrame = frame;
			rbConfirmed = frame;
			static uint16_t rem[RB_INPUTS];
			pthread_mutex_lock(&rbLock);
			uint32_t rn = rbRemoteNext;
			memcpy(rem, rbRemote, sizeof(rem));
			pthread_mutex_unlock(&rbLock);
			uint16_t pred = rn ? rem[(rn - 1) & (RB_INPUTS - 1)] : 0;
			while (rbFrame < now) {
				uint32_t f = rbFrame;
				rbStep(f, f < rn ? rem[f & (RB_INPUTS - 1)] : pred, true);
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
	if (c < rbLastCrcFrame + 60 || !rbHaveState(c)) return;
	if (rbRole == 0) {
		uint8_t m[8];
		rbPut32(m, c);
		rbPut32(m + 4, rbStateCrc(c));
		rbTcpSend('C', m, sizeof(m), NULL, 0);
		rbLastCrcFrame = c;
		return;
	}
	/* 2P：1P から届いた CRC のうち、手元に確定した状態があるものと比べる */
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
		if (rbStateCrc(f) != crcs[i]) {
			atomic_fetch_add(&rbDesyncs, 1);
			LOGI("ロールバック通信：1P とずれました（フレーム %u）。合わせ直します", f);
			rbTcpSend('D', NULL, 0, NULL, 0);
		}
		break;
	}
}

/* 動かさなかったフレームの分、無音を入れる（音に合わせて進むので、こうしないと時間が止まらず足並みがそろわない） */
static void rbStallFill(void) {
	static int16_t silence[192000 / 60 * 2];
	ringPush(silence, (unsigned) (SAMPLE_RATE / 60));
}

/* 1 フレーム（runOneFrame から呼ばれる）。動かさなかったら false */
static bool rbRunFrame(unsigned localKeys) {
	if (atomic_load(&rbDisconnected) && rbSynced) {
		rbSynced = false;
		atomic_store(&rbAcceptInputs, false);
		LOGI("ロールバック通信：ひとりで続けます");
	}
	if (rbRole == 1) {
		if (rbGuestApplyIncoming() && !rbSynced) {
			return false;
		}
		if (!rbSynced) {
			return false; /* 1P の状態が届くまで止まっている */
		}
	} else if (!rbSynced) {
		if (atomic_load(&rbPeerReady)) {
			atomic_store(&rbPeerReady, false);
			if (rbEnsureStates()) {
				rbHostSendInitial();
			}
		}
		if (!rbSynced) {
			core->setKeys(core, (uint16_t) localKeys);
			core->runFrame(core);
			return true;
		}
	}
	if (!rbEnsureStates()) return false;
	if (rbRole == 0 && atomic_load(&rbResyncWanted)) {
		rbHostResync();
	}

	uint32_t F = rbFrame;
	/* 1. 自分のボタンを「遅れ」の先のフレームに記録して送る */
	uint32_t target = F + (uint32_t) rbDelay;
	if (target >= rbLocalNext) {
		/* 一度送ったボタンは変えない（待っていて同じフレームをもう一度通るときのため） */
		rbLocal[target & (RB_INPUTS - 1)] = (uint16_t) localKeys;
		rbLocalNext = target + 1;
	}
	pthread_mutex_lock(&rbLock);
	uint32_t acked = rbPeerAck;
	pthread_mutex_unlock(&rbLock);
	uint32_t first = target + 1 >= RB_PACKET_MAX ? target + 1 - RB_PACKET_MAX : 0;
	if (acked > first) first = acked;
	rbSendInputs(target, first);

	/* 2. 相手より進みすぎたら待つ */
	int64_t waitUntil = nowNs() + 12000000LL;
	uint32_t rn;
	for (;;) {
		pthread_mutex_lock(&rbLock);
		rn = rbRemoteNext;
		pthread_mutex_unlock(&rbLock);
		if (F < rn + (uint32_t) rbMaxRollback || !atomic_load(&running) || atomic_load(&paused) || nowNs() > waitUntil) break;
		struct timespec ts = { 0, 500000 };
		nanosleep(&ts, NULL);
	}
	if (F >= rn + (uint32_t) rbMaxRollback) {
		atomic_fetch_add(&rbStalls, 1);
		++rbStallCount;
		rbStallFill();
		return false;
	}
	/* 少しだけ相手より先に進んでいるなら、ときどき 1 フレーム待って足並みをそろえる */
	int pingFrames = atomic_load(&rbPingUs) / 16742;
	if (rn + 2 + (uint32_t) (pingFrames / 2) + (uint32_t) rbDelay < F && (rbPaceToggle++ & 3) == 0) {
		atomic_fetch_add(&rbStalls, 1);
		rbStallFill();
		return false;
	}

#ifdef MGBA_TEST_HOST
	if (getenv("RBDEBUG") && F % 30 == 0) printf("[%d] F=%u rn=%u ping=%d stalls=%u\n", rbRole, F, rn, atomic_load(&rbPingUs), atomic_load(&rbStalls));
#endif
	/* 3. 予想が外れていたら巻き戻す */
	pthread_mutex_lock(&rbLock);
	rn = rbRemoteNext;
	uint16_t remoteCopy[RB_INPUTS];
	memcpy(remoteCopy, rbRemote, sizeof(remoteCopy));
	pthread_mutex_unlock(&rbLock);
	uint32_t known = rn < F ? rn : F;
	for (uint32_t f = rbConfirmed; f < known; ++f) {
		if (rbUsedRemote[f & (RB_INPUTS - 1)] != remoteCopy[f & (RB_INPUTS - 1)]) {
			uint16_t pred = rn ? remoteCopy[(rn - 1) & (RB_INPUTS - 1)] : 0;
			rbResimulate(f, remoteCopy, rn, pred);
			break;
		}
	}
	if (known > rbConfirmed) rbConfirmed = known;

	/* 4. このフレームを動かす（相手のボタンが未着なら、最後に届いたものと同じと予想） */
	uint16_t remote = F < rn ? remoteCopy[F & (RB_INPUTS - 1)] : (rn ? remoteCopy[(rn - 1) & (RB_INPUTS - 1)] : 0);
	rbStep(F, remote, false);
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
	rbSynced = false;
	rbPeerUdpKnown = false;
	atomic_store(&rbPeerReady, false);
	atomic_store(&rbDisconnected, false);
	atomic_store(&rbResyncWanted, false);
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
	pthread_mutex_unlock(&rbLock);
	rbSynced = false;
	rbActive = false;
}

#endif
