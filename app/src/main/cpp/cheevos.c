/*
 * RetroAchievements（実績）
 *
 *   rcheevos（RetroAchievements 公式のライブラリ）の rc_client を使う。
 *   ・通信はアプリ（Kotlin）が行う：ここでは頼みたい通信を並べておき、アプリが取り出して送り、
 *     返事をここへ戻す（JNI の呼び返しをスレッドから行わずに済む）。
 *   ・返事の処理と毎フレームの判定は、エミュレーションのスレッド（またはコアの鍵を持った状態）で行う。
 *   ・ハードコア：ステートの読み込み・チート・巻き戻し・スローを止める（RetroAchievements の決まり）。
 *
 * mgba_jni.c から #include される。
 */
#ifndef CHEEVOS_C_INCLUDED
#define CHEEVOS_C_INCLUDED

#ifdef APP_CHEEVOS
#include <rc_client.h>
#include <rc_consoles.h>
#include "md5.h"

#define RA_REQ_MAX 32
#define RA_EVENT_MAX 32

struct RaRequest {
	bool used;
	bool sent;
	int id;
	char* url;
	char* post;
	char* type;
	rc_client_server_callback_t cb;
	void* cbData;
};

struct RaResponse {
	int id;
	int status;
	char* body;
	size_t len;
};

static rc_client_t* raClient = NULL;
static pthread_mutex_t raLock = PTHREAD_MUTEX_INITIALIZER;
static struct RaRequest raReqs[RA_REQ_MAX];
static struct RaResponse raResps[RA_REQ_MAX];
static unsigned raRespHead = 0, raRespTail = 0;
static int raNextId = 1;
static char raEvents[RA_EVENT_MAX][320];
static unsigned raEvHead = 0, raEvTail = 0;
static char raNewToken[160];      /* ログインできた：アプリが保存する */
static bool raNewTokenReady = false;
static atomic_bool raHardcoreOn = false;
static bool raGameLoaded = false;

/* 設定 */
static char raUser[96], raToken[160], raPassword[160];
static bool raHardcore = false;
static bool raWanted = false;

static void raEvent(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
static void raEvent(const char* fmt, ...) {
	char buf[320];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(buf, sizeof(buf), fmt, ap);
	va_end(ap);
	LOGI("実績：%s", buf);
	pthread_mutex_lock(&raLock);
	if (raEvTail - raEvHead < RA_EVENT_MAX) {
		snprintf(raEvents[raEvTail++ % RA_EVENT_MAX], sizeof(raEvents[0]), "%s", buf);
	}
	pthread_mutex_unlock(&raLock);
}

static char* raDup(const char* s) {
	if (!s) return NULL;
	size_t n = strlen(s);
	char* d = malloc(n + 1);
	if (d) memcpy(d, s, n + 1);
	return d;
}

/* ---------- メモリーを読む（RetroAchievements の番地 → GB / GBA の中身） ---------- */
static uint8_t raRead8(uint32_t a) {
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		if (a < 0x8000) return ((uint8_t*) gba->memory.iwram)[a];
		if (a < 0x48000) return ((uint8_t*) gba->memory.wram)[a - 0x8000];
		if (a < 0x58000) return (uint8_t) core->rawRead8(core, 0x0E000000 + (a - 0x48000), -1);
		return 0;
	}
	struct GB* gb = core->board;
	if (a >= 0xC000 && a < 0xD000) return gb->memory.wram[a - 0xC000];
	if (a < 0x10000) return (uint8_t) core->rawRead8(core, a, -1);
	if (a < 0x16000) return gb->memory.wram[0x2000 + (a - 0x10000)];     /* GBC の WRAM（2〜7 番） */
	uint32_t s = 0x2000 + (a - 0x16000);                                  /* カートリッジの RAM（1〜15 番） */
	if (a < 0x34000 && gb->memory.sram && s < gb->sramSize) return gb->memory.sram[s];
	return 0;
}

static uint32_t RC_CCONV raReadMemory(uint32_t address, uint8_t* buffer, uint32_t num, rc_client_t* client) {
	(void) client;
	if (!core) return 0;
	uint32_t limit = core->platform(core) == mPLATFORM_GBA ? 0x58000 : 0x34000;
	if (address >= limit) return 0;
	if (address + num > limit) num = limit - address;
	for (uint32_t i = 0; i < num; ++i) buffer[i] = raRead8(address + i);
	return num;
}

/* ---------- 通信（アプリに頼む） ---------- */
static void RC_CCONV raServerCall(const rc_api_request_t* request, rc_client_server_callback_t cb, void* cbData, rc_client_t* client) {
	(void) client;
	pthread_mutex_lock(&raLock);
	for (int i = 0; i < RA_REQ_MAX; ++i) {
		if (!raReqs[i].used) {
			raReqs[i].used = true;
			raReqs[i].sent = false;
			raReqs[i].id = raNextId++;
			raReqs[i].url = raDup(request->url);
			raReqs[i].post = raDup(request->post_data);
			raReqs[i].type = raDup(request->content_type);
			raReqs[i].cb = cb;
			raReqs[i].cbData = cbData;
			pthread_mutex_unlock(&raLock);
			return;
		}
	}
	pthread_mutex_unlock(&raLock);
	/* いっぱい：あとでやり直してもらう */
	rc_api_server_response_t r = { .body = "", .body_length = 0, .http_status_code = RC_API_SERVER_RESPONSE_RETRYABLE_CLIENT_ERROR };
	cb(&r, cbData);
}

/* 届いた返事を rc_client に渡す（コアの鍵を持った状態で呼ぶ） */
static void raProcessResponses(void) {
	for (;;) {
		pthread_mutex_lock(&raLock);
		if (raRespHead == raRespTail) {
			pthread_mutex_unlock(&raLock);
			return;
		}
		struct RaResponse resp = raResps[raRespHead++ % RA_REQ_MAX];
		struct RaRequest req = { 0 };
		for (int i = 0; i < RA_REQ_MAX; ++i) {
			if (raReqs[i].used && raReqs[i].id == resp.id) {
				req = raReqs[i];
				raReqs[i].used = false;
				break;
			}
		}
		pthread_mutex_unlock(&raLock);
		if (req.cb) {
			rc_api_server_response_t r = { .body = resp.body ? resp.body : "", .body_length = resp.body ? resp.len : 0, .http_status_code = resp.status };
			req.cb(&r, req.cbData);
		}
		free(req.url);
		free(req.post);
		free(req.type);
		free(resp.body);
	}
}

/* ---------- 出来事 ---------- */
static void RC_CCONV raEventHandler(const rc_client_event_t* e, rc_client_t* client) {
	(void) client;
	switch (e->type) {
	case RC_CLIENT_EVENT_ACHIEVEMENT_TRIGGERED:
		raEvent("🏆 実績を達成：%s（%u ポイント）\n%s", e->achievement->title, e->achievement->points, e->achievement->description);
		break;
	case RC_CLIENT_EVENT_GAME_COMPLETED:
		raEvent("🎉 このゲームの実績をすべて達成しました！");
		break;
	case RC_CLIENT_EVENT_SUBSET_COMPLETED:
		raEvent("🎉 %s の実績をすべて達成しました！", e->subset ? e->subset->title : "");
		break;
	case RC_CLIENT_EVENT_LEADERBOARD_STARTED:
		raEvent("ランキングに挑戦中：%s", e->leaderboard->title);
		break;
	case RC_CLIENT_EVENT_LEADERBOARD_FAILED:
		raEvent("ランキングの挑戦に失敗：%s", e->leaderboard->title);
		break;
	case RC_CLIENT_EVENT_LEADERBOARD_SUBMITTED:
		raEvent("ランキングに記録を送りました：%s（%s）", e->leaderboard->title, e->leaderboard->tracker_value);
		break;
	case RC_CLIENT_EVENT_SERVER_ERROR:
		raEvent("RetroAchievements のサーバーでエラー：%s", e->server_error->error_message);
		break;
	case RC_CLIENT_EVENT_DISCONNECTED:
		raEvent("RetroAchievements につながりません。達成した実績は、つながったら送ります");
		break;
	case RC_CLIENT_EVENT_RECONNECTED:
		raEvent("RetroAchievements につながりました（たまっていた実績を送りました）");
		break;
	case RC_CLIENT_EVENT_RESET:
		/* ハードコアを有効にした：最初から */
		core->reset(core);
		break;
	default:
		break;
	}
}

static void RC_CCONV raLog(const char* message, const rc_client_t* client) {
	(void) client;
	LOGI("rcheevos: %s", message);
}

static void RC_CCONV raLoginDone(int result, const char* error, rc_client_t* client, void* userdata) {
	(void) userdata;
	if (result != RC_OK) {
		raEvent("RetroAchievements にログインできませんでした：%s", error ? error : "");
		return;
	}
	const rc_client_user_t* u = rc_client_get_user_info(client);
	if (u) {
		pthread_mutex_lock(&raLock);
		snprintf(raNewToken, sizeof(raNewToken), "%s", u->token ? u->token : "");
		raNewTokenReady = true;
		pthread_mutex_unlock(&raLock);
		raEvent("RetroAchievements に %s としてログインしました（%u ポイント）", u->display_name, raHardcore ? u->score : u->score_softcore);
	}
}

static void RC_CCONV raGameDone(int result, const char* error, rc_client_t* client, void* userdata) {
	(void) userdata;
	if (result == RC_NO_GAME_LOADED) {
		raEvent("このゲーム（この ROM）は RetroAchievements に登録されていません");
		return;
	}
	if (result != RC_OK) {
		raEvent("実績を読み込めませんでした：%s", error ? error : "");
		return;
	}
	raGameLoaded = true;
	const rc_client_game_t* g = rc_client_get_game_info(client);
	rc_client_user_game_summary_t sum;
	rc_client_get_user_game_summary(client, &sum);
	atomic_store(&raHardcoreOn, rc_client_get_hardcore_enabled(client) != 0);
	if (!rc_client_has_achievements(client)) {
		raEvent("「%s」には、まだ実績がありません", g ? g->title : "");
	} else {
		raEvent("「%s」：実績 %u 個のうち %u 個を達成済み%s", g ? g->title : "", sum.num_core_achievements, sum.num_unlocked_achievements,
		        rc_client_get_hardcore_enabled(client) ? "（ハードコア）" : "");
	}
}

/* ---------- 始める・終わる ---------- */
static void raStart(void) {
	if (!raWanted || raClient || !core) return;
	raClient = rc_client_create(raReadMemory, raServerCall);
	if (!raClient) return;
	rc_client_enable_logging(raClient, RC_CLIENT_LOG_LEVEL_WARN, raLog);
	rc_client_set_event_handler(raClient, raEventHandler);
	rc_client_set_hardcore_enabled(raClient, raHardcore ? 1 : 0);
	atomic_store(&raHardcoreOn, raHardcore);
	raGameLoaded = false;
	if (raToken[0]) {
		rc_client_begin_login_with_token(raClient, raUser, raToken, raLoginDone, NULL);
	} else if (raPassword[0]) {
		rc_client_begin_login_with_password(raClient, raUser, raPassword, raLoginDone, NULL);
	} else {
		return;
	}
	/* ROM の MD5（GB / GBC / GBA は ROM 全体の MD5） */
	const uint8_t* rom;
	size_t size;
	uint32_t console;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		rom = (const uint8_t*) gba->memory.rom;
		size = gba->pristineRomSize;
		console = RC_CONSOLE_GAMEBOY_ADVANCE;
	} else {
		struct GB* gb = core->board;
		rom = gb->memory.rom;
		size = gb->pristineRomSize;
		console = (rom && size > 0x143 && (rom[0x143] & 0x80)) ? RC_CONSOLE_GAMEBOY_COLOR : RC_CONSOLE_GAMEBOY;
	}
	(void) console;
	if (!rom || !size) return;
	md5_state_t st;
	md5_byte_t digest[16];
	md5_init(&st);
	md5_append(&st, rom, (int) size);
	md5_finish(&st, digest);
	char hash[33];
	for (int i = 0; i < 16; ++i) snprintf(hash + i * 2, 3, "%02x", digest[i]);
	rc_client_begin_load_game(raClient, hash, raGameDone, NULL);
}

static void raStop(void) {
	if (!raClient) return;
	rc_client_unload_game(raClient);
	rc_client_destroy(raClient);
	raClient = NULL;
	raGameLoaded = false;
	atomic_store(&raHardcoreOn, false);
	pthread_mutex_lock(&raLock);
	for (int i = 0; i < RA_REQ_MAX; ++i) {
		if (raReqs[i].used) {
			free(raReqs[i].url);
			free(raReqs[i].post);
			free(raReqs[i].type);
			raReqs[i].used = false;
		}
	}
	while (raRespHead != raRespTail) free(raResps[raRespHead++ % RA_REQ_MAX].body);
	pthread_mutex_unlock(&raLock);
}

/* 毎フレーム（本当に進めたフレームだけ。ランアヘッドの先読みでは呼ばない） */
static void raFrame(void) {
	if (!raClient) return;
	raProcessResponses();
	rc_client_do_frame(raClient);
}

static bool raParse(const char* k, const char* v) {
	if (!strcmp(k, "raUser")) { snprintf(raUser, sizeof(raUser), "%s", v); raWanted = v[0] != 0; }
	else if (!strcmp(k, "raToken")) snprintf(raToken, sizeof(raToken), "%s", v);
	else if (!strcmp(k, "raPassword")) snprintf(raPassword, sizeof(raPassword), "%s", v);
	else if (!strcmp(k, "raHardcore")) raHardcore = atoi(v) != 0;
	else return false;
	return true;
}

static void raReset(void) {
	raUser[0] = raToken[0] = raPassword[0] = 0;
	raHardcore = false;
	raWanted = false;
}

/* ハードコアで遊んでいる（ステート・チート・巻き戻し・スローを止める） */
static bool raHardcoreBlocks(void) {
	return raClient && atomic_load(&raHardcoreOn);
}

/* ゲームのリセット・ステートの読み込みのあと */
static void raAfterReset(void) {
	if (raClient) rc_client_reset(raClient);
}
static void raAfterLoadState(void) {
	if (raClient) rc_client_deserialize_progress(raClient, NULL); /* 実績の途中経過はやり直し */
}

#else
static void raStart(void) {}
static void raStop(void) {}
static void raFrame(void) {}
static bool raParse(const char* k, const char* v) { (void) k; (void) v; return false; }
static void raReset(void) {}
static bool raHardcoreBlocks(void) { return false; }
static void raAfterReset(void) {}
static void raAfterLoadState(void) {}
#endif

#endif
