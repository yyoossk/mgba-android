/*
 * mGBA for Android - 追加機能（mgba_jni.c の最後で #include する）
 *   互換性：VBA 互換・ミラーリング・待機場所の指定・ポケットプリンター・Dolphin 連動・
 *           eリーダーの画像読み取り・音のチャンネルのミュート・音量・
 *           スーパーゲームボーイの 2〜4 人・操作の記録と再生・メモリ / VRAM / IO の読み出し
 *   遅延  ：2 本目のエミュレーターでのランアヘッド（ボタンが変わったときだけ計算し直す）・
 *           画面の切り替わりに合わせるモード・フレーム遅延・黒挿入・入力から表示までの計測
 */

/* プリンターは安定版・開発版の両方で使う（printer.h・sio.h・GBPrinter の実装は両コアで同一） */
#include <mgba/internal/gb/sio/printer.h>
#ifndef MGBA_DEV
#include <mgba/internal/gba/sio/dolphin.h>
#include <mgba/internal/gba/cart/ereader.h>
#endif

/* ======================================================================
 * スーパーゲームボーイの 2〜4 人（gb/io.c を少し書き換えたものを使う。CMakeLists.txt 参照）
 * ====================================================================== */
uint8_t mgbaAndroidSgbKeys[4];

JNIEXPORT void JNICALL JNI_FN(setSgbKeys)(JNIEnv* env, jclass clazz, jint player, jint k) {
	(void) env;
	(void) clazz;
	if (player >= 1 && player <= 3) {
		mgbaAndroidSgbKeys[player] = (uint8_t) k;
	}
}

/* mGBA の eリーダー読み取りが使う縮小処理（本来は FFmpeg）。明るさ（1 画素 1 バイト）を面積平均で縮める */
void FFmpegScale(const void* input, int iwidth, int iheight, unsigned istride, void* output, int owidth, int oheight, unsigned ostride, enum mColorFormat format, int quality);
void FFmpegScale(const void* input, int iwidth, int iheight, unsigned istride, void* output, int owidth, int oheight, unsigned ostride, enum mColorFormat format, int quality) {
	(void) format;
	(void) quality;
	const uint8_t* in = input;
	uint8_t* out = output;
	for (int y = 0; y < oheight; ++y) {
		int y0 = y * iheight / oheight;
		int y1 = (y + 1) * iheight / oheight;
		if (y1 <= y0) y1 = y0 + 1;
		for (int x = 0; x < owidth; ++x) {
			int x0 = x * iwidth / owidth;
			int x1 = (x + 1) * iwidth / owidth;
			if (x1 <= x0) x1 = x0 + 1;
			unsigned sum = 0, n = 0;
			for (int yy = y0; yy < y1 && yy < iheight; ++yy) {
				for (int xx = x0; xx < x1 && xx < iwidth; ++xx) {
					sum += in[(size_t) yy * istride + (size_t) xx];
					++n;
				}
			}
			out[(size_t) y * ostride + (size_t) x] = (uint8_t) (n ? sum / n : 0);
		}
	}
}

/* ======================================================================
 * 録画用：出した音を写しておく（録画しているときだけ）
 * ====================================================================== */
#define CAPTURE_FRAMES 65536
static int16_t captureBuf[CAPTURE_FRAMES * 2];
static atomic_uint captureHead = 0, captureTail = 0;
static atomic_bool captureOn = false;

static void audioCapture(const int16_t* s, unsigned frames) {
	unsigned head = atomic_load(&captureHead);
	unsigned tail = atomic_load(&captureTail);
	for (unsigned i = 0; i < frames; ++i) {
		if (head - tail >= CAPTURE_FRAMES) {
			break; /* 読まれていない：あふれた分は捨てる */
		}
		unsigned p = head % CAPTURE_FRAMES;
		captureBuf[p * 2] = s[i * 2];
		captureBuf[p * 2 + 1] = s[i * 2 + 1];
		++head;
	}
	atomic_store(&captureHead, head);
}

JNIEXPORT void JNICALL JNI_FN(setAudioCapture)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&captureTail, atomic_load(&captureHead));
	atomic_store(&captureOn, on);
}

/* 写しておいた音を読む（ステレオ 48kHz。戻り値は読んだフレーム数） */
JNIEXPORT jint JNICALL JNI_FN(readAudioCapture)(JNIEnv* env, jclass clazz, jshortArray out) {
	(void) clazz;
	jsize len = (*env)->GetArrayLength(env, out) / 2;
	unsigned head = atomic_load(&captureHead);
	unsigned tail = atomic_load(&captureTail);
	unsigned n = head - tail;
	if (n > (unsigned) len) {
		n = (unsigned) len;
	}
	jshort* dst = (*env)->GetShortArrayElements(env, out, NULL);
	if (!dst) {
		return 0; /* 取得失敗時は読み進めない（captureTail も進めない） */
	}
	for (unsigned i = 0; i < n; ++i) {
		unsigned p = (tail + i) % CAPTURE_FRAMES;
		dst[i * 2] = captureBuf[p * 2];
		dst[i * 2 + 1] = captureBuf[p * 2 + 1];
	}
	(*env)->ReleaseShortArrayElements(env, out, dst, 0);
	atomic_store(&captureTail, tail + n);
	return (jint) n;
}

JNIEXPORT void JNICALL JNI_FN(setAudioChannelEnabled)(JNIEnv* env, jclass clazz, jint channel, jboolean enable) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (core && core->enableAudioChannel) {
		core->enableAudioChannel(core, (size_t) channel, enable);
	}
	pthread_mutex_unlock(&coreLock);
}

JNIEXPORT void JNICALL JNI_FN(setAudioFilter)(JNIEnv* env, jclass clazz, jint gainPercent) {
	(void) env;
	(void) clazz;
	int g = gainPercent < 0 ? 0 : gainPercent > 400 ? 400 : gainPercent;
	raSetGain((float) g / 100.f); /* RetroArch の volume gain と同じ掛け算 */
}

/* ======================================================================
 * 途切れの原因の記録と、音の診断ログ
 * ====================================================================== */
static unsigned lastUnderruns = 0;

/* 途切れの原因を数える（第26弾）：0 = 計算が間に合わない、1 = 音の出力（端末）、2 = 切り替え（早送り・スローなど）、3 = そのほか（GC・温度・ほかのアプリ） */
static atomic_int underrunCause[5];
static atomic_int gcCountNow = 0;      /* Kotlin から：Java のゴミ集め（GC）の回数 */
static atomic_llong gcChangedAt = 0;   /* GC の回数が増えた時刻 */
static unsigned ucLastClear = 0;

/* 原因の番号だけを決める（数える・出すのは下の集約側）。
 * 駆動は端末の枯れそのもの（下の audioDiagUpdate）になったため、「端末の枯れが
 * 変化したか」は判別材料ではなく残余になる：材料がどれも当てはまらなければ、
 * 原因は端末側（1）。判定の材料は呼び出し時点のもの：エミュレーション時間、
 * 画面クリアの変化、直前の GC。材料の「前回値」はここでだけ更新する */
static int underrunClassifyCause(void) {
	int cause = 1; /* 音の出力（端末） */
	unsigned cc = atomic_load(&clearCount);
	if (atomic_load(&statEmuUs) > 15000) cause = 0;
	else if (cc != ucLastClear) cause = 2;
	else if (nowNs() - atomic_load(&gcChangedAt) < 1500000000LL) cause = 4; /* 直前に GC があった */
	ucLastClear = cc;
	return cause;
}

/* 「音が途切れました」の集約。
 * 枯れが続く間はカウンタがほぼフレームごとに増え続けることがあり、増えるたびに
 * 1 行出すとログが同じ行で埋まる（v1.0.18 の実機ログで 5 秒間に数百行出た）。
 * 増えた分はためておき、増えなくなって 0.5 秒たったら（＝枯れの区切りが終わったら）
 * まとめて 1 行だけ出す。増え続けるときも、区切りが始まって 5 秒ごとに 1 行は出す。
 * 原因は区切りの最初の増加で判定し、underrunCause は区切りごとに 1 回だけ数える
 * （5 秒診断要約・統計表示の「回数」は、増分ではなく区切りの数になる） */
#define UNDERRUN_QUIET_NS 500000000LL  /* 増えなくなってから区切りとみなすまでの静けさ */
#define UNDERRUN_MAX_NS 5000000000LL   /* 増え続けてもこの間隔で 1 行は出す */
static unsigned urPending = 0;         /* まだ出していない増加分 */
static int urCause = 3;                /* この区切りの原因 */
static int64_t urFirstNs = 0;          /* この区切りが始まった時刻 */
static int64_t urLastNs = 0;           /* 最後に増えた時刻 */

static void underrunEmit(void) {
	static const char* names[5] = { "計算が間に合わない", "音の出力（端末）", "切り替え（早送り・スローなど）", "そのほか（温度・ほかのアプリ）", "Java のゴミ集め（GC）" };
	if (urPending <= 1) {
		LOGI("音が途切れました（原因：%s）", names[urCause]);
	} else {
		LOGI("音が途切れました（原因：%s、%u 回分）", names[urCause], urPending);
	}
	urPending = 0;
}

/* カウンタの増加を取り込む。区切りの最初なら原因を判定して 1 回だけ数える。
 * 駆動カウンタ（端末の枯れ）は端末を開き直すと 0 に戻る。その巻き戻りは
 * 増加ではないので、基準を合わせ直すだけにして、偽の区切りにしない */
static void underrunNote(unsigned u, int64_t now) {
	if (u < lastUnderruns) {
		lastUnderruns = u;
		return;
	}
	unsigned inc = u - lastUnderruns;
	lastUnderruns = u;
	if (inc == 0) return;
	if (urPending == 0) {
		urCause = underrunClassifyCause();
		atomic_fetch_add(&underrunCause[urCause], 1);
		urFirstNs = now;
	}
	urPending += inc;
	urLastNs = now;
}

/* 区切りが終わった（または長く続いた）ら、ためた分を 1 行で出す */
static void underrunFlush(int64_t now) {
	if (urPending && (now - urLastNs >= UNDERRUN_QUIET_NS || now - urFirstNs >= UNDERRUN_MAX_NS)) {
		underrunEmit();
	}
}

/* 毎フレーム：途切れの増加を取り込んで集約し、診断がオンなら 5 秒ごとに 1 行出す。
 * 駆動は端末の枯れ（端末のキューが空になった回数）。パイプの不足はこの構成では
 * 通常動作点に近く（リングの定常たまりがほぼ 0）、本当に音が切れたことには
 * ならないため、ユーザー向けの判定には使わず、下の 5 秒診断要約
 * （android.audioDiag のゲート付き）にだけ出す */
static void audioDiagUpdate(void) {
	int64_t now = nowNs();
	underrunNote(raDiagDevUnderruns(), now);
	underrunFlush(now);
	/* 診断ログ（android.audioDiag=1 のときだけ。既定オフ）。
	 * 新しい経路の数で 5 秒ごとに 1 行出す：パイプの不足か、端末の枯れか、レート補正か */
	if (atomic_load(&audioDiag)) {
		static int diagTick = 0;
		unsigned fill = ringAvail();
		if (fill < diagMinFill) diagMinFill = fill; /* この 5 秒でたまりがいちばん少なかったとき */
		if (++diagTick >= 300) {
			diagTick = 0;
			unsigned diagU = raDiagPipeUnderruns();
			int diagX = (int) raDiagDevUnderruns();
			unsigned diagFill = ringAvail();
			double adj = raDiagRateAdjust();
			LOGI("音の診断：パイプの不足 %u 回・端末の枯れ %d 回・たまり %u・レート補正 %.5f",
			     diagU, diagX, diagFill, adj);
			if (!diagOpenLogged && raAudioIsOpen()) diagLogOpen();
			diagFileWrite("音の診断［%lld秒］：パイプの不足 %u 回・端末の枯れ %d 回・たまり %u（この5秒の最小 %u）・レート補正 %.5f\n",
			              diagElapsedSec(), diagU, diagX, diagFill,
			              diagMinFill == 0xFFFFFFFFu ? diagFill : diagMinFill, adj);
			diagMinFill = 0xFFFFFFFFu;
		}
	}
}


/* ======================================================================
 * 操作の記録と再生（不具合の再現用）
 *   記録：開始時にステートセーブし、以後のフレームごとのボタンを残す
 *   再生：そのステートを読み、記録したボタンを順に入れる
 * ====================================================================== */
static uint16_t* movieKeys = NULL;
static size_t movieLen = 0, movieCap = 0, moviePos = 0;
static atomic_int movieMode = 0; /* 0 = なし、1 = 記録中、2 = 再生中 */

/* 入力から表示までの計測 */
static atomic_llong inputChangedAt = 0;
static atomic_bool inputPending = false;
static atomic_int statInputMs10 = 0;
static unsigned lastKeysSeen = 0;

static unsigned inputHookKeys(unsigned k) {
	int mode = atomic_load(&movieMode);
	if (mode == 1) {
		if (movieLen == movieCap) {
			size_t newCap = movieCap ? movieCap * 2 : 4096;
			uint16_t* newKeys = realloc(movieKeys, newCap * sizeof(uint16_t));
			if (!newKeys) {
				return k; /* 確保失敗：元のバッファを残し、このフレームのキーは記録しない */
			}
			movieKeys = newKeys;
			movieCap = newCap;
		}
		movieKeys[movieLen++] = (uint16_t) k;
	} else if (mode == 2) {
		if (moviePos < movieLen) {
			k = movieKeys[moviePos++];
		} else {
			atomic_store(&movieMode, 0);
			LOGI("操作の再生が終わりました");
		}
	}
	if (k != lastKeysSeen) {
		lastKeysSeen = k;
	}
	return k;
}

/* このフレームの絵を画面に出したとき（入力から表示までを計る） */
static void inputHookPresented(void) {
	if (atomic_exchange(&inputPending, false)) {
		int64_t dt = nowNs() - atomic_load(&inputChangedAt);
		if (dt > 0 && dt < 1000000000LL) {
			atomic_store(&statInputMs10, (int) (dt / 100000));
		}
	}
}

JNIEXPORT jboolean JNICALL JNI_FN(startRecording)(JNIEnv* env, jclass clazz, jstring jState) {
	(void) clazz;
	char* path = dupString(env, jState);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && path && !rbActive && !netActive && !linkActive && atomic_load(&movieMode) == 0) { /* 通信中・ムービーの記録／再生中は記録を始めない（startPlayback と同じ歯止め。セッション中の実演は相手の入力にも依存し、記録と再生は同時に走らせないため） */
		struct VFile* vf = VFileOpen(path, O_CREAT | O_TRUNC | O_RDWR);
		if (vf) {
			ok = mCoreSaveStateNamed(core, vf, SAVESTATE_RTC | SAVESTATE_SAVEDATA);
			vf->close(vf);
		}
		movieLen = 0;
		moviePos = 0;
		if (ok) {
			atomic_store(&movieMode, 1);
		}
	}
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

JNIEXPORT jboolean JNICALL JNI_FN(stopRecording)(JNIEnv* env, jclass clazz, jstring jKeys) {
	(void) clazz;
	char* path = dupString(env, jKeys);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (atomic_load(&movieMode) == 1 && path) {
		FILE* f = fopen(path, "wb");
		if (f) {
			uint32_t n = (uint32_t) movieLen;
			fwrite("MGBAKEYS", 1, 8, f);
			fwrite(&n, sizeof(n), 1, f);
			fwrite(movieKeys, sizeof(uint16_t), movieLen, f);
			fclose(f);
			ok = true;
		}
	}
	atomic_store(&movieMode, 0);
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

JNIEXPORT jboolean JNICALL JNI_FN(startPlayback)(JNIEnv* env, jclass clazz, jstring jState, jstring jKeys) {
	(void) clazz;
	char* statePath = dupString(env, jState);
	char* keysPath = dupString(env, jKeys);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	FILE* f = keysPath ? fopen(keysPath, "rb") : NULL;
	if (core && f && !rbActive && !netActive && !linkActive && atomic_load(&movieMode) == 0) { /* 通信中・ムービーの記録／再生中は再生しない（自分のコアだけ記録時点へ飛んで相手とずれるため。loadState 等の歯止めの集約の外にある読み込み経路のため、ここでも確認する） */
		char magic[8];
		uint32_t n = 0;
		if (fread(magic, 1, 8, f) == 8 && !memcmp(magic, "MGBAKEYS", 8) && fread(&n, sizeof(n), 1, f) == 1) {
			/* キーはまず別のバッファへ読み、再生が実際に始まるときだけ記録バッファと差し替える（ステートの読み込みに失敗しても記録バッファを壊さないため） */
			uint16_t* newKeys = malloc((n ? n : 1) * sizeof(uint16_t));
			size_t newLen = newKeys ? fread(newKeys, sizeof(uint16_t), n, f) : 0;
			if (newKeys) {
				struct VFile* vf = VFileOpen(statePath, O_RDONLY);
				if (vf) {
					ok = mCoreLoadStateNamed(core, vf, SAVESTATE_RTC | SAVESTATE_SAVEDATA);
					vf->close(vf);
				}
			}
			if (ok) {
				free(movieKeys);
				movieKeys = newKeys;
				movieCap = n;
				movieLen = newLen;
				moviePos = 0;
				atomic_store(&movieMode, 2);
			} else {
				free(newKeys);
			}
		}
	}
	if (f) {
		fclose(f);
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	free(statePath);
	free(keysPath);
	return ok;
}

/* 0 = なし、1 = 記録中、2 = 再生中 */
JNIEXPORT jint JNICALL JNI_FN(getMovieMode)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&movieMode);
}

/* ======================================================================
 * メモリ・VRAM・パレット・IO の読み出し（ビューア用）
 * ====================================================================== */
JNIEXPORT jbyteArray JNICALL JNI_FN(readMemory)(JNIEnv* env, jclass clazz, jlong address, jint size) {
	(void) clazz;
	if (size <= 0 || size > 0x40000) {
		return NULL;
	}
	uint8_t* buf = malloc((size_t) size);
	if (!buf) {
		return NULL;
	}
	pthread_mutex_lock(&coreLock);
	if (!core) {
		pthread_mutex_unlock(&coreLock);
		free(buf);
		return NULL;
	}
	{
		if (core->platform(core) == mPLATFORM_GBA && (address & 1) == 0 && (size & 1) == 0) {
			/* VRAM などは 16 ビット単位で読む */
			for (jint i = 0; i < size; i += 2) {
				uint16_t v = (uint16_t) core->rawRead16(core, (uint32_t) (address + i), -1);
				buf[i] = (uint8_t) v;
				buf[i + 1] = (uint8_t) (v >> 8);
			}
		} else {
			for (jint i = 0; i < size; ++i) {
				buf[i] = (uint8_t) core->rawRead8(core, (uint32_t) (address + i), -1);
			}
		}
	}
	pthread_mutex_unlock(&coreLock);
	jbyteArray arr = (*env)->NewByteArray(env, size);
	if (arr) (*env)->SetByteArrayRegion(env, arr, 0, size, (const jbyte*) buf);
	free(buf);
	return arr;
}

/* 色（パレット）を ARGB で返す。GBA は 512 色（背景 256 + スプライト 256）、GB は 64 色 */
JNIEXPORT jintArray JNICALL JNI_FN(getPalettes)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint out[512];
	int n = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		for (int i = 0; i < 512; ++i) {
			uint16_t c = (uint16_t) core->rawRead16(core, 0x05000000u + (uint32_t) i * 2, -1);
			out[n++] = (jint) (0xFF000000u | ((uint32_t) ((c & 0x1F) << 3) << 16) | ((uint32_t) (((c >> 5) & 0x1F) << 3) << 8) | ((uint32_t) ((c >> 10) & 0x1F) << 3));
		}
	} else if (core) {
		struct GB* gb = core->board;
		for (int i = 0; i < 64; ++i) {
			uint16_t c = gb->video.palette[i];
			out[n++] = (jint) (0xFF000000u | ((uint32_t) ((c & 0x1F) << 3) << 16) | ((uint32_t) (((c >> 5) & 0x1F) << 3) << 8) | ((uint32_t) ((c >> 10) & 0x1F) << 3));
		}
	}
	pthread_mutex_unlock(&coreLock);
	jintArray arr = (*env)->NewIntArray(env, n);
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, n, out);
	return arr;
}

/* IO レジスタ（GBA: 0x04000000〜0x040003FE を 16 ビットで、GB: 0xFF00〜0xFF7F と 0xFFFF を 8 ビットで） */
JNIEXPORT jintArray JNICALL JNI_FN(getIoRegisters)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint out[0x200];
	int n = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		for (int i = 0; i < 0x200; ++i) {
			out[n++] = gba->memory.io[i];
		}
	} else if (core) {
		struct GB* gb = core->board;
		for (int i = 0; i < 0x80; ++i) {
			out[n++] = gb->memory.io[i];
		}
		out[n++] = gb->memory.ie;
	}
	pthread_mutex_unlock(&coreLock);
	jintArray arr = (*env)->NewIntArray(env, n);
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, n, out);
	return arr;
}

/* ======================================================================
 * ポケットプリンター（GB）：印刷された絵を ARGB で受け取り、アプリが PNG に保存する
 * 安定版・開発版の両方で有効（両コアの GBPrinter 実装とヘッダーは同一のため）。
 * 以前は開発版では受け口だけの空実装で、印刷が捨てられていた。
 * ====================================================================== */
static struct GBPrinter printer;
static bool printerAttached = false;
static jint* printedPixels = NULL;
static int printedHeight = 0;
/* 印刷蓄積の上限（行数）。アプリが takePrintedImage で受け取るまでの蓄積であり、
 * 1 回の印刷は高々数百行のため、4096 行（160×4096×4バイト＝2.5MB）あれば
 * 受け取り前に何十回分も印刷できる。これを超える分は捨てて蓄積を守る */
#define PRINTED_MAX_HEIGHT 4096
static bool printDonePending = false;
static pthread_mutex_t printLock = PTHREAD_MUTEX_INITIALIZER;

static void printerPrint(struct GBPrinter* p, int height, const uint8_t* data) {
	(void) p;
	static const uint32_t shades[4] = { 0xFFF8F8F8u, 0xFFA8A8A8u, 0xFF505050u, 0xFF000000u };
	pthread_mutex_lock(&printLock);
	int oldH = printedHeight;
	if (height < 0 || height > PRINTED_MAX_HEIGHT || oldH + height > PRINTED_MAX_HEIGHT) {
		/* 上限を超える印刷は捨てる（蓄積済みの分はそのまま受け取れるようにする） */
		LOGE("ポケットプリンター：蓄積の上限（%d 行）に達したため、この印刷を捨てます", PRINTED_MAX_HEIGHT);
		printDonePending = true;
		pthread_mutex_unlock(&printLock);
		return;
	}
	jint* newPixels = realloc(printedPixels, sizeof(jint) * 160 * (size_t) (oldH + height));
	if (!newPixels) {
		/* 確保失敗：元のバッファと蓄積済みの絵を残し、この印刷だけ捨てる */
		LOGE("ポケットプリンター：印刷バッファを確保できませんでした");
		printDonePending = true;
		pthread_mutex_unlock(&printLock);
		return;
	}
	printedPixels = newPixels;
	for (int y = 0; y < height; ++y) {
		for (int x = 0; x < 160; x += 4) {
			uint8_t b = data[(x + y * 160) / 4];
			jint* row = &printedPixels[(oldH + y) * 160 + x];
			row[0] = (jint) shades[(b >> 6) & 3];
			row[1] = (jint) shades[(b >> 4) & 3];
			row[2] = (jint) shades[(b >> 2) & 3];
			row[3] = (jint) shades[b & 3];
		}
	}
	printedHeight = oldH + height;
	printDonePending = true;
	pthread_mutex_unlock(&printLock);
	LOGI("ポケットプリンター：%d 行を印刷", height);
}

static void printerAttach(void) {
	if (core->platform(core) != mPLATFORM_GB) {
		return;
	}
	GBPrinterCreate(&printer);
	printer.print = printerPrint;
	struct GB* gb = core->board;
	GBSIOSetDriver(&gb->sio, &printer.d);
	printerAttached = true;
	LOGI("ポケットプリンターをつなぎました");
}

/* 印刷のあと、プリンターを次の印刷を受け付けられる状態に戻す（毎フレーム呼ぶ） */
static void printerUpdate(void) {
	if (!printerAttached) {
		return;
	}
	pthread_mutex_lock(&printLock);
	bool done = printDonePending;
	printDonePending = false;
	pthread_mutex_unlock(&printLock);
	if (done) {
		GBPrinterDonePrinting(&printer);
	}
}

static void printerDetach(void) {
	if (printerAttached && core) {
		struct GB* gb = core->board;
		GBSIOSetDriver(&gb->sio, NULL);
	}
	printerAttached = false;
}

/* 印刷された絵（幅 160）。まだなければ null。受け取ったら消える */
JNIEXPORT jintArray JNICALL JNI_FN(takePrintedImage)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jintArray arr = NULL;
	pthread_mutex_lock(&printLock);
	if (printedPixels && printedHeight > 0) {
		arr = (*env)->NewIntArray(env, 160 * printedHeight);
		if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 160 * printedHeight, printedPixels);
		free(printedPixels);
		printedPixels = NULL;
		printedHeight = 0;
	}
	pthread_mutex_unlock(&printLock);
	return arr;
}

#ifndef MGBA_DEV
/* ======================================================================
 * ゲームキューブとの連動（Dolphin とつなぐ）：GBA の JOY BUS
 * ====================================================================== */
static struct GBASIODolphin dolphin;
static bool dolphinCreated = false;
static atomic_bool dolphinConnected = false;
static char dolphinHost[64];

static void* dolphinConnectMain(void* arg) {
	(void) arg;
	struct Address addr;
	memset(&addr, 0, sizeof(addr));
	addr.version = IPV4;
	struct in_addr in;
	if (inet_pton(AF_INET, dolphinHost, &in) != 1) {
		LOGE("Dolphin の IP アドレスが正しくありません: %s", dolphinHost);
		return NULL;
	}
	addr.ipv4 = ntohl(in.s_addr);
	if (GBASIODolphinConnect(&dolphin, &addr, 0, 0)) {
		pthread_mutex_lock(&coreLock);
		if (core && core->platform(core) == mPLATFORM_GBA) {
			struct GBA* gba = core->board;
			GBASIOSetDriver(&gba->sio, &dolphin.d, SIO_JOYBUS);
			atomic_store(&dolphinConnected, true);
			LOGI("Dolphin（%s）とつながりました", dolphinHost);
		}
		pthread_mutex_unlock(&coreLock);
	} else {
		LOGE("Dolphin（%s）につなげませんでした。Dolphin 側で GBA（TCP）を有効にしてください", dolphinHost);
	}
	return NULL;
}

static void dolphinStart(const char* host) {
	snprintf(dolphinHost, sizeof(dolphinHost), "%s", host);
	GBASIODolphinCreate(&dolphin);
	dolphinCreated = true;
	pthread_t t;
	if (pthread_create(&t, NULL, dolphinConnectMain, NULL) == 0) {
		pthread_detach(t);
	}
}

static void dolphinStop(void) {
	if (!dolphinCreated) {
		return;
	}
	if (atomic_load(&dolphinConnected) && core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		GBASIOSetDriver(&gba->sio, NULL, SIO_JOYBUS);
	}
	GBASIODolphinDestroy(&dolphin);
	dolphinCreated = false;
	atomic_store(&dolphinConnected, false);
}

/* ======================================================================
 * カードeリーダー：カードの画像（ドットコード）を読み取る
 * ====================================================================== */
JNIEXPORT jboolean JNICALL JNI_FN(scanEReaderImage)(JNIEnv* env, jclass clazz, jintArray argb, jint w, jint h, jstring jTmp) {
	(void) clazz;
	char* tmp = dupString(env, jTmp);
	bool ok = false;
	jint* px = (*env)->GetIntArrayElements(env, argb, NULL);
	/* EReaderScanLoadImageA は 1 画素 4 バイトの 3 番目（Android の ARGB を little endian で並べたときの R）を明るさに使う */
	struct EReaderScan* scan = NULL;
	if (px) {
		scan = EReaderScanLoadImageA(px, (unsigned) w, (unsigned) h, (unsigned) w * 4);
		(*env)->ReleaseIntArrayElements(env, argb, px, JNI_ABORT);
	}
	if (scan) {
		if (EReaderScanCard(scan) && EReaderScanSaveRaw(scan, tmp, false)) {
			size_t size = 0;
			void* data = readWholeFile(tmp, &size);
			if (data) {
				pthread_mutex_lock(&coreLock);
				if (core && core->platform(core) == mPLATFORM_GBA) {
					GBACartEReaderQueueCard(core->board, data, size);
					ok = true;
				}
				pthread_mutex_unlock(&coreLock);
				free(data);
			}
		}
		EReaderScanDestroy(scan);
	}
	if (!ok) {
		LOGE("カードの画像を読み取れませんでした（まっすぐ・明るく・ドットコード全体が入るように撮ってください）");
	}
	free(tmp);
	return ok;
}
#else
/* プリンター（printerAttach / printerUpdate / printerDetach / takePrintedImage）は
 * 両コア共通の実装が上にあるので、ここでは作らない */
static void dolphinStart(const char* host) { (void) host; }
static void dolphinStop(void) {}
JNIEXPORT jboolean JNICALL JNI_FN(scanEReaderImage)(JNIEnv* env, jclass clazz, jintArray argb, jint w, jint h, jstring jTmp) {
	(void) env; (void) clazz; (void) argb; (void) w; (void) h; (void) jTmp;
	return false;
}
#endif

/* ======================================================================
 * 2 本目のエミュレーターでのランアヘッド（先読み）
 *   本体はいつもどおり 1 フレームずつ進め（音も本体から）、
 *   2 本目は「今のボタンのまま N フレーム先」を計算して、その絵を見せる。
 *   ボタンが変わったときだけ本体の状態を写して計算し直す（変わらなければ 1 フレーム進めるだけ）。
 *   本体の状態を戻さないので、音が乱れない。
 * ====================================================================== */
static struct mCore* aheadCore = NULL;
static color_t* aheadVideo = NULL;
static bool aheadValid = false;
static unsigned aheadKeys = 0;
static int aheadFrames = 0;     /* 1〜4 */
static void* aheadState = NULL;
static size_t aheadStateSize = 0;

static bool aheadStart(const char* romPath, char** patches, int patchCount, int frames) {
	struct VFile* rom = patchCount > 0 ? buildPatchedRom(romPath, patches, patchCount) : VFileOpen(romPath, O_RDONLY);
	if (!rom) {
		return false;
	}
	aheadCore = mCoreFindVF(rom);
	if (!aheadCore || !aheadCore->init(aheadCore)) {
		aheadCore = NULL;
		rom->close(rom);
		return false;
	}
	mCoreInitConfig(aheadCore, NULL);
	mCoreConfigCopyValue(&aheadCore->config, &core->config, "gb.model");
	struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0 };
	mCoreConfigLoadDefaults(&aheadCore->config, &opts);
	mCoreLoadForeignConfig(aheadCore, &core->config);
	aheadVideo = calloc(MAX_W * MAX_H, sizeof(color_t));
	if (!aheadVideo) {
		/* 確保失敗：NULL バッファをコアへ渡さず、loadROM 失敗時と同じ片付けで倒れる */
		mCoreConfigDeinit(&aheadCore->config);
		aheadCore->deinit(aheadCore);
		aheadCore = NULL;
		return false;
	}
	aheadCore->setVideoBuffer(aheadCore, aheadVideo, MAX_W);
	aheadCore->setAudioBufferSize(aheadCore, 0x4000);
	if (!aheadCore->loadROM(aheadCore, rom)) {
		mCoreConfigDeinit(&aheadCore->config);
		aheadCore->deinit(aheadCore);
		aheadCore = NULL;
		free(aheadVideo);
		aheadVideo = NULL;
		return false;
	}
	aheadCore->reset(aheadCore);
	aheadFrames = frames;
	aheadValid = false;
	LOGI("2 本目のエミュレーターで %d フレーム先読みします", frames);
	return true;
}

static void aheadThreadStop(void);
static void aheadStop(void) {
	aheadThreadStop();
	if (aheadCore) {
		aheadCore->unloadROM(aheadCore);
		mCoreConfigDeinit(&aheadCore->config);
		aheadCore->deinit(aheadCore);
		aheadCore = NULL;
	}
	free(aheadVideo);
	aheadVideo = NULL;
	free(aheadState);
	aheadState = NULL;
	aheadStateSize = 0;
	aheadValid = false;
}

static void aheadDropAudio(void) {
#ifndef MGBA_DEV
	blip_clear(aheadCore->getAudioChannel(aheadCore, 0));
	blip_clear(aheadCore->getAudioChannel(aheadCore, 1));
#else
	mAudioBufferClear(aheadCore->getAudioBuffer(aheadCore));
#endif
}

/* 見せない途中の絵は描かない（次の 1 フレームだけ描くのを省く。軽くなる） */
static bool aheadSkipDraw = true;
static void skipNextFrameDraw(struct mCore* c) {
	if (!aheadSkipDraw || !c) return;
	if (c->platform(c) == mPLATFORM_GBA) {
		((struct GBA*) c->board)->video.frameskipCounter = 1;
	} else if (c->platform(c) == mPLATFORM_GB) {
		((struct GB*) c->board)->video.frameskipCounter = 1;
	}
}

/* ---------- 2 本目を別のコアで同時に動かす ----------
 *   本体がフレーム t を計算するのと同時に、2 本目は「フレーム t の始まりの状態」から N + 1 フレーム先を計算する。
 *   （ボタンが変わっていなければ、2 本目は 1 フレーム進めるだけ）。待ち時間は長いほうだけになる */
static bool aheadParallel = true;
static pthread_t aheadThread;
static bool aheadThreadStarted = false;
static pthread_mutex_t aheadMutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t aheadCond = PTHREAD_COND_INITIALIZER;
static int aheadJobFrames = 0;      /* 0 = 仕事なし */
static bool aheadJobLoad = false;   /* 先に aheadState を読み込む */
static unsigned aheadJobKeys = 0;
static bool aheadJobDone = true;
static bool aheadQuit = false;
static bool aheadPending = false;   /* aheadBegin で仕事を出した */
static int64_t aheadWorkEma = 0;    /* 2 本目の 1 回の計算時間（短いときは、同時に動かすと受け渡しのほうが高くつく） */
static int aheadRecheck = 0;
static void aheadMeasure(int64_t dt) { aheadWorkEma = aheadWorkEma ? (aheadWorkEma * 15 + dt) / 16 : dt; }
static unsigned aheadBeginKeys = 0;

static void aheadRunJob(bool load, int frames, unsigned k) {
	int64_t t0 = nowNs();
	if (load && !aheadCore->loadState(aheadCore, aheadState)) {
		aheadValid = false;
		return;
	}
	for (int i = 0; i < frames; ++i) {
		if (i < frames - 1) skipNextFrameDraw(aheadCore); /* 見せるのは最後の 1 枚だけ */
		aheadCore->setKeys(aheadCore, k);
		aheadCore->runFrame(aheadCore);
	}
	aheadDropAudio();
	aheadMeasure(nowNs() - t0);
}

static void* aheadMain(void* arg) {
	(void) arg;
	boostThisThread();
	pthread_mutex_lock(&aheadMutex);
	for (;;) {
		while (!aheadQuit && aheadJobFrames == 0) pthread_cond_wait(&aheadCond, &aheadMutex);
		if (aheadQuit) break;
		int frames = aheadJobFrames;
		bool load = aheadJobLoad;
		unsigned k = aheadJobKeys;
		pthread_mutex_unlock(&aheadMutex);
		aheadRunJob(load, frames, k);
		pthread_mutex_lock(&aheadMutex);
		aheadJobFrames = 0;
		aheadJobDone = true;
		pthread_cond_broadcast(&aheadCond);
	}
	pthread_mutex_unlock(&aheadMutex);
	return NULL;
}

static void aheadThreadStop(void) {
	aheadWorkEma = 0;
	aheadRecheck = 0;
	if (!aheadThreadStarted) return;
	pthread_mutex_lock(&aheadMutex);
	aheadQuit = true;
	pthread_cond_broadcast(&aheadCond);
	pthread_mutex_unlock(&aheadMutex);
	pthread_join(aheadThread, NULL);
	aheadThreadStarted = false;
	aheadQuit = false;
	aheadPending = false;
	aheadJobFrames = 0;
	aheadJobDone = true;
}

/* 本体の 1 フレームの前に呼ぶ（同時に動かすとき） */
static void aheadBegin(void) {
	aheadPending = false;
	if (!aheadCore || !aheadParallel || atomic_load(&movieMode) != 0) return;
	/* 2 本目の計算が短い（1ms 未満）なら、順番に動かしたほうが速い。ときどき測り直す */
	if (aheadWorkEma > 0 && aheadWorkEma < 1000000 && ++aheadRecheck % 120 != 0) return;
	if (!aheadThreadStarted) {
		aheadQuit = false;
		if (pthread_create(&aheadThread, NULL, aheadMain, NULL) != 0) {
			aheadParallel = false;
			return;
		}
		aheadThreadStarted = true;
	}
	unsigned k = gbxKeys(atomic_load(&keys) | turboNow);
	bool load = !aheadValid || k != aheadKeys;
	int frames = 1;
	if (load) {
		size_t size = core->stateSize(core);
		if (size != aheadStateSize) {
			free(aheadState);
			aheadState = malloc(size);
			aheadStateSize = aheadState ? size : 0;
		}
		if (!aheadState || !core->saveState(core, aheadState)) {
			aheadValid = false;
			return;
		}
		frames = aheadFrames + 1; /* 本体がこれから 1 フレーム進むので、その分も */
	}
	pthread_mutex_lock(&aheadMutex);
	aheadJobLoad = load;
	aheadJobKeys = k;
	aheadJobDone = false;
	aheadJobFrames = frames;
	pthread_cond_broadcast(&aheadCond);
	pthread_mutex_unlock(&aheadMutex);
	aheadBeginKeys = k;
	aheadPending = true;
}

/* 本体の 1 フレームのあとに呼ぶ */
static void aheadUpdate(void) {
	if (!aheadCore) {
		return;
	}
	if (aheadPending) {
		/* 同時に動かした分が終わるのを待つ */
		pthread_mutex_lock(&aheadMutex);
		while (!aheadJobDone) pthread_cond_wait(&aheadCond, &aheadMutex);
		pthread_mutex_unlock(&aheadMutex);
		aheadPending = false;
		aheadKeys = aheadBeginKeys;
		aheadValid = true;
		/* フレームの途中でボタンが変わっていたら、次は計算し直す */
		if (lastKeysSeen != aheadBeginKeys) aheadValid = false;
		return;
	}
	unsigned k = lastKeysSeen;
	int64_t t0 = nowNs();
	if (!aheadValid || k != aheadKeys) {
		size_t size = core->stateSize(core);
		if (size != aheadStateSize) {
			free(aheadState);
			aheadState = malloc(size);
			aheadStateSize = aheadState ? size : 0;
		}
		if (!aheadState || !core->saveState(core, aheadState) || !aheadCore->loadState(aheadCore, aheadState)) {
			aheadValid = false;
			return;
		}
		for (int i = 0; i < aheadFrames; ++i) {
			if (i < aheadFrames - 1) skipNextFrameDraw(aheadCore); /* 見せるのは最後の 1 枚だけ */
			aheadCore->setKeys(aheadCore, k);
			aheadCore->runFrame(aheadCore);
		}
		aheadKeys = k;
		aheadValid = true;
	} else {
		aheadCore->setKeys(aheadCore, k);
		aheadCore->runFrame(aheadCore);
	}
	aheadDropAudio();
	aheadMeasure(nowNs() - t0);
}

/* ======================================================================
 * ゲームの読み込み時の追加の設定（loadGame から呼ぶ）
 * ====================================================================== */
struct ExtraConfig {
	bool vbaBugCompat;
	bool mirroring;
	uint32_t idleLoop;
	bool printer;
	char dolphin[64];
	int aheadFrames; /* 2 本目のランアヘッド */
	int gain;
	int videoSync;   /* 0 = 音に合わせる、1〜4 = 画面の切り替わり N 回ごとに 1 フレーム */
	int frameDelayMs;
	bool bfi;
	bool frontBuffer;
	bool swappy;
};
static struct ExtraConfig extra;

static void extraParse(const char* k, const char* v) {
	if (!strcmp(k, "vbaBugCompat")) extra.vbaBugCompat = atoi(v) != 0;
	else if (!strcmp(k, "mirroring")) extra.mirroring = atoi(v) != 0;
	else if (!strcmp(k, "idleLoop")) extra.idleLoop = (uint32_t) strtoul(v, NULL, 16);
	else if (!strcmp(k, "printer")) extra.printer = atoi(v) != 0;
	else if (!strcmp(k, "dolphin")) snprintf(extra.dolphin, sizeof(extra.dolphin), "%s", v);
	else if (!strcmp(k, "aheadFrames")) extra.aheadFrames = atoi(v);
	else if (!strcmp(k, "gain")) extra.gain = atoi(v);
	else if (!strcmp(k, "videoSync")) extra.videoSync = atoi(v);
	else if (!strcmp(k, "frameDelay")) extra.frameDelayMs = atoi(v);
	else if (!strcmp(k, "bfi")) extra.bfi = atoi(v) != 0;
	else if (!strcmp(k, "frontBuffer")) extra.frontBuffer = atoi(v) != 0;
	else if (!strcmp(k, "swappy")) extra.swappy = atoi(v) != 0;
}

static void extraReset(void) {
	memset(&extra, 0, sizeof(extra));
	extra.gain = 100;
}

/* GBA の上書き（applyUserOverrides のあとに呼ぶ） */
static void extraApplyOverrides(void) {
	if (core->platform(core) != mPLATFORM_GBA) {
		return;
	}
	struct GBA* gba = core->board;
	if (extra.vbaBugCompat) {
		gba->vbaBugCompat = true;
	}
#ifndef MGBA_DEV
	if (extra.mirroring) {
		gba->memory.mirroring = true;
	}
#endif
	if (extra.idleLoop) {
		gba->idleLoop = extra.idleLoop;
		gba->idleOptimization = IDLE_LOOP_REMOVE;
	}
}

static void extraAfterLoad(const char* romPath, char** patches, int patchCount) {
	/* 音の診断（android.audioDiag）の有効化は、共通設定「音の診断を記録する」から GameConfig が
	 *   読み込み時に送り、設定画面から戻ったときは setAudioDiag で即時反映する。
	 *   v1.16.12〜v1.16.13 のフラグファイル方式（記録フォルダに audio_diag を手で作る）は廃止した
	 *   （Android/data にファイルを作れない端末があったため） */
	{
		int g = extra.gain < 0 ? 0 : extra.gain > 400 ? 400 : extra.gain;
		raSetGain((float) g / 100.f); /* 音量（RetroArch の volume gain と同じ掛け算） */
	}
	/* 集約の基準は audioDiagUpdate が読むカウンタ（raDiagDevUnderruns）に
	 * 合わせる。読む側と揃えておく。前のゲームでためた未発信分もここで捨てる */
	lastUnderruns = raDiagDevUnderruns();
	urPending = 0;
	urFirstNs = 0;
	urLastNs = 0;
	for (int i = 0; i < 5; ++i) atomic_store(&underrunCause[i], 0);
	ucLastClear = atomic_load(&clearCount);
	if (extra.printer) {
		printerAttach();
	}
	if (extra.dolphin[0] && core->platform(core) == mPLATFORM_GBA) {
		dolphinStart(extra.dolphin);
	}
	if (extra.aheadFrames > 0 && !rbActive && !netActive && !linkActive) {
		/* 通信中は 2 本目のコアを作らない（自分の入力だけで先読みした絵が表示され、相手とずれるため。
		 * 呼び出し側は rbActive を見ていないため、ここでも 3 種全てを確認する） */
		int n = extra.aheadFrames > 4 ? 4 : extra.aheadFrames;
		if (aheadStart(romPath, patches, patchCount, n)) {
			runAhead = 0; /* 本体を戻すランアヘッドは使わない */
		}
	}
}

static void extraUnload(void) {
	printerDetach();
	dolphinStop();
	aheadStop();
	atomic_store(&movieMode, 0);
	memset(mgbaAndroidSgbKeys, 0, sizeof(mgbaAndroidSgbKeys));
}

/* 遊んでいる途中でランアヘッドを変える（端末が熱いときに軽くするなど） */
JNIEXPORT void JNICALL JNI_FN(setRunAhead)(JNIEnv* env, jclass clazz, jint frames) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (aheadCore) {
		/* 通信中は書き換えない（本体方式の分岐と同じ作法。2 本目方式は rbActive も見る） */
		if (!rbActive && !netActive && !linkActive) {
			aheadFrames = frames < 1 ? 1 : frames > 4 ? 4 : frames;
			aheadValid = false;
		}
	} else if (!linkActive && !netActive) {
		runAhead = frames < 0 ? 0 : frames > 2 ? 2 : frames;
	}
	pthread_mutex_unlock(&coreLock);
}

/* 入力から表示まで（ms × 10）。統計の表示用 */
JNIEXPORT jint JNICALL JNI_FN(getInputLatency)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&statInputMs10);
}
