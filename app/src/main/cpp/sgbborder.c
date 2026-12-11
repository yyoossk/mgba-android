/*
 * スーパーゲームボーイの外側の枠を、ほかの機種（ゲームボーイ・ゲームボーイカラー・ゲームボーイアドバンス）で
 * 動かしているときにも出す。
 *
 *   1. ゲームを読み込んだら、裏で自動で 2 本目のエミュレーターをスーパーゲームボーイとして動かし、
 *      ゲームが送ってくる枠の絵を取り出す（ボタンは押さない。最長 1800 フレーム見続ける）。
 *      最初は mGBA の既定の枠が出るので、別の枠が安定して出たらそちらに差し替える
 *      （枠を送るのが遅いゲームでは、既定の枠だけ拾って終わると本物の枠が出ないため）。
 *      取り出した枠はセーブの隣（.sgbborder）に、ROM の大きさ・更新時刻と一緒に覚えておき、
 *      次からは動かさずに使う。ROM が差し替わっていたら取り直す。
 *      枠がなかったことは覚えない（取り出しが途中で止まった・失敗したことを「枠なし」と
 *      決めつけると、そのゲームでは二度と枠が出なくなるため。次に読み込んだときに取り直す）。
 *   2. 毎フレーム、160×144 の絵を 256×224 の真ん中（48, 40）に移し、まわりに枠を描く。
 *
 * mgba_jni.c から #include される（gbextra.c のあと）。
 */
#ifndef SGBB_INCLUDED
#define SGBB_INCLUDED

#include <sys/stat.h>

#define SGBB_W 256
#define SGBB_H 224
#define SGBB_X 48
#define SGBB_Y 40

static bool sgbbWanted = false;                 /* 設定：ほかの機種でも枠を出す */
static color_t* sgbbBorder = NULL;              /* 256×224 の枠（真ん中は使わない） */
static atomic_bool sgbbReady = false;           /* 枠が使える */
static pthread_t sgbbThread;
static bool sgbbThreadOn = false;
static atomic_bool sgbbCancel = false;
static char sgbbPath[1024];
static bool sgbbActive = false;                 /* 絵を書く場所を真ん中にずらした */
static uint32_t sgbbRomSize = 0;                /* 枠を覚えたときの ROM の大きさ */
static int64_t sgbbRomMtime = 0;                /* 枠を覚えたときの ROM の更新時刻 */

/* 覚えた枠の頭：印・ROM の大きさ・ROM の更新時刻（古い形式のファイルは印がないので取り直す） */
#define SGBB_MAGIC "SGBBRD02"
#define SGBB_HDR_LEN 20 /* 印 8 + 大きさ 4 + 更新時刻 8 */

static bool sgbbInWindow(unsigned x, unsigned y) {
	return x >= SGBB_X && x < SGBB_X + GB_VIDEO_HORIZONTAL_PIXELS && y >= SGBB_Y && y < SGBB_Y + GB_VIDEO_VERTICAL_PIXELS;
}

/* 枠に絵があるか（全部同じ色なら、ゲームが枠を送っていない） */
static bool sgbbHasArt(const color_t* buf) {
	color_t first = buf[0];
	unsigned diff = 0;
	for (unsigned y = 0; y < SGBB_H; ++y) {
		for (unsigned x = 0; x < SGBB_W; ++x) {
			if (sgbbInWindow(x, y)) continue;
			if (buf[y * MAX_W + x] != first && ++diff > 64) return true;
		}
	}
	return false;
}

static bool sgbbSameBorder(const color_t* a, const color_t* b) {
	for (unsigned y = 0; y < SGBB_H; ++y) {
		for (unsigned x = 0; x < SGBB_W; ++x) {
			if (!sgbbInWindow(x, y) && a[y * MAX_W + x] != b[y * MAX_W + x]) return false;
		}
	}
	return true;
}

static bool sgbbLoadFile(void) {
	if (!sgbbPath[0]) return false;
	FILE* f = fopen(sgbbPath, "rb");
	if (!f) return false;
	/* 頭を見て、今の ROM のものか確かめる（古い形式・別 ROM のもの・空のファイルは使わない） */
	unsigned char hdr[SGBB_HDR_LEN];
	uint32_t size = 0;
	int64_t mtime = 0;
	bool hdrOk = fread(hdr, 1, SGBB_HDR_LEN, f) == SGBB_HDR_LEN
		&& memcmp(hdr, SGBB_MAGIC, 8) == 0;
	if (hdrOk) {
		memcpy(&size, hdr + 8, 4);
		memcpy(&mtime, hdr + 12, 8);
		hdrOk = size == sgbbRomSize && mtime == sgbbRomMtime;
	}
	color_t* buf = hdrOk ? calloc(MAX_W * SGBB_H, sizeof(color_t)) : NULL;
	bool ok = false;
	if (buf) {
		for (unsigned y = 0; y < SGBB_H; ++y) {
			if (fread(buf + y * MAX_W, sizeof(color_t), SGBB_W, f) != SGBB_W) break;
			if (y == SGBB_H - 1) ok = true;
		}
	}
	fclose(f);
	if (ok) {
		free(sgbbBorder);
		sgbbBorder = buf;
		atomic_store(&sgbbReady, true);
		return true;
	}
	free(buf);
	return false;
}

static void sgbbSaveFile(const color_t* buf) {
	if (!sgbbPath[0] || !buf) return;
	FILE* f = fopen(sgbbPath, "wb");
	if (!f) return;
	unsigned char hdr[SGBB_HDR_LEN];
	memset(hdr, 0, sizeof(hdr));
	memcpy(hdr, SGBB_MAGIC, 8);
	memcpy(hdr + 8, &sgbbRomSize, 4);
	memcpy(hdr + 12, &sgbbRomMtime, 8);
	fwrite(hdr, 1, SGBB_HDR_LEN, f);
	for (unsigned y = 0; y < SGBB_H; ++y) fwrite(buf + y * MAX_W, sizeof(color_t), SGBB_W, f);
	fclose(f);
}

struct SgbbJob { char* romPath; char** patches; int patchCount; bool useCache; };

static void sgbbFreeJob(struct SgbbJob* j) {
	if (!j) return;
	free(j->romPath);
	for (int i = 0; i < j->patchCount; ++i) free(j->patches[i]);
	free(j->patches);
	free(j);
}

/* 裏で、スーパーゲームボーイとして動かして枠を取り出す */
static void* sgbbRun(void* arg) {
	struct SgbbJob* j = arg;
	struct VFile* rom = j->patchCount > 0 ? buildPatchedRom(j->romPath, j->patches, j->patchCount) : VFileOpen(j->romPath, O_RDONLY);
	struct mCore* c = rom ? mCoreFindVF(rom) : NULL;
	color_t* video = NULL;
	color_t* last = NULL;
	color_t* candidate = NULL;
	bool loaded = false;
	if (!c || c->platform(c) != mPLATFORM_GB || !c->init(c)) {
		c = NULL; /* GB でない・作れなかった（作りかけのものは触らない） */
		goto done;
	}
	mCoreInitConfig(c, NULL);
	static const char* keys[] = { "gb.model", "sgb.model", "cgb.model", "cgb.hybridModel", "cgb.sgbModel" };
	for (size_t i = 0; i < sizeof(keys) / sizeof(keys[0]); ++i) mCoreConfigSetOverrideValue(&c->config, keys[i], "SGB");
	mCoreConfigSetOverrideValue(&c->config, "sgb.borders", "1");
	mCoreConfigSetOverrideValue(&c->config, "useCgbColors", "0");
	struct mCoreOptions opts = { .useBios = false, .skipBios = true, .volume = 0 };
	mCoreConfigLoadDefaults(&c->config, &opts);
	c->loadConfig(c, &c->config);
	video = calloc(MAX_W * MAX_H, sizeof(color_t));
	last = calloc(MAX_W * MAX_H, sizeof(color_t));
	if (!video || !last) goto done;
	c->setVideoBuffer(c, video, MAX_W);
	c->setAudioBufferSize(c, 0x4000);
	if (!c->loadROM(c, rom)) goto done;
	rom = NULL; /* コアが閉じる */
	loaded = true;
	if (!(GBValidModels(((struct GB*) c->board)->memory.rom) & GB_MODEL_SGB)) goto done; /* スーパーゲームボーイに対応していない */
	c->reset(c);
	bool haveLast = false;
	for (int frame = 1; frame <= 1800 && !atomic_load(&sgbbCancel); ++frame) {
		c->runFrame(c);
		if (frame % 30) continue;
		unsigned w = 0, h = 0;
		CORE_VIDEO_SIZE(c, &w, &h);
		if (w != SGBB_W || h != SGBB_H || !sgbbHasArt(video)) { haveLast = false; continue; }
		if (haveLast && sgbbSameBorder(video, last)) {
			/* 安定した枠。前に出した枠と違えば差し替える。最初は mGBA の既定の枠が
			 * 安定して出るが、枠を送るのが遅いゲームでは本物の枠があとから来るので、
			 * 最初の枠で終わらずに最後まで見続ける */
			if (!candidate || !sgbbSameBorder(video, candidate)) {
				if (!candidate) candidate = calloc(MAX_W * MAX_H, sizeof(color_t));
				if (candidate) {
					memcpy(candidate, video, MAX_W * MAX_H * sizeof(color_t));
					if (!sgbbBorder) sgbbBorder = calloc(MAX_W * SGBB_H, sizeof(color_t));
					if (sgbbBorder) {
						memcpy(sgbbBorder, candidate, MAX_W * SGBB_H * sizeof(color_t));
						atomic_store(&sgbbReady, true);
					}
				}
			}
		}
		memcpy(last, video, MAX_W * MAX_H * sizeof(color_t));
		haveLast = true;
	}
done:
	if (!atomic_load(&sgbbCancel)) {
		if (candidate) {
			/* パッチを当てたときの枠は覚えない（パッチを外したときに残ってしまうため） */
			if (j->useCache) sgbbSaveFile(candidate);
			LOGI("スーパーゲームボーイの枠を取り出しました");
		} else {
			/* 枠がなかったことは覚えない（次に読み込んだときに取り直す） */
			LOGI("スーパーゲームボーイの枠はありませんでした");
		}
	}
	if (c) {
		if (loaded) c->unloadROM(c);
		mCoreConfigDeinit(&c->config);
		c->deinit(c);
	}
	if (rom) rom->close(rom);
	free(video);
	free(last);
	free(candidate);
	sgbbFreeJob(j);
	return NULL;
}

static void sgbbStop(void) {
	if (sgbbThreadOn) {
		atomic_store(&sgbbCancel, true);
		pthread_join(sgbbThread, NULL);
		sgbbThreadOn = false;
	}
	atomic_store(&sgbbCancel, false);
	atomic_store(&sgbbReady, false);
	sgbbActive = false;
	free(sgbbBorder);
	sgbbBorder = NULL;
}

static void sgbbStart(const char* romPath, char** patches, int patchCount) {
	sgbbStop();
	if (!sgbbWanted || !core || core->platform(core) != mPLATFORM_GB || !romPath) return;
	if (((struct GB*) core->board)->model & GB_MODEL_SGB) return; /* もともとスーパーゲームボーイで動かしている */
	/* 覚えた枠は、今の ROM（大きさ・更新時刻が同じもの）のときだけ使う */
	struct stat rst;
	if (stat(romPath, &rst) == 0) {
		sgbbRomSize = (uint32_t) rst.st_size;
		sgbbRomMtime = (int64_t) rst.st_mtime;
	} else {
		sgbbRomSize = 0;
		sgbbRomMtime = 0;
	}
	/* パッチを当てているときは、覚えた枠を使わない（パッチで枠が変わる・付くことがあるため） */
	bool useCache = patchCount <= 0;
	if (useCache && sgbbLoadFile()) return;
	/* 覚えた枠が使えない（ない・古い形式・別 ROM のもの・途中で切れている等）ときは取り直す */
	struct SgbbJob* j = calloc(1, sizeof(*j));
	if (!j) return;
	j->useCache = useCache;
	j->romPath = strdup(romPath);
	if (patchCount > 0) {
		j->patches = calloc((size_t) patchCount, sizeof(char*));
		for (int i = 0; j->patches && i < patchCount; ++i) j->patches[i] = strdup(patches[i]);
		j->patchCount = j->patches ? patchCount : 0;
	}
	if (pthread_create(&sgbbThread, NULL, sgbbRun, j) == 0) sgbbThreadOn = true;
	else sgbbFreeJob(j);
}

/*
 * 枠が使えるようになったら、エミュレーターが絵を書く場所を 256×224 の真ん中（48, 40）にずらす
 * （1 行の幅はもともと 256 なので、ずらすだけで枠の内側に描かれる。ランアヘッドで何度描いても崩れない）
 */

static void sgbbFill(color_t* buf) {
	if (!buf) return;
	for (unsigned y = 0; y < SGBB_H; ++y) {
		color_t* d = buf + (size_t) y * MAX_W;
		const color_t* s = sgbbBorder + (size_t) y * MAX_W;
		if (y < SGBB_Y || y >= SGBB_Y + GB_VIDEO_VERTICAL_PIXELS) {
			memcpy(d, s, SGBB_W * sizeof(color_t));
		} else {
			memcpy(d, s, SGBB_X * sizeof(color_t));
			memcpy(d + SGBB_X + GB_VIDEO_HORIZONTAL_PIXELS, s + SGBB_X + GB_VIDEO_HORIZONTAL_PIXELS, (SGBB_W - SGBB_X - GB_VIDEO_HORIZONTAL_PIXELS) * sizeof(color_t));
		}
	}
}

/* 毎フレーム（絵の大きさを決める前） */
static void sgbbCompose(unsigned* w, unsigned* h) {
	if (!sgbbWanted || !videoBuffer || !core) return;
	if (!sgbbActive) {
		if (!atomic_load(&sgbbReady) || !sgbbBorder) return;
		if (*w != GB_VIDEO_HORIZONTAL_PIXELS || *h != GB_VIDEO_VERTICAL_PIXELS) return;
		const size_t off = (size_t) SGBB_Y * MAX_W + SGBB_X;
		/* 今の絵も真ん中へ移しておく（次のフレームから、エミュレーターが真ん中に描く） */
		for (int y = GB_VIDEO_VERTICAL_PIXELS - 1; y >= 0; --y) {
			memmove(videoBuffer + off + (size_t) y * MAX_W, videoBuffer + (size_t) y * MAX_W, GB_VIDEO_HORIZONTAL_PIXELS * sizeof(color_t));
		}
		core->setVideoBuffer(core, videoBuffer + off, MAX_W);
		if (aheadCore && aheadVideo) aheadCore->setVideoBuffer(aheadCore, aheadVideo + off, MAX_W);
		sgbbActive = true;
		LOGI("スーパーゲームボーイの枠を付けて表示します");
	}
	sgbbFill(videoBuffer);
	if (aheadCore && aheadVideo) sgbbFill(aheadVideo);
	*w = SGBB_W;
	*h = SGBB_H;
}

static bool sgbbParse(const char* k, const char* v) {
	if (!strcmp(k, "sgbBorderAny")) {
		sgbbWanted = atoi(v) != 0;
		return true;
	}
	return false;
}

static void sgbbReset(void) {
	sgbbWanted = false;
}

static void sgbbSetSavePath(const char* savePath) {
	if (savePath && savePath[0]) snprintf(sgbbPath, sizeof(sgbbPath), "%s.sgbborder", savePath);
	else sgbbPath[0] = 0;
}

#endif
