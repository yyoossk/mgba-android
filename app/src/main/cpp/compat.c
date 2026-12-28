/*
 * mGBA for Android - 互換性まわり（第12弾）。mgba_jni.c の最後で #include する
 *   ・ステートを読み込む前の状態を覚えておき、取り消せるようにする
 *   ・ステートのファイルを調べる（別のゲーム・新しい版の mGBA で作られたものか）
 *   ・電源を入れたままカートリッジを差し替える
 */

#ifndef COMPAT_C_INCLUDED
#define COMPAT_C_INCLUDED

#include <mgba/core/serialize.h>
#include <mgba/internal/gba/serialize.h>
#include <mgba/internal/gb/serialize.h>
#include <mgba/internal/gba/overrides.h>
#include <mgba-util/memory.h>

/* ---------- 読み込みの取り消し ---------- */
static void* undoState = NULL;
static size_t undoSize = 0;
static bool undoValid = false;

/* ステートを読み込む直前に呼ぶ（coreLock を持っていること） */
static void undoRemember(void) {
	if (!core) {
		return;
	}
	size_t size = core->stateSize(core);
	if (size != undoSize) {
		free(undoState);
		undoState = malloc(size);
		undoSize = undoState ? size : 0;
	}
	undoValid = undoState && core->saveState(core, undoState);
}

static void undoForget(void) {
	free(undoState);
	undoState = NULL;
	undoSize = 0;
	undoValid = false;
}

JNIEXPORT jboolean JNICALL JNI_FN(undoLoadState)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	bool ok = false;
	if (core && undoValid && undoSize == core->stateSize(core) && !(rbActive && rbSynced) && !netActive && !linkActive && !raHardcoreBlocks() && atomic_load(&movieMode) == 0) { /* loadState と同じ歯止め（通信セッション中・実績のハードコア・ムービーの記録／再生中は取り消さない。自分のコアだけ飛んで、相手やキーの列の前提とずれるため。同期前の窓では従来どおり取り消せる） */
		/* 取り消したあとでもう一度取り消せるよう、今の状態と入れ替える */
		void* now = malloc(undoSize);
		bool haveNow = now && core->saveState(core, now);
		ok = core->loadState(core, undoState);
		if (ok && haveNow) {
			memcpy(undoState, now, undoSize);
		}
		free(now);
		rewindContextReset(); /* 取り消し前の時点には巻き戻さない（文脈を作り直して空にする） */
		aheadValid = false;
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	return ok;
}

JNIEXPORT jboolean JNICALL JNI_FN(canUndoLoadState)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return undoValid;
}

/* ---------- ステートのファイルを調べる ----------
 * 戻り値：0 = 読める、1 = 別のゲームのもの、2 = 新しい版の mGBA で作られた（読めない）、
 *         3 = 古い版（たぶん読める）、4 = ステートのファイルではない、5 = GB / GBA が違う、
 *         6 = 同じゲームの別の版（パッチ・改造の違い） */
JNIEXPORT jint JNICALL JNI_FN(checkState)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	int result = 4;
	pthread_mutex_lock(&coreLock);
	struct VFile* vf = path ? VFileOpen(path, O_RDONLY) : NULL;
	if (core && vf) {
		struct mStateExtdata ext;
		mStateExtdataInit(&ext);
		void* state = mCoreExtractState(core, vf, &ext);
		if (state) {
			uint32_t magic;
			LOAD_32LE(magic, 0, state);
			if (core->platform(core) == mPLATFORM_GBA) {
				struct GBASerializedState* st = state;
				struct GBA* gba = core->board;
				uint32_t want = GBASavestateMagic + GBASavestateVersion;
				uint32_t crc;
				LOAD_32LE(crc, 0, &st->romCrc32);
				if ((magic & 0xFF000000) != GBASavestateMagic) {
					result = (magic & 0xFFF00000) == 0x00400000 ? 5 : 4;
				} else if (magic > want) {
					result = 2;
				} else if (crc != gba->romCrc32) {
					/* 名前が同じなら、同じゲームの別の版（パッチの違いなど） */
					result = gba->memory.rom && !memcmp(st->title, &((const char*) gba->memory.rom)[0xA0], sizeof(st->title)) ? 6 : 1;
				} else {
					result = magic < want ? 3 : 0;
				}
			} else {
				struct GBSerializedState* st = state;
				struct GB* gb = core->board;
				uint32_t want = GBSavestateMagic + GBSavestateVersion;
				uint32_t crc;
				LOAD_32LE(crc, 0, &st->romCrc32);
				if ((magic & 0xFFF00000) != GBSavestateMagic) {
					result = (magic & 0xFF000000) == 0x01000000 ? 5 : 4;
				} else if (magic > want) {
					result = 2;
				} else if (crc != gb->romCrc32) {
					char title[16] = { 0 };
					if (gb->memory.rom && gb->memory.romSize >= 0x150) memcpy(title, &gb->memory.rom[0x134], sizeof(title));
					result = gb->memory.rom && !memcmp(st->title, title, sizeof(title)) ? 6 : 1;
				} else {
					result = magic < want ? 3 : 0;
				}
			}
			mappedMemoryFree(state, core->stateSize(core));
		}
		mStateExtdataDeinit(&ext);
	}
	if (vf) {
		vf->close(vf);
	}
	pthread_mutex_unlock(&coreLock);
	free(path);
	return result;
}

/* 今のゲームの CRC32（パッチを当てたあと）。ステートに版を書き添えるのに使う */
JNIEXPORT jint JNICALL JNI_FN(getRomCrc)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	jint crc = 0;
	pthread_mutex_lock(&coreLock);
	if (core) {
		crc = (jint) (core->platform(core) == mPLATFORM_GBA ? ((struct GBA*) core->board)->romCrc32 : ((struct GB*) core->board)->romCrc32);
	}
	pthread_mutex_unlock(&coreLock);
	return crc;
}

/* ---------- カートリッジの差し替え ----------
 * 電源を入れたまま ROM と電池セーブを入れ替える（リセットしない）。
 * 本物と同じく、差し替えたあとの動きはゲームしだい（止まることもある） */
JNIEXPORT jboolean JNICALL JNI_FN(swapCartridge)(JNIEnv* env, jclass clazz, jstring jRom, jstring jSave) {
	(void) clazz;
	char* romPath = dupString(env, jRom);
	char* savePath = dupString(env, jSave);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && romPath && !linkActive && !netActive && !rbActive && atomic_load(&movieMode) == 0) { /* loadState 等と同じ歯止め（通信セッション中は差し替えない。自分のコアだけ別のゲーム・別のセーブになり、セッション側の前提とずれるため。ムービーの記録／再生中も差し替えない。ムービーの状態とキーの列は前のゲームのまま残り、記録が黙って壊れる・再生が脱線するため） */
		struct VFile* rom = VFileOpen(romPath, O_RDONLY);
		if (rom && mCoreIsCompatible(rom) == core->platform(core)) {
			if (core->loadROM(core, rom)) {
				if (savePath && savePath[0]) {
					struct VFile* save = VFileOpen(savePath, O_CREAT | O_RDWR);
					if (save) {
						core->loadSave(core, save);
					}
				}
				if (core->platform(core) == mPLATFORM_GBA) {
					/* 新しいゲームの周辺機器（時計など）を合わせる */
					GBAOverrideApplyDefaults(core->board, NULL);
				}
				rewindContextReset(); /* 前のゲームの状態・差分は残さない（文脈を作り直して空にする） */
				aheadStop(); /* 2 つ目の mGBA（先読み）は前のゲームのままなので止める */
				aheadValid = false;
				undoValid = false;
				raStop(); /* RetroAchievements：前のゲームの実績セットを今のゲームのメモリで判定し続けないよう、いったん終わらせる */
				raStart(); /* 新しい ROM のハッシュから実績を読み直す（通常の読み込み経路と同じ作法。raWanted でなければ何もしない） */
				ok = true;
				LOGI("カートリッジを差し替えました: %s", romPath);
			} else {
				LOGE("差し替える ROM を読み込めませんでした");
			}
		} else {
			if (rom) {
				rom->close(rom);
			}
			LOGE("差し替える ROM は同じ機種（GBA どうし / GB・GBC どうし）にしてください");
		}
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	free(romPath);
	free(savePath);
	return ok;
}

/* ---------- GameShark・アクションリプレイのセーブ（第21弾） ----------
 * ゲームの ROM を別に読み込み（遊んでいるゲームとは別）、mGBA の読み込み機能で電池セーブにして書き出す */
#include <mgba/internal/gba/sharkport.h>

static int compat2GuessSaveType(int size) {
	/* 中身の前に小さな見出しが付いていることがあるので、少し余裕を見る */
	if (size <= 512 + 64) return SAVEDATA_EEPROM512;
	if (size <= 8192 + 64) return SAVEDATA_EEPROM;
	if (size <= 32768 + 64) return SAVEDATA_SRAM;
	if (size <= 65536 + 64) return SAVEDATA_FLASH512;
	return SAVEDATA_FLASH1M;
}

JNIEXPORT jboolean JNICALL JNI_FN(convertSharkSave)(JNIEnv* env, jclass clazz, jstring jRom, jstring jIn, jstring jOut) {
	(void) clazz;
	char* romPath = dupString(env, jRom);
	char* inPath = dupString(env, jIn);
	char* outPath = dupString(env, jOut);
	bool ok = false;
	struct mCore* c = NULL;
	struct VFile* rom = romPath ? VFileOpen(romPath, O_RDONLY) : NULL;
	struct VFile* in = inPath ? VFileOpen(inPath, O_RDONLY) : NULL;
	if (rom && in) {
		c = mCoreFindVF(rom);
		if (c && c->platform(c) == mPLATFORM_GBA && c->init(c)) {
			mCoreInitConfig(c, NULL);
			if (c->loadROM(c, rom)) {
				rom = NULL; /* コアが閉じる */
				c->loadSave(c, VFileMemChunk(NULL, 0));
				c->reset(c);
				struct GBA* gba = c->board;
				bool shark = GBASavedataSharkPortPayloadSize(in) > 0;
				in->seek(in, 0, SEEK_SET);
				int psize = shark ? GBASavedataSharkPortPayloadSize(in) : GBASavedataGSVPayloadSize(in);
				in->seek(in, 0, SEEK_SET);
				if (psize > 0 && (gba->memory.savedata.type == SAVEDATA_AUTODETECT || gba->memory.savedata.type == SAVEDATA_FORCE_NONE)) {
					GBASavedataForceType(&gba->memory.savedata, compat2GuessSaveType(psize));
				}
				ok = shark ? GBASavedataImportSharkPort(gba, in, false) : GBASavedataImportGSV(gba, in, false);
				if (ok) {
					void* data = NULL;
					size_t size = c->savedataClone(c, &data);
					FILE* f = size ? fopen(outPath, "wb") : NULL;
					ok = f && fwrite(data, 1, size, f) == size;
					if (f) fclose(f);
					free(data);
				}
				c->unloadROM(c);
			}
			mCoreConfigDeinit(&c->config);
			c->deinit(c);
		} else if (c) {
			c->deinit(c);
		}
	}
	if (rom) rom->close(rom);
	if (in) in->close(in);
	free(romPath);
	free(inPath);
	free(outPath);
	return ok;
}

#endif
