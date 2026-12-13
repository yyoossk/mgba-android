/* rfu.c — GBA ワイヤレスアダプタ（AGB-015 / RFU）のエミュレーション
 *
 * ゲーム側のライブラリ（librfu / AgbRfu）が話す STWI プロトコルをそのまま受ける。
 *   ・ログイン（checkID）：送られてきた 32bit ワードに対して swap16 したものを返す
 *     （NINTENDO のキーと RFU_ID 0x8001 の照合はゲーム側が行う）
 *   ・コマンド層：ヘッダー 0x9966xxxx を受け、パラメータ受信中は 0x80000000 を返し、
 *     応答ヘッダー 0x9966rrcc（cc = コマンド + 0x80、rr = 応答ワード数）のあとに応答を返す
 *   ・データ（LL フレーム）はゲーム側が組み立てるので、アダプタは相手へそのまま運ぶ
 *   ・アダプタから時計を出す通知（MS 切り替え後のスレーブ転送）はタイミングイベントで届ける
 *
 * 「空気」は 2 通り。
 *   ・同じ端末の通信ケーブル（linkStart の追加コア）：プロセス内の共有テーブルで直接運ぶ
 *   ・ネット対戦（net.c のメッセージ）：ホストを中継点にしてビーコン・接続・フレームを運ぶ
 *     （ゲスト同士は直接届かない作りなので、宛先の RFU ID でホストが振り分ける）
 *
 * 有効化はゲームごとの設定「ワイヤレスアダプタ」（android.rfu=1）のときだけ。
 * つながっていないときはドライバー自体を付けないので、ほかの SIO 機器には触れない。
 */

/* ---- STWI コマンド ---- */
#define RFU_CMD_RESET            0x10
#define RFU_CMD_LINK_STATUS      0x11
#define RFU_CMD_VERSION_STATUS   0x12
#define RFU_CMD_SYSTEM_STATUS    0x13
#define RFU_CMD_SLOT_STATUS      0x14
#define RFU_CMD_CONFIG_STATUS    0x15
#define RFU_CMD_GAME_CONFIG      0x16
#define RFU_CMD_SYSTEM_CONFIG    0x17
#define RFU_CMD_SC_START         0x19
#define RFU_CMD_SC_POLL          0x1A
#define RFU_CMD_SC_END           0x1B
#define RFU_CMD_SP_START         0x1C
#define RFU_CMD_SP_POLL          0x1D
#define RFU_CMD_SP_END           0x1E
#define RFU_CMD_CP_START         0x1F
#define RFU_CMD_CP_POLL          0x20
#define RFU_CMD_CP_END           0x21
#define RFU_CMD_DATA_TX          0x24
#define RFU_CMD_DATA_TX_CHANGE   0x25
#define RFU_CMD_DATA_RX          0x26
#define RFU_CMD_MS_CHANGE        0x27
#define RFU_CMD_DATA_READY_CHG   0x28
#define RFU_CMD_DISCONNECT       0x30
#define RFU_CMD_TEST_MODE        0x31
#define RFU_CMD_CPR_START        0x32
#define RFU_CMD_CPR_POLL         0x33
#define RFU_CMD_CPR_END          0x34
#define RFU_CMD_UNK35            0x35
#define RFU_CMD_RESUME_RETX      0x37
#define RFU_CMD_STOP_MODE        0x3D

#define RFU_REASON_DISCONNECTED  0x00
#define RFU_REASON_LINK_LOSS     0x01

#define RFU_MAX_ADAPTERS  5   /* 0 = 本体（単体・ネット）、1..4 = 通信ケーブルの 1P..4P */
#define RFU_MAX_NODES     8
#define RFU_MAX_CHILDREN  4
#define RFU_FRAME_WORDS   24  /* LL フレームの最大（親 87 バイト） */
#define RFU_INBOX         8
#define RFU_NOTICES       8
#define RFU_MAX_PARAMS    32

struct RfuFrame {
	uint32_t words[RFU_FRAME_WORDS];
	uint8_t nWords;
};

struct RfuNotice {
	uint32_t hdr;
	uint32_t param;
	uint8_t nWords; /* 1 = ヘッダーだけ、2 = パラメータつき */
};

struct RfuAdapter {
	struct GBASIODriver drv; /* 必ず先頭：ドライバーからアダプタを逆引きする */
	bool used;
	struct mTimingEvent event;
	bool netBridge;          /* ネット対戦用のアダプタか */
	int node;                /* 空中テーブルでの自分の番号 */
	uint16_t id;             /* このアダプタの ID（ゲームに見える） */
	/* STWI の状態 */
	int stwiState;           /* 0=待ち 1=パラメータ受信 2=応答ヘッダー 3=応答送信 */
	uint8_t cmd;
	uint8_t ackCmd;
	int paramsNeed;
	int paramsHave;
	uint32_t params[RFU_MAX_PARAMS];
	uint32_t reply[40];
	int replyLen;
	int replyPos;
	uint32_t prevIn;         /* ログイン照合用：前に受けたワード */
	/* ゲームから受けた設定 */
	uint8_t gameData[24];
	bool gameConfigured;
	uint32_t sysConfig;
	/* 役割と接続 */
	int role;                /* 0=未定 1=親 2=子 */
	bool searching;          /* SC：ビーコンを出して接続を受ける */
	bool scanning;           /* SP：親を探している */
	struct { bool used; int node; } children[RFU_MAX_CHILDREN];
	int parentNode;          /* 子のときの親ノード（-1 = なし） */
	int mySlot;
	int connState;           /* 子：0=なし 1=接続中 2=接続済み */
	uint16_t connectTarget;
	int recoverySlot;        /* CPR：復帰先スロット（-1 = なし） */
	/* 受けた LL フレーム */
	struct RfuFrame inbox[RFU_INBOX];
	int inboxHead;
	int inboxTail;
	/* アダプタ→GBA の通知（スレーブ転送で届ける） */
	struct RfuNotice notices[RFU_NOTICES];
	int noticeHead;
	int noticeTail;
	bool dataNoticeQueued;
	/* スレーブ配送 */
	bool slaveArmed;
	int slaveState;          /* 0=次の通知のヘッダー 1=ACK 待ち 2=最終 ACK 待ち 3=この回は終わり */
	struct RfuNotice curNotice;
	bool curSynthetic;       /* 0x27（切り替えだけの通知）か */
	bool eventOn;
	int unarmedFires;
	uint32_t devRecv;        /* 開発版コア：親転送の受け取り値 */
};

struct RfuNode {
	bool present;
	bool remote;             /* ネット越しの相手 */
	uint16_t id;
	uint8_t gameData[24];
	bool beaconing;
	int adapter;             /* ローカルアダプタの番号（-1 = リモート） */
	int netPeer;             /* リモートのときのネット番号 */
	int lastBeaconFrame;     /* リモートの鮮度（フレーム数） */
};

static bool rfuEnabled = false;
static struct RfuAdapter rfuAdapters[RFU_MAX_ADAPTERS];
static struct RfuNode rfuNodes[RFU_MAX_NODES];
static pthread_mutex_t rfuLock = PTHREAD_MUTEX_INITIALIZER;
static int rfuFrameCount = 0;
static uint8_t rfuBridgeTag = 0;

/* ネット橋渡しの包み（net.c のメッセージで運ぶ） */
enum {
	RFU_PKT_BEACON = 1,   /* 中身 = ゲーム情報 24 バイト */
	RFU_PKT_BEACON_REQ = 2,
	RFU_PKT_CONNECT = 3,  /* 中身 = 子 ID（2）+ 親 ID（2） */
	RFU_PKT_ACCEPT = 4,   /* 中身 = 子 ID（2）+ スロット（1）+ 0（1） */
	RFU_PKT_FRAME_UP = 5, /* 中身 = 親 ID（2）+ 子 ID（2）+ LL フレーム */
	RFU_PKT_FRAME_DOWN = 6,/* 中身 = 親 ID（2）+ 0（2）+ LL フレーム */
	RFU_PKT_DISCONNECT = 7/* 中身 = 切れた ID（2）+ スロットの印（1）+ 理由（1） */
};
#define NM_RFU_HEAD 'v'
#define NM_RFU_DATA 'w'

static void rfuAirDropAdapter(struct RfuAdapter* a, uint8_t reason);
static void rfuBridgeSend(int toPeer, uint8_t kind, uint16_t srcId, const uint8_t* payload, int len);
static void rfuPumpSchedule(struct RfuAdapter* a);

/* ---------- 小物 ---------- */

static struct RfuAdapter* rfuFromDriver(struct GBASIODriver* d) {
	return (struct RfuAdapter*) d; /* drv は先頭メンバ */
}

static uint16_t rfuGenId(int seed) {
	uint32_t x = (uint32_t) nowNs() ^ ((uint32_t) atomic_load(&netMyId) << 20) ^ ((uint32_t) seed * 0x9E3779B9u);
	x ^= x >> 13;
	x *= 0x5BD1E995u;
	x ^= x >> 15;
	uint16_t id = (uint16_t) (x & 0x7FFF);
	if (!id) {
		id = 0x2B4D;
	}
	/* 同じ空気の中で重ならないようにする */
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (rfuNodes[i].present && rfuNodes[i].id == id) {
			id = (uint16_t) (id + 0x101);
			if (!id) {
				id = 0x2B4D;
			}
			i = -1;
		}
	}
	return id;
}

static int rfuNodeOfAdapter(struct RfuAdapter* a) {
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (rfuNodes[i].present && !rfuNodes[i].remote && rfuNodes[i].adapter == (int) (a - rfuAdapters)) {
			return i;
		}
	}
	return -1;
}

static int rfuNodeAlloc(void) {
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (!rfuNodes[i].present) {
			return i;
		}
	}
	return -1;
}

static int rfuNodeById(uint16_t id) {
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (rfuNodes[i].present && rfuNodes[i].id == id) {
			return i;
		}
	}
	return -1;
}

static int rfuNodeByPeer(int peer) {
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (rfuNodes[i].present && rfuNodes[i].remote && rfuNodes[i].netPeer == peer) {
			return i;
		}
	}
	return -1;
}

/* 自分のノードにゲーム情報を出す（探す側から見えるように） */
static void rfuNodePublish(struct RfuAdapter* a) {
	int n = rfuNodeOfAdapter(a);
	if (n < 0) {
		return;
	}
	pthread_mutex_lock(&rfuLock);
	rfuNodes[n].id = a->id;
	memcpy(rfuNodes[n].gameData, a->gameData, sizeof(a->gameData));
	rfuNodes[n].beaconing = a->searching;
	pthread_mutex_unlock(&rfuLock);
}

/* ---------- 通知とフレームの受け渡し ---------- */

static void rfuQueueNotice(struct RfuAdapter* a, uint32_t hdr, uint32_t param, uint8_t nWords) {
	pthread_mutex_lock(&rfuLock);
	int next = (a->noticeTail + 1) % RFU_NOTICES;
	if (next != a->noticeHead) {
		a->notices[a->noticeTail].hdr = hdr;
		a->notices[a->noticeTail].param = param;
		a->notices[a->noticeTail].nWords = nWords;
		a->noticeTail = next;
		if ((hdr & 0xFF) == RFU_CMD_DATA_READY_CHG) {
			a->dataNoticeQueued = true;
		}
	}
	pthread_mutex_unlock(&rfuLock);
}

static void rfuQueueDisconnectNotice(struct RfuAdapter* a, int bmSlot, uint8_t reason) {
	uint32_t param = (uint32_t) (bmSlot & 0xFF) | ((uint32_t) reason << 8);
	rfuQueueNotice(a, 0x99660000u | (1u << 8) | 0x29u, param, 2);
}

static void rfuEnqueueFrame(struct RfuAdapter* a, const uint32_t* words, int nWords) {
	if (nWords <= 0) {
		return;
	}
	if (nWords > RFU_FRAME_WORDS) {
		nWords = RFU_FRAME_WORDS;
	}
	pthread_mutex_lock(&rfuLock);
	int next = (a->inboxTail + 1) % RFU_INBOX;
	if (next != a->inboxHead) {
		memcpy(a->inbox[a->inboxTail].words, words, (size_t) nWords * 4);
		a->inbox[a->inboxTail].nWords = (uint8_t) nWords;
		a->inboxTail = next;
	}
	bool needNotice = !a->dataNoticeQueued;
	pthread_mutex_unlock(&rfuLock);
	if (needNotice) {
		rfuQueueNotice(a, 0x99660000u | RFU_CMD_DATA_READY_CHG, 0, 1);
	}
}

/* 相手ノードへ LL フレームを届ける（ローカルは直接、リモートは橋渡し） */
static void rfuDeliverToNode(struct RfuAdapter* from, int node, const uint32_t* words, int nWords, bool up) {
	if (node < 0 || node >= RFU_MAX_NODES) {
		return;
	}
	/* ワード数はゲーム側のヘッダー由来で信用できない：包みの大きさ（RFU_FRAME_WORDS）に収める
	 * （ローカル側の rfuEnqueueFrame と同じ上限。超えると payload へのはみ出し書きになる） */
	if (nWords > RFU_FRAME_WORDS) {
		nWords = RFU_FRAME_WORDS;
	}
	if (nWords <= 0) {
		return;
	}
	pthread_mutex_lock(&rfuLock);
	struct RfuNode nd = rfuNodes[node];
	pthread_mutex_unlock(&rfuLock);
	if (!nd.present) {
		return;
	}
	if (!nd.remote) {
		if (nd.adapter >= 0 && nd.adapter < RFU_MAX_ADAPTERS && rfuAdapters[nd.adapter].used) {
			rfuEnqueueFrame(&rfuAdapters[nd.adapter], words, nWords);
		}
		return;
	}
	/* リモート：包みにしてホスト経由で送る */
	uint8_t payload[4 + RFU_FRAME_WORDS * 4];
	uint16_t parentId = up ? nd.id : from->id;
	uint16_t childId = up ? from->id : 0;
	payload[0] = (uint8_t) parentId;
	payload[1] = (uint8_t) (parentId >> 8);
	payload[2] = (uint8_t) childId;
	payload[3] = (uint8_t) (childId >> 8);
	memcpy(payload + 4, words, (size_t) nWords * 4);
	int myId = atomic_load(&netMyId);
	int dest = myId == 0 ? nd.netPeer : 0; /* ゲストはホストへ（ホストが振り分ける） */
	rfuBridgeSend(dest, up ? RFU_PKT_FRAME_UP : RFU_PKT_FRAME_DOWN, from->id, payload, 4 + nWords * 4);
}

/* DATA_TX：つながっている相手全員へ（親→子ども全員、子→親） */
static void rfuAirSendFrame(struct RfuAdapter* a, const uint32_t* words, int nWords) {
	if (a->role == 1) {
		for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
			if (a->children[s].used) {
				rfuDeliverToNode(a, a->children[s].node, words, nWords, false);
			}
		}
	} else if (a->role == 2 && a->connState == 2 && a->parentNode >= 0) {
		rfuDeliverToNode(a, a->parentNode, words, nWords, true);
	}
}

/* ---------- ビーコン ---------- */

static void rfuBridgeBeacon(struct RfuAdapter* a) {
	int myId = atomic_load(&netMyId);
	if (myId == 0) {
		for (int p = 1; p < NET_MAX_PEERS; ++p) {
			if (netPeerConnected(p)) {
				rfuBridgeSend(p, RFU_PKT_BEACON, a->id, a->gameData, 24);
			}
		}
	} else {
		rfuBridgeSend(0, RFU_PKT_BEACON, a->id, a->gameData, 24);
	}
}

static void rfuAirBeacon(struct RfuAdapter* a, bool on) {
	a->searching = on;
	rfuNodePublish(a);
	if (a->netBridge && netActive) {
		if (on) {
			rfuBridgeBeacon(a);
		} else {
			/* 消えたことは鮮度切れで伝わる。切断の通知は出さない */
		}
	}
}

/* ---------- 接続 ---------- */

/* 親として子を受ける。受けたらスロット番号、だめなら -1 */
static int rfuParentAccept(struct RfuAdapter* parent, int childNode) {
	for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
		if (parent->children[s].used && parent->children[s].node == childNode) {
			return s;
		}
	}
	for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
		if (!parent->children[s].used) {
			parent->children[s].used = true;
			parent->children[s].node = childNode;
			return s;
		}
	}
	return -1;
}

/* 子として親につなぐ（CP_START） */
static void rfuAirConnect(struct RfuAdapter* a, uint16_t parentId) {
	a->connectTarget = parentId;
	a->recoverySlot = -1;
	int n = rfuNodeById(parentId);
	if (n < 0) {
		a->connState = 0;
		return;
	}
	pthread_mutex_lock(&rfuLock);
	struct RfuNode nd = rfuNodes[n];
	pthread_mutex_unlock(&rfuLock);
	if (!nd.present) {
		a->connState = 0;
		return;
	}
	if (!nd.remote) {
		struct RfuAdapter* parent = nd.adapter >= 0 ? &rfuAdapters[nd.adapter] : NULL;
		if (!parent || !parent->used || !parent->searching) {
			a->connState = 0;
			return;
		}
		int slot = rfuParentAccept(parent, a->node);
		if (slot < 0) {
			a->connState = 0;
			return;
		}
		a->parentNode = n;
		a->mySlot = slot;
		a->connState = 2;
		return;
	}
	/* リモート：接続要求を送って ACCEPT を待つ */
	uint8_t payload[4];
	payload[0] = (uint8_t) a->id;
	payload[1] = (uint8_t) (a->id >> 8);
	payload[2] = (uint8_t) parentId;
	payload[3] = (uint8_t) (parentId >> 8);
	int myId = atomic_load(&netMyId);
	int dest = myId == 0 ? nd.netPeer : 0;
	rfuBridgeSend(dest, RFU_PKT_CONNECT, a->id, payload, 4);
	a->parentNode = n;
	a->connState = 1;
}

/* つながっている相手へ切断を知らせて、自分の接続を片づける */
static void rfuAirDisconnectSlots(struct RfuAdapter* a, int bmSlots, bool fromPeer, uint8_t reason) {
	if (a->role == 1) {
		for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
			if (!(bmSlots & (1 << s)) || !a->children[s].used) {
				continue;
			}
			int node = a->children[s].node;
			a->children[s].used = false;
			if (fromPeer) {
				continue; /* 相手から切ってきた：知らせる必要はない */
			}
			pthread_mutex_lock(&rfuLock);
			struct RfuNode nd = rfuNodes[node];
			pthread_mutex_unlock(&rfuLock);
			if (!nd.present) {
				continue;
			}
			if (!nd.remote) {
				struct RfuAdapter* child = nd.adapter >= 0 ? &rfuAdapters[nd.adapter] : NULL;
				if (child && child->used && child->parentNode == a->node) {
					child->connState = 0;
					child->parentNode = -1;
					rfuQueueDisconnectNotice(child, 1 << s, reason);
				}
			} else if (a->netBridge && netActive) {
				uint8_t payload[4];
				payload[0] = (uint8_t) nd.id;
				payload[1] = (uint8_t) (nd.id >> 8);
				payload[2] = (uint8_t) (1 << s);
				payload[3] = reason;
				int myId = atomic_load(&netMyId);
				rfuBridgeSend(myId == 0 ? nd.netPeer : 0, RFU_PKT_DISCONNECT, a->id, payload, 4);
			}
		}
	} else if (a->role == 2 && a->connState == 2) {
		if (!(bmSlots & (1 << a->mySlot))) {
			return;
		}
		int node = a->parentNode;
		int slot = a->mySlot;
		a->connState = 0;
		a->parentNode = -1;
		if (fromPeer || node < 0) {
			return;
		}
		pthread_mutex_lock(&rfuLock);
		struct RfuNode nd = rfuNodes[node];
		pthread_mutex_unlock(&rfuLock);
		if (!nd.present) {
			return;
		}
		if (!nd.remote) {
			struct RfuAdapter* parent = nd.adapter >= 0 ? &rfuAdapters[nd.adapter] : NULL;
			if (parent && parent->used && parent->children[slot].used && parent->children[slot].node == a->node) {
				parent->children[slot].used = false;
				rfuQueueDisconnectNotice(parent, 1 << slot, reason);
			}
		} else if (a->netBridge && netActive) {
			uint8_t payload[4];
			payload[0] = (uint8_t) a->id;
			payload[1] = (uint8_t) (a->id >> 8);
			payload[2] = (uint8_t) (1 << slot);
			payload[3] = reason;
			int myId = atomic_load(&netMyId);
			rfuBridgeSend(myId == 0 ? nd.netPeer : 0, RFU_PKT_DISCONNECT, a->id, payload, 4);
		}
	}
}

/* アダプタが止まるとき：相手全員との接続を切る */
static void rfuAirDropAdapter(struct RfuAdapter* a, uint8_t reason) {
	if (a->role == 1) {
		rfuAirDisconnectSlots(a, 0xF, false, reason);
	} else if (a->role == 2 && a->connState == 2) {
		rfuAirDisconnectSlots(a, 1 << a->mySlot, false, reason);
	}
	a->connState = 0;
	a->parentNode = -1;
	a->searching = false;
	a->scanning = false;
	rfuNodePublish(a);
}

/* ---------- STWI コマンドの実行 ---------- */

static void rfuResetRfState(struct RfuAdapter* a) {
	rfuAirDropAdapter(a, RFU_REASON_DISCONNECTED);
	a->role = 0;
	memset(a->gameData, 0, sizeof(a->gameData));
	a->gameConfigured = false;
	a->sysConfig = 0;
	pthread_mutex_lock(&rfuLock);
	a->inboxHead = a->inboxTail = 0;
	a->noticeHead = a->noticeTail = 0;
	a->dataNoticeQueued = false;
	pthread_mutex_unlock(&rfuLock);
	rfuNodePublish(a);
}

/* パラメータがそろったところで 1 回だけ呼ばれる。a->reply / replyLen を作る */
static void rfuExecCommand(struct RfuAdapter* a) {
	a->replyLen = 0;
	a->ackCmd = (uint8_t) (a->cmd + 0x80);
	switch (a->cmd) {
	case RFU_CMD_RESET:
		rfuResetRfState(a);
		break;
	case RFU_CMD_LINK_STATUS: {
		uint32_t w = 0;
		if (a->role == 1) {
			for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
				if (a->children[s].used) {
					w |= 0xFFu << (8 * s);
				}
			}
		} else if (a->role == 2 && a->connState == 2) {
			w |= 0xFFu; /* 子：親への強さは 1 バイト目 */
		}
		a->reply[0] = w;
		a->replyLen = 1;
		break;
	}
	case RFU_CMD_VERSION_STATUS:
		a->reply[0] = 0; /* 実機の版数は未確認。使うゲームは無い */
		a->replyLen = 1;
		break;
	case RFU_CMD_SYSTEM_STATUS:
		/* [0..1] 自分の ID、[3] 状態（0 = 正常） */
		a->reply[0] = a->id;
		a->replyLen = 1;
		break;
	case RFU_CMD_SLOT_STATUS: {
		uint32_t w = 0;
		if (a->role == 1) {
			for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
				if (a->children[s].used) {
					w |= 2u << (8 * s);
				}
			}
		}
		a->reply[0] = w;
		a->replyLen = 1;
		break;
	}
	case RFU_CMD_CONFIG_STATUS:
		memcpy(a->reply, a->gameData, sizeof(a->gameData));
		a->replyLen = 6;
		break;
	case RFU_CMD_GAME_CONFIG:
		memcpy(a->gameData, a->params, sizeof(a->gameData));
		a->gameConfigured = true;
		rfuNodePublish(a);
		break;
	case RFU_CMD_SYSTEM_CONFIG:
		a->sysConfig = a->paramsHave > 0 ? a->params[0] : 0;
		break;
	case RFU_CMD_SC_START:
		a->role = 1;
		rfuAirBeacon(a, true);
		break;
	case RFU_CMD_SC_POLL: {
		int n = 0;
		if (a->role == 1) {
			for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
				if (!a->children[s].used) {
					continue;
				}
				pthread_mutex_lock(&rfuLock);
				uint16_t cid = rfuNodes[a->children[s].node].present ? rfuNodes[a->children[s].node].id : 0;
				pthread_mutex_unlock(&rfuLock);
				a->reply[n++] = (uint32_t) cid | ((uint32_t) s << 16);
			}
		}
		a->replyLen = n;
		break;
	}
	case RFU_CMD_SC_END:
		rfuAirBeacon(a, false);
		break;
	case RFU_CMD_SP_START:
		a->scanning = true;
		if (a->netBridge && netActive) {
			/* すでにビーコンを出している相手にも出してもらう */
			int myId = atomic_load(&netMyId);
			if (myId == 0) {
				for (int p = 1; p < NET_MAX_PEERS; ++p) {
					if (netPeerConnected(p)) {
						rfuBridgeSend(p, RFU_PKT_BEACON_REQ, a->id, NULL, 0);
					}
				}
			} else {
				rfuBridgeSend(0, RFU_PKT_BEACON_REQ, a->id, NULL, 0);
			}
		}
		break;
	case RFU_CMD_SP_POLL: {
		/* 見つけた親を 7 ワードずつの形で返す（最大 4 件：ゲーム側の受けバッファに合わせる） */
		uint8_t entry[28];
		int n = 0;
		pthread_mutex_lock(&rfuLock);
		for (int i = 0; i < RFU_MAX_NODES && n < 4; ++i) {
			struct RfuNode* nd = &rfuNodes[i];
			if (!nd->present || !nd->beaconing || i == a->node) {
				continue;
			}
			if (nd->remote && rfuFrameCount - nd->lastBeaconFrame > 900) {
				continue; /* 古いビーコンは出さない */
			}
			memset(entry, 0, sizeof(entry));
			entry[0] = (uint8_t) nd->id;
			entry[1] = (uint8_t) (nd->id >> 8);
			/* entry[2] = スロット、entry[3] = 予備 */
			memcpy(entry + 4, nd->gameData, 24);
			memcpy(&a->reply[n * 7], entry, sizeof(entry));
			++n;
		}
		pthread_mutex_unlock(&rfuLock);
		a->replyLen = n * 7;
		break;
	}
	case RFU_CMD_SP_END:
		a->scanning = false;
		break;
	case RFU_CMD_CP_START:
		a->role = 2;
		rfuAirConnect(a, (uint16_t) (a->paramsHave > 0 ? (a->params[0] & 0xFFFF) : 0));
		break;
	case RFU_CMD_CP_POLL:
	case RFU_CMD_CP_END: {
		uint32_t status = a->connState == 2 ? 0 : 1;
		a->reply[0] = (uint32_t) a->id | ((uint32_t) (a->connState == 2 ? a->mySlot : 0) << 16) | (status << 24);
		a->replyLen = 1;
		break;
	}
	case RFU_CMD_DATA_TX:
	case RFU_CMD_DATA_TX_CHANGE:
		rfuAirSendFrame(a, a->params, a->paramsHave);
		break;
	case RFU_CMD_DATA_RX: {
		pthread_mutex_lock(&rfuLock);
		if (a->inboxHead != a->inboxTail) {
			struct RfuFrame* f = &a->inbox[a->inboxHead];
			memcpy(a->reply, f->words, (size_t) f->nWords * 4);
			a->replyLen = f->nWords;
			a->inboxHead = (a->inboxHead + 1) % RFU_INBOX;
		}
		pthread_mutex_unlock(&rfuLock);
		break;
	}
	case RFU_CMD_MS_CHANGE:
	case RFU_CMD_UNK35:
	case RFU_CMD_RESUME_RETX:
		/* 応答のあと GBA がスレーブになる。届ける物は配送係が見る */
		break;
	case RFU_CMD_DISCONNECT: {
		int bm = a->paramsHave > 0 ? (int) (a->params[0] & 0xFF) : 0;
		rfuAirDisconnectSlots(a, bm, false, RFU_REASON_DISCONNECTED);
		break;
	}
	case RFU_CMD_TEST_MODE:
		break;
	case RFU_CMD_CPR_START: {
		/* 復帰：相手がまだいて、前にいたスロットが空いていればそのまま戻る */
		uint16_t partnerId = (uint16_t) (a->paramsHave > 0 ? (a->params[0] & 0xFFFF) : 0);
		int bmRecovery = a->paramsHave > 1 ? (int) (a->params[1] & 0xFF) : 0;
		a->role = 2;
		a->recoverySlot = -1;
		int n = rfuNodeById(partnerId);
		if (n >= 0) {
			pthread_mutex_lock(&rfuLock);
			struct RfuNode nd = rfuNodes[n];
			pthread_mutex_unlock(&rfuLock);
			if (nd.present && !nd.remote && nd.adapter >= 0) {
				struct RfuAdapter* parent = &rfuAdapters[nd.adapter];
				for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
					if (!(bmRecovery & (1 << s))) {
						continue;
					}
					if (!parent->children[s].used || parent->children[s].node == a->node) {
						parent->children[s].used = true;
						parent->children[s].node = a->node;
						parent->role = 1;
						a->parentNode = n;
						a->mySlot = s;
						a->connState = 2;
						a->recoverySlot = s;
						break;
					}
				}
			} else if (nd.present && nd.remote) {
				/* ネット越しの復帰は通常の接続で代用する */
				rfuAirConnect(a, partnerId);
			}
		}
		break;
	}
	case RFU_CMD_CPR_POLL:
	case RFU_CMD_CPR_END:
		a->reply[0] = a->connState == 2 ? 0 : 1; /* ゲームは先頭バイトだけを見る */
		a->replyLen = 1;
		break;
	case RFU_CMD_STOP_MODE:
		rfuResetRfState(a);
		break;
	default:
		/* 知らないコマンドは 0xEE で断る（ゲーム側の決まり） */
		a->ackCmd = 0xEE;
		a->reply[0] = 0;
		a->replyLen = 1;
		break;
	}
}

/* 32bit ワードを 1 つ交換する（GBA が時計の親のとき） */
static uint32_t rfuExchange(struct RfuAdapter* a, uint32_t in) {
	uint32_t out;
	switch (a->stwiState) {
	case 1: /* パラメータ受信中 */
		if (a->paramsHave < RFU_MAX_PARAMS) {
			a->params[a->paramsHave] = in;
		}
		++a->paramsHave;
		out = 0x80000000u;
		if (a->paramsHave >= a->paramsNeed) {
			rfuExecCommand(a);
			a->stwiState = 2;
		}
		break;
	case 2: /* 応答ヘッダーを返す */
		out = 0x99660000u | ((uint32_t) a->replyLen << 8) | a->ackCmd;
		a->stwiState = a->replyLen > 0 ? 3 : 0;
		a->replyPos = 0;
		break;
	case 3: /* 応答ワードを返す */
		out = a->reply[a->replyPos++];
		if (a->replyPos >= a->replyLen) {
			a->stwiState = 0;
		}
		break;
	default: /* 待ち：コマンドのヘッダーか、ログイン照合のワード */
		if ((in >> 16) == 0x9966) {
			a->cmd = (uint8_t) (in & 0xFF);
			a->paramsNeed = (int) ((in >> 8) & 0xFF);
			a->paramsHave = 0;
			if (a->paramsNeed == 0) {
				rfuExecCommand(a);
				a->stwiState = 2;
			} else {
				a->stwiState = 1;
			}
			out = 0x80000000u;
		} else {
			/* ログイン照合：受けたワードの上下 16bit を入れ替えて返す（GBATEK の転送表どおり） */
			out = ((in & 0xFFFF) << 16) | (in >> 16);
		}
		break;
	}
	a->prevIn = in;
	return out;
}

/* ---------- スレーブ転送（アダプタが時計を出す通知）の配送 ---------- */

static void rfuPump(struct mTiming* timing, void* context, uint32_t cyclesLate);

static void rfuPumpSchedule(struct RfuAdapter* a) {
	if (a->eventOn || !a->drv.p) {
		return;
	}
	struct GBA* gba = a->drv.p->p;
	a->event.context = a;
	a->event.name = "GBA SIO RFU";
	a->event.callback = rfuPump;
	a->event.priority = 0x80;
	mTimingSchedule(&gba->timing, &a->event, 8192);
	a->eventOn = true;
}

static void rfuPumpStop(struct RfuAdapter* a) {
	if (!a->drv.p) {
		a->eventOn = false;
		return;
	}
	struct GBA* gba = a->drv.p->p;
	if (a->eventOn && mTimingIsScheduled(&gba->timing, &a->event)) {
		mTimingDeschedule(&gba->timing, &a->event);
	}
	a->eventOn = false;
}

static void rfuSlaveDeliver(struct RfuAdapter* a, uint32_t word) {
	struct GBASIO* sio = a->drv.p;
	struct GBA* gba = sio->p;
#ifdef MGBA_DEV
	(void) gba;
	GBASIONormal32FinishTransfer(sio, word, 0);
#else
	linkNormalWrite(gba, true, word);
	sio->siocnt &= ~0x0004; /* SI=0：割り込み側の握手待ち（SI==0）を通すため */
	linkNormalFinish(gba, sio);
#endif
}

static void rfuPump(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	(void) timing;
	(void) cyclesLate;
	struct RfuAdapter* a = context;
	a->eventOn = false;
	if (!a->used || !a->slaveArmed || !a->drv.p) {
		return;
	}
	struct GBASIO* sio = a->drv.p;
	struct GBA* gba = sio->p;
	bool armed;
#ifdef MGBA_DEV
	armed = sio->mode == GBA_SIO_NORMAL_32 && GBASIONormalIsStart(sio->siocnt) && !GBASIONormalGetSc(sio->siocnt);
#else
	armed = sio->mode == SIO_NORMAL_32 && (sio->siocnt & 0x0081) == 0x0080;
#endif
	if (!armed) {
		/* ゲームが親に戻った（または受け付けをやめた）ら配送を終える */
		if (++a->unarmedFires > 16) {
			a->slaveArmed = false;
			return;
		}
		rfuPumpSchedule(a);
		return;
	}
	a->unarmedFires = 0;
	if (a->slaveState == 1 || a->slaveState == 2) {
		/* ゲームが出した ACK を読み取る */
		uint32_t captured = linkNormalRead(gba, true);
		bool ok = (captured >> 16) == 0x9966;
		if (a->slaveState == 1 && ok && a->curNotice.nWords == 2) {
			rfuSlaveDeliver(a, a->curNotice.param);
			a->slaveState = 2;
			rfuPumpSchedule(a);
			return;
		}
		if (!a->curSynthetic) {
			pthread_mutex_lock(&rfuLock);
			if (a->noticeHead != a->noticeTail) {
				if ((a->notices[a->noticeHead].hdr & 0xFF) == RFU_CMD_DATA_READY_CHG) {
					a->dataNoticeQueued = false;
				}
				a->noticeHead = (a->noticeHead + 1) % RFU_NOTICES;
			}
			pthread_mutex_unlock(&rfuLock);
		}
		a->slaveState = a->curSynthetic ? 3 : 0;
		/* まだフレームが残っていれば、次の回でも知らせる */
		pthread_mutex_lock(&rfuLock);
		bool more = a->inboxHead != a->inboxTail;
		pthread_mutex_unlock(&rfuLock);
		if (more && !a->dataNoticeQueued) {
			rfuQueueNotice(a, 0x99660000u | RFU_CMD_DATA_READY_CHG, 0, 1);
		}
		rfuPumpSchedule(a);
		return;
	}
	if (a->slaveState == 0) {
		pthread_mutex_lock(&rfuLock);
		bool have = a->noticeHead != a->noticeTail;
		if (have) {
			a->curNotice = a->notices[a->noticeHead];
		}
		pthread_mutex_unlock(&rfuLock);
		a->curSynthetic = !have;
		if (!have) {
			/* 知らせる物が無ければ「切り替えだけ」の通知で親に戻ってもらう */
			a->curNotice.hdr = 0x99660000u | RFU_CMD_MS_CHANGE;
			a->curNotice.param = 0;
			a->curNotice.nWords = 1;
		}
		rfuSlaveDeliver(a, a->curNotice.hdr);
		a->slaveState = 1;
		rfuPumpSchedule(a);
		return;
	}
	/* slaveState == 3：この回は終わり。親に戻るのを待つ */
	rfuPumpSchedule(a);
}

/* ---------- SIO ドライバー ---------- */
#ifndef MGBA_DEV
static bool rfuInit(struct GBASIODriver* d) { (void) d; return true; }
static void rfuDeinit(struct GBASIODriver* d) { (void) d; }
static bool rfuLoad(struct GBASIODriver* d) { (void) d; return true; }
static bool rfuUnloadDrv(struct GBASIODriver* d) {
	struct RfuAdapter* a = rfuFromDriver(d);
	rfuPumpStop(a);
	a->slaveArmed = false;
	return true;
}
static uint16_t rfuWriteRegister(struct GBASIODriver* d, uint32_t address, uint16_t value) {
	if (address != REG_SIOCNT) {
		return value;
	}
	struct RfuAdapter* a = rfuFromDriver(d);
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
	if (sio->mode == SIO_NORMAL_8) {
		/* ワイヤレスは 32bit だけ。8bit は相手がいることだけ伝えてすぐ終わらせる */
		value |= 0x0004;
		if ((value & 0x0081) == 0x0081) {
			value &= ~0x0080;
			if (value & 0x4000) {
				GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
			}
		}
		return value;
	}
	if (sio->mode != SIO_NORMAL_32) {
		return value;
	}
	/* SI は SO の反転：ゲームの握手待ち（SI==1 → SO=1 → SI==0）がどちらも通るようにする */
	value = (uint16_t) ((value & ~0x0004) | ((value & 0x0008) ? 0 : 0x0004));
	if ((value & 0x0081) == 0x0081) {
		/* 親（内部クロック）：その場で交換してすぐ終わらせる */
		if (netActive) {
			netService();
		}
		uint32_t in = linkNormalRead(gba, true);
		uint32_t out = rfuExchange(a, in);
		linkNormalWrite(gba, true, out);
		a->slaveArmed = false;
		value &= ~0x0080;
		if (value & 0x4000) {
			GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
		}
	} else if ((value & 0x0081) == 0x0080) {
		/* 子（外部クロック）：アダプタからの通知を受け付ける状態 */
		if (!a->slaveArmed) {
			a->slaveArmed = true;
			a->slaveState = 0;
			a->unarmedFires = 0;
		} else if (a->slaveState != 1 && a->slaveState != 2) {
			a->slaveState = 0;
		}
		rfuPumpSchedule(a);
	}
	return value;
}
#else
static bool rfuHandles(struct GBASIODriver* d, enum GBASIOMode mode) {
	(void) d;
	return mode == GBA_SIO_NORMAL_32;
}
static int rfuConnected(struct GBASIODriver* d) { (void) d; return 1; }
static int rfuDeviceId(struct GBASIODriver* d) { (void) d; return 0; }
static bool rfuStart(struct GBASIODriver* d) {
	struct RfuAdapter* a = rfuFromDriver(d);
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
	if (sio->mode != GBA_SIO_NORMAL_32) {
		return false;
	}
	if (GBASIONormalGetSc(sio->siocnt)) {
		/* 親（内部クロック）：開始の時点で交換する */
		if (netActive) {
			netService();
		}
		a->devRecv = rfuExchange(a, linkNormalRead(gba, true));
		a->slaveArmed = false;
		return true;
	}
	/* 子（外部クロック）：通知の配送係に任せて転送は保留にする */
	if (!a->slaveArmed) {
		a->slaveArmed = true;
		a->slaveState = 0;
		a->unarmedFires = 0;
	} else if (a->slaveState != 1 && a->slaveState != 2) {
		a->slaveState = 0;
	}
	rfuPumpSchedule(a);
	return false;
}
static uint8_t rfuFinish8(struct GBASIODriver* d) { (void) d; return 0xFF; }
static uint32_t rfuFinish32(struct GBASIODriver* d) {
	return rfuFromDriver(d)->devRecv;
}
#endif

/* ---------- 付け外し ---------- */

static void rfuAdapterInit(struct RfuAdapter* a, int node, bool netBridge) {
	int idx = (int) (a - rfuAdapters);
	memset(a, 0, sizeof(*a));
	a->used = true;
	a->netBridge = netBridge;
	a->parentNode = -1;
	a->recoverySlot = -1;
	a->node = -1;
	pthread_mutex_lock(&rfuLock);
	a->id = rfuGenId(idx + 1);
	int n = node;
	if (n < 0 || n >= RFU_MAX_NODES || rfuNodes[n].present) {
		n = rfuNodeAlloc();
	}
	if (n >= 0) {
		memset(&rfuNodes[n], 0, sizeof(rfuNodes[n]));
		rfuNodes[n].present = true;
		rfuNodes[n].remote = false;
		rfuNodes[n].adapter = idx;
		rfuNodes[n].netPeer = -1;
		rfuNodes[n].id = a->id;
		a->node = n;
	}
	pthread_mutex_unlock(&rfuLock);
}

static void rfuAttachAdapter(struct RfuAdapter* a, struct GBA* gba) {
	memset(&a->drv, 0, sizeof(a->drv));
#ifdef MGBA_DEV
	a->drv.handlesMode = rfuHandles;
	a->drv.connectedDevices = rfuConnected;
	a->drv.deviceId = rfuDeviceId;
	a->drv.start = rfuStart;
	a->drv.finishNormal8 = rfuFinish8;
	a->drv.finishNormal32 = rfuFinish32;
	GBASIOSetDriver(&gba->sio, &a->drv);
#else
	a->drv.init = rfuInit;
	a->drv.deinit = rfuDeinit;
	a->drv.load = rfuLoad;
	a->drv.unload = rfuUnloadDrv;
	a->drv.writeRegister = rfuWriteRegister;
	GBASIOSetDriver(&gba->sio, &a->drv, SIO_NORMAL_8);
	GBASIOSetDriver(&gba->sio, &a->drv, SIO_NORMAL_32);
#endif
}

/* android.rfu の読み取り（mgba_jni.c の設定の流れから呼ばれる） */
static bool rfuParse(const char* k, const char* v) {
	if (!strcmp(k, "rfu")) {
		rfuEnabled = atoi(v) != 0;
		return true;
	}
	return false;
}

static void rfuReset(void) {
	rfuEnabled = false;
}

/* 単体プレイ：読み込みのあと（extrasAfterLoad の隣）から呼ばれる */
static void rfuAfterLoad(void) {
	if (!rfuEnabled || linkActive || netActive || rbActive) {
		return;
	}
	if (!core || core->platform(core) != mPLATFORM_GBA) {
		return;
	}
	struct RfuAdapter* a = &rfuAdapters[0];
	rfuAdapterInit(a, 0, false);
	rfuAttachAdapter(a, (struct GBA*) core->board);
	LOGI("ワイヤレスアダプタをつなぎました（単体）");
}

/* ネット対戦：netStart の中で netGbaAttach のあとに呼ばれる（ノーマルモードだけ差し替える） */
static void rfuNetAttach(struct GBA* gba) {
	if (!rfuEnabled || !gba) {
		return;
	}
	struct RfuAdapter* a = &rfuAdapters[0];
	rfuAdapterInit(a, 0, true);
	rfuAttachAdapter(a, gba);
	LOGI("ワイヤレスアダプタをつなぎました（ネット対戦）");
}

/* 通信ケーブル（同じ端末）：linkStart の中で各コアに呼ばれる */
static void rfuLinkAttachPlayer(struct mCore* c, int idx) {
	if (!rfuEnabled || !c || c->platform(c) != mPLATFORM_GBA) {
		return;
	}
	if (idx < 0 || idx >= 4) {
		return;
	}
	struct RfuAdapter* a = &rfuAdapters[1 + idx];
	rfuAdapterInit(a, idx, false);
	rfuAttachAdapter(a, (struct GBA*) c->board);
	LOGI("ワイヤレスアダプタをつなぎました（通信ケーブル %dP）", idx + 1);
}

/* ネット対戦の終了時（netStop から） */
static void rfuNetStop(void) {
	struct RfuAdapter* a = &rfuAdapters[0];
	if (a->used && a->netBridge) {
		rfuAirDropAdapter(a, RFU_REASON_LINK_LOSS);
		a->used = false;
	}
	pthread_mutex_lock(&rfuLock);
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		rfuNodes[i].present = false;
	}
	pthread_mutex_unlock(&rfuLock);
}

/* ゲームの終了時（extrasUnload の隣）：全アダプタを片づける */
static void rfuUnload(void) {
	for (int i = 0; i < RFU_MAX_ADAPTERS; ++i) {
		struct RfuAdapter* a = &rfuAdapters[i];
		if (!a->used) {
			continue;
		}
		a->slaveArmed = false;
		rfuAirDropAdapter(a, RFU_REASON_DISCONNECTED);
		a->used = false;
	}
	pthread_mutex_lock(&rfuLock);
	memset(rfuNodes, 0, sizeof(rfuNodes));
	pthread_mutex_unlock(&rfuLock);
}

/* ネット対戦の 1 フレーム（netRunFrame から）：ビーコンの出し直しと相手の消失の検出 */
static void rfuNetFrame(void) {
	++rfuFrameCount;
	struct RfuAdapter* a = &rfuAdapters[0];
	if (!a->used || !a->netBridge || !netActive) {
		return;
	}
	if (a->searching && (rfuFrameCount % 30) == 0) {
		rfuBridgeBeacon(a);
	}
	if ((rfuFrameCount % 30) != 0) {
		return;
	}
	if (a->role == 2 && a->connState == 2 && a->parentNode >= 0) {
		pthread_mutex_lock(&rfuLock);
		struct RfuNode nd = rfuNodes[a->parentNode];
		pthread_mutex_unlock(&rfuLock);
		if (nd.present && nd.remote && !netPeerConnected(nd.netPeer)) {
			int slot = a->mySlot;
			a->connState = 0;
			a->parentNode = -1;
			rfuQueueDisconnectNotice(a, 1 << slot, RFU_REASON_LINK_LOSS);
		}
	}
	if (a->role == 1) {
		for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
			if (!a->children[s].used) {
				continue;
			}
			pthread_mutex_lock(&rfuLock);
			struct RfuNode nd = rfuNodes[a->children[s].node];
			pthread_mutex_unlock(&rfuLock);
			if (nd.present && nd.remote && !netPeerConnected(nd.netPeer)) {
				a->children[s].used = false;
				rfuQueueDisconnectNotice(a, 1 << s, RFU_REASON_LINK_LOSS);
			}
		}
	}
}

/* ---------- ネット橋渡し ---------- */

/* 包みを送る：先頭（種類・長さ・自分の ID）のあと、4 バイトずつ中身を送る */
static void rfuBridgeSend(int toPeer, uint8_t kind, uint16_t srcId, const uint8_t* payload, int len) {
	if (toPeer < 0 || toPeer >= NET_MAX_PEERS || !netActive) {
		return;
	}
	if (len > 100) {
		len = 100;
	}
	uint32_t head = (uint32_t) kind | ((uint32_t) (len & 0x3FF) << 4) | ((uint32_t) srcId << 16);
	netSend(toPeer, NM_RFU_HEAD, rfuBridgeTag++, head);
	int need = (len + 3) / 4;
	for (int i = 0; i < need; ++i) {
		uint32_t v = 0;
		for (int b = 0; b < 4; ++b) {
			int off = i * 4 + b;
			if (off < len) {
				v |= (uint32_t) payload[off] << (8 * b);
			}
		}
		netSend(toPeer, NM_RFU_DATA, (uint8_t) i, v);
	}
}

struct RfuAsm {
	bool open;
	uint8_t kind;
	uint16_t srcId;
	int len;
	int need;
	int gotCount;
	bool got[64];
	uint8_t buf[100];
	uint32_t orphanVal[64];
	bool orphanGot[64];
	int orphanFrame;
};
static struct RfuAsm rfuAsm[NET_MAX_PEERS];

static void rfuAsmStore(struct RfuAsm* as, int idx, uint32_t v) {
	if (idx < 0 || idx >= 64 || as->got[idx]) {
		return;
	}
	as->got[idx] = true;
	++as->gotCount;
	for (int b = 0; b < 4; ++b) {
		int off = idx * 4 + b;
		if (off < as->len) {
			as->buf[off] = (uint8_t) (v >> (8 * b));
		}
	}
}

/* リモートノードを作る・更新する */
static int rfuRemoteNode(int peer, uint16_t id, const uint8_t* gameData, bool beaconing) {
	pthread_mutex_lock(&rfuLock);
	int n = -1;
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (rfuNodes[i].present && rfuNodes[i].remote && rfuNodes[i].netPeer == peer) {
			n = i;
			break;
		}
	}
	if (n < 0) {
		n = rfuNodeAlloc();
		if (n >= 0) {
			memset(&rfuNodes[n], 0, sizeof(rfuNodes[n]));
			rfuNodes[n].present = true;
			rfuNodes[n].remote = true;
			rfuNodes[n].adapter = -1;
			rfuNodes[n].netPeer = peer;
		}
	}
	if (n >= 0) {
		rfuNodes[n].id = id;
		if (gameData) {
			memcpy(rfuNodes[n].gameData, gameData, 24);
		}
		if (beaconing) {
			rfuNodes[n].beaconing = true;
			rfuNodes[n].lastBeaconFrame = rfuFrameCount;
		}
	}
	pthread_mutex_unlock(&rfuLock);
	return n;
}

static void rfuBridgeForward(int fromPeer, uint8_t kind, uint16_t srcId, const uint8_t* payload, int len) {
	/* ホストだけが中継する（ゲスト同士は直接届かないため） */
	if (atomic_load(&netMyId) != 0 || fromPeer == 0) {
		return;
	}
	uint16_t dstId = 0;
	bool broadcast = false;
	/* 宛先 ID を中身から読む種類は、長さが足りない包みを中継しない
	 * （rfuBridgeDispatch 側の長さ確認より先にここが呼ばれるため。
	 *   読んでしまうと前の包みの残りで宛先を決めてしまう） */
	if (len < 4 && (kind == RFU_PKT_CONNECT || kind == RFU_PKT_ACCEPT || kind == RFU_PKT_FRAME_UP)) {
		return;
	}
	switch (kind) {
	case RFU_PKT_BEACON:
	case RFU_PKT_BEACON_REQ:
	case RFU_PKT_DISCONNECT:
	case RFU_PKT_FRAME_DOWN:
		broadcast = true;
		break;
	case RFU_PKT_CONNECT:
		dstId = (uint16_t) (payload[2] | (payload[3] << 8));
		break;
	case RFU_PKT_ACCEPT:
		dstId = (uint16_t) (payload[0] | (payload[1] << 8));
		break;
	case RFU_PKT_FRAME_UP:
		dstId = (uint16_t) (payload[0] | (payload[1] << 8));
		break;
	default:
		return;
	}
	if (broadcast) {
		for (int p = 1; p < NET_MAX_PEERS; ++p) {
			if (p != fromPeer && netPeerConnected(p)) {
				rfuBridgeSend(p, kind, srcId, payload, len);
			}
		}
		return;
	}
	int dest = -1;
	pthread_mutex_lock(&rfuLock);
	for (int i = 0; i < RFU_MAX_NODES; ++i) {
		if (rfuNodes[i].present && rfuNodes[i].remote && rfuNodes[i].id == dstId) {
			dest = rfuNodes[i].netPeer;
			break;
		}
	}
	pthread_mutex_unlock(&rfuLock);
	if (dest > 0 && dest != fromPeer) {
		rfuBridgeSend(dest, kind, srcId, payload, len);
	} else if (dest < 0) {
		/* 宛先が分からなければ全員へ（受ける側が ID で選ぶ） */
		for (int p = 1; p < NET_MAX_PEERS; ++p) {
			if (p != fromPeer && netPeerConnected(p)) {
				rfuBridgeSend(p, kind, srcId, payload, len);
			}
		}
	}
}

/* 包みがそろったときの処理 */
static void rfuBridgeDispatch(int fromPeer, uint8_t kind, uint16_t srcId, const uint8_t* payload, int len) {
	struct RfuAdapter* a = &rfuAdapters[0];
	/* 送り主のノードはどの種類でも覚える（中継の宛先表にも使う） */
	int node = rfuRemoteNode(fromPeer, srcId, kind == RFU_PKT_BEACON && len >= 24 ? payload : NULL, kind == RFU_PKT_BEACON);
	rfuBridgeForward(fromPeer, kind, srcId, payload, len);
	if (!a->used || !a->netBridge) {
		return;
	}
	switch (kind) {
	case RFU_PKT_BEACON_REQ:
		if (a->searching) {
			rfuBridgeBeacon(a);
		}
		break;
	case RFU_PKT_CONNECT: {
		if (len < 4) {
			break;
		}
		uint16_t childId = (uint16_t) (payload[0] | (payload[1] << 8));
		uint16_t parentId = (uint16_t) (payload[2] | (payload[3] << 8));
		if (parentId != a->id || node < 0) {
			break;
		}
		if (a->role != 1) {
			a->role = 1;
		}
		bool already = false;
		for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
			if (a->children[s].used && a->children[s].node == node) {
				already = true;
			}
		}
		if (!a->searching && !already) {
			break;
		}
		int slot = rfuParentAccept(a, node);
		if (slot < 0) {
			break;
		}
		uint8_t reply[4];
		reply[0] = (uint8_t) childId;
		reply[1] = (uint8_t) (childId >> 8);
		reply[2] = (uint8_t) slot;
		reply[3] = 0;
		int myId = atomic_load(&netMyId);
		rfuBridgeSend(myId == 0 ? fromPeer : 0, RFU_PKT_ACCEPT, a->id, reply, 4);
		break;
	}
	case RFU_PKT_ACCEPT: {
		if (len < 4) {
			break;
		}
		uint16_t childId = (uint16_t) (payload[0] | (payload[1] << 8));
		if (childId == a->id && a->connState == 1) {
			a->connState = 2;
			a->mySlot = payload[2];
			if (node >= 0) {
				a->parentNode = node;
			}
		}
		break;
	}
	case RFU_PKT_FRAME_UP: {
		if (len < 4 || a->role != 1) {
			break;
		}
		uint16_t parentId = (uint16_t) (payload[0] | (payload[1] << 8));
		if (parentId != a->id) {
			break;
		}
		rfuEnqueueFrame(a, (const uint32_t*) (payload + 4), (len - 4) / 4);
		break;
	}
	case RFU_PKT_FRAME_DOWN: {
		if (len < 4 || a->role != 2 || a->connState != 2) {
			break;
		}
		uint16_t parentId = (uint16_t) (payload[0] | (payload[1] << 8));
		pthread_mutex_lock(&rfuLock);
		uint16_t myParentId = a->parentNode >= 0 && rfuNodes[a->parentNode].present ? rfuNodes[a->parentNode].id : 0;
		pthread_mutex_unlock(&rfuLock);
		if (parentId != myParentId) {
			break;
		}
		rfuEnqueueFrame(a, (const uint32_t*) (payload + 4), (len - 4) / 4);
		break;
	}
	case RFU_PKT_DISCONNECT: {
		if (len < 4) {
			break;
		}
		uint16_t goneId = (uint16_t) (payload[0] | (payload[1] << 8));
		uint8_t reason = payload[3];
		if (a->role == 1) {
			for (int s = 0; s < RFU_MAX_CHILDREN; ++s) {
				if (!a->children[s].used) {
					continue;
				}
				pthread_mutex_lock(&rfuLock);
				uint16_t cid = rfuNodes[a->children[s].node].present ? rfuNodes[a->children[s].node].id : 0;
				pthread_mutex_unlock(&rfuLock);
				if (cid == goneId) {
					a->children[s].used = false;
					rfuQueueDisconnectNotice(a, 1 << s, reason);
				}
			}
		} else if (a->role == 2 && a->connState == 2) {
			pthread_mutex_lock(&rfuLock);
			uint16_t pid = a->parentNode >= 0 && rfuNodes[a->parentNode].present ? rfuNodes[a->parentNode].id : 0;
			pthread_mutex_unlock(&rfuLock);
			if (pid == goneId) {
				int slot = a->mySlot;
				a->connState = 0;
				a->parentNode = -1;
				rfuQueueDisconnectNotice(a, 1 << slot, reason);
			}
		}
		break;
	}
	default:
		break;
	}
}

/* netHandle から呼ばれる（DMG-07 の隣）。RFU の包みなら true */
static bool rfuNetHandle(const struct NetMsg* m) {
	if (m->type != NM_RFU_HEAD && m->type != NM_RFU_DATA) {
		return false;
	}
	if (m->from >= NET_MAX_PEERS) {
		return true;
	}
	struct RfuAsm* as = &rfuAsm[m->from];
	if (m->type == NM_RFU_HEAD) {
		uint8_t kind = (uint8_t) (m->value & 0xF);
		int len = (int) ((m->value >> 4) & 0x3FF);
		uint16_t srcId = (uint16_t) (m->value >> 16);
		if (len > (int) sizeof(as->buf)) {
			return true;
		}
		as->open = true;
		as->kind = kind;
		as->srcId = srcId;
		as->len = len;
		as->need = (len + 3) / 4;
		as->gotCount = 0;
		memset(as->got, 0, sizeof(as->got));
		/* 先に着いていた中身があれば取り込む（UDP の前後入れ替わり対策） */
		if (rfuFrameCount - as->orphanFrame < 120) {
			for (int i = 0; i < as->need && i < 64; ++i) {
				if (as->orphanGot[i]) {
					rfuAsmStore(as, i, as->orphanVal[i]);
				}
			}
		}
		memset(as->orphanGot, 0, sizeof(as->orphanGot));
		if (as->need == 0 || as->gotCount >= as->need) {
			as->open = false;
			rfuBridgeDispatch(m->from, kind, srcId, as->buf, len);
		}
		return true;
	}
	/* NM_RFU_DATA：通し番号が中身の位置 */
	int idx = m->seq;
	if (idx >= 64) {
		return true;
	}
	if (as->open && idx < as->need) {
		rfuAsmStore(as, idx, m->value);
		if (as->gotCount >= as->need) {
			as->open = false;
			rfuBridgeDispatch(m->from, as->kind, as->srcId, as->buf, as->len);
		}
	} else {
		as->orphanVal[idx] = m->value;
		as->orphanGot[idx] = true;
		as->orphanFrame = rfuFrameCount;
	}
	return true;
}
