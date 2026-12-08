/*
 * mGBA for Android - 音が途切れたときの前後を記録する（第28弾）
 *   音が途切れたら、その前後 2 秒の「実際に出した音」と、フレームごとの計算時間・音のたまりを
 *   reports フォルダーに書き出す（WAV と TXT）。原因を調べるのに使う（設定で入れたときだけ）。
 *   30 秒に 1 回まで・最新の 10 組だけ残す。
 *   mgba_jni.c から #include される（最後のほう）。
 */
#ifndef UDDUMP_C_INCLUDED
#define UDDUMP_C_INCLUDED

#include <dirent.h>

#define UD_FRAMES (48000 * 10)  /* 10 秒（48kHz のとき。v1.14.3：手で記録して送れるように長く） */
#define UD_STAT 240             /* 4 秒分のフレーム */
static atomic_uint udAudioPos = 0;       /* 次に書く場所（フレーム） */
struct UdStat { int64_t t; int32_t workUs, fill, sync, xrun; };
static struct UdStat udStat[UD_STAT];
static unsigned udStatPos = 0;
static unsigned udLastUnder = 0;
static int64_t udDumpAt = 0, udLastDump = 0;
static atomic_int udDumps = 0;

/* 音声出力のスレッドから：出した音を覚える */
static void udCapture(const int16_t* out, unsigned n) {
	int16_t* a = udAudio;
	if (!a) return; /* v1.14.3：いつも覚えておく（「音を記録して送る」で使う）。自動で書き出すのは設定を入れたときだけ */
	unsigned pos = atomic_load(&udAudioPos);
	for (unsigned i = 0; i < n; ++i) {
		unsigned p = (pos + i) % UD_FRAMES;
		a[p * 2] = out[i * 2];
		a[p * 2 + 1] = out[i * 2 + 1];
	}
	atomic_store(&udAudioPos, (pos + n) % UD_FRAMES);
}

struct UdJob {
	int16_t* audio;
	struct UdStat stat[UD_STAT];
	unsigned rate;
	char base[600];
	char info[512];
};

static void udPut32(FILE* f, uint32_t v) { uint8_t b[4] = { (uint8_t) v, (uint8_t) (v >> 8), (uint8_t) (v >> 16), (uint8_t) (v >> 24) }; fwrite(b, 1, 4, f); }
static void udPut16(FILE* f, uint16_t v) { uint8_t b[2] = { (uint8_t) v, (uint8_t) (v >> 8) }; fwrite(b, 1, 2, f); }

/* 古いものを消して、最新の 10 組だけ残す */
static void udPrune(void) {
	DIR* d = opendir(udDir);
	if (!d) return;
	char names[64][64];
	int n = 0;
	struct dirent* e;
	while ((e = readdir(d)) && n < 64) {
		if (!strncmp(e->d_name, "underrun_", 9) && strstr(e->d_name, ".wav")) snprintf(names[n++], 64, "%s", e->d_name);
	}
	closedir(d);
	/* 名前は時刻順なので、並べて古いほうから消す */
	for (int i = 0; i < n; ++i)
		for (int j = i + 1; j < n; ++j)
			if (strcmp(names[i], names[j]) > 0) { char t[64]; memcpy(t, names[i], 64); memcpy(names[i], names[j], 64); memcpy(names[j], t, 64); }
	for (int i = 0; i + 10 < n; ++i) {
		char p[700];
		snprintf(p, sizeof(p), "%s/%s", udDir, names[i]);
		unlink(p);
		size_t l = strlen(p);
		if (l > 4) {
			memcpy(p + l - 4, ".txt", 5);
			unlink(p);
		}
	}
}

static void* udWrite(void* arg) {
	struct UdJob* j = arg;
	char path[640];
	snprintf(path, sizeof(path), "%s.wav", j->base);
	FILE* f = fopen(path, "wb");
	if (f) {
		uint32_t bytes = UD_FRAMES * 4;
		fwrite("RIFF", 1, 4, f); udPut32(f, 36 + bytes); fwrite("WAVEfmt ", 1, 8, f);
		udPut32(f, 16); udPut16(f, 1); udPut16(f, 2); udPut32(f, j->rate); udPut32(f, j->rate * 4); udPut16(f, 4); udPut16(f, 16);
		fwrite("data", 1, 4, f); udPut32(f, bytes);
		for (unsigned i = 0; i < UD_FRAMES * 2; ++i) udPut16(f, (uint16_t) j->audio[i]);
		fclose(f);
	}
	snprintf(path, sizeof(path), "%s.txt", j->base);
	f = fopen(path, "w");
	if (f) {
		fprintf(f, "%s\n", j->info);
		fprintf(f, "# 時刻(ms・最後を 0) 計算(µs) 音のたまり(フレーム) 目標 出力の途切れ\n");
		int64_t last = 0;
		for (unsigned i = 0; i < UD_STAT; ++i) if (j->stat[i].t > last) last = j->stat[i].t;
		for (unsigned i = 0; i < UD_STAT; ++i) {
			const struct UdStat* s = &j->stat[i];
			if (!s->t) continue;
			fprintf(f, "%.1f %d %d %d %d\n", (double) (s->t - last) / 1e6, s->workUs, s->fill, s->sync, s->xrun);
		}
		fclose(f);
	}
	udPrune();
	free(j->audio);
	free(j);
	return NULL;
}

/* 1 フレームごと（エミュレーションのスレッド） */
static void udFrame(int64_t workNs) {
	if (!udAudio) {
		udAudio = calloc(UD_FRAMES * 2, sizeof(int16_t));
		if (!udAudio) return;
	}
	if (!atomic_load(&udWanted) || !udDir[0]) return;
	int64_t now = nowNs();
	struct UdStat* s = &udStat[udStatPos++ % UD_STAT];
	s->t = now;
	s->workUs = (int32_t) (workNs / 1000);
	s->fill = (int32_t) ringAvail();
	s->sync = audioSyncFrames;
	s->xrun = (int32_t) atomic_load(&audioXrunTotal);
	unsigned u = atomic_load(&underruns);
	if (u != udLastUnder) {
		udLastUnder = u;
		if (!udDumpAt && now - udLastDump > 30000000000LL) udDumpAt = now + 1000000000LL; /* 1 秒あと（前後が入るように） */
	}
	if (udDumpAt && now >= udDumpAt) {
		udDumpAt = 0;
		udLastDump = now;
		struct UdJob* j = calloc(1, sizeof(*j));
		if (!j) return;
		j->audio = malloc(UD_FRAMES * 4);
		if (!j->audio) {
			free(j);
			return;
		}
		/* 古い順に並べ直して写す */
		unsigned pos = atomic_load(&udAudioPos);
		for (unsigned i = 0; i < UD_FRAMES; ++i) {
			unsigned p = (pos + i) % UD_FRAMES;
			j->audio[i * 2] = udAudio[p * 2];
			j->audio[i * 2 + 1] = udAudio[p * 2 + 1];
		}
		for (unsigned i = 0; i < UD_STAT; ++i) j->stat[i] = udStat[(udStatPos + i) % UD_STAT];
		j->rate = (unsigned) SAMPLE_RATE;
		time_t tt = time(NULL);
		struct tm tmv;
		localtime_r(&tt, &tmv);
		snprintf(j->base, sizeof(j->base), "%s/underrun_%04d%02d%02d_%02d%02d%02d", udDir, tmv.tm_year + 1900, tmv.tm_mon + 1, tmv.tm_mday, tmv.tm_hour, tmv.tm_min, tmv.tm_sec);
		snprintf(j->info, sizeof(j->info), "途切れた回数 %u・出力の途切れ %u・目標のたまり %d フレーム・%d Hz", u, (unsigned) atomic_load(&audioXrunTotal), audioSyncFrames, (int) SAMPLE_RATE);
		mkdir(udDir, 0755);
		pthread_t t;
		if (pthread_create(&t, NULL, udWrite, j) == 0) {
			pthread_detach(t);
			atomic_fetch_add(&udDumps, 1);
		} else {
			free(j->audio);
			free(j);
		}
	}
}

/* v1.14.3：今までの 10 秒の「実際に出した音」を WAV に書く（ゲームのメニュー「音を記録して送る」） */
static bool udDumpNow(const char* path) {
	int16_t* a = udAudio;
	if (!a) return false;
	FILE* f = fopen(path, "wb");
	if (!f) return false;
	unsigned pos = atomic_load(&udAudioPos);
	uint32_t bytes = UD_FRAMES * 4;
	fwrite("RIFF", 1, 4, f); udPut32(f, 36 + bytes); fwrite("WAVEfmt ", 1, 8, f);
	udPut32(f, 16); udPut16(f, 1); udPut16(f, 2); udPut32(f, (uint32_t) SAMPLE_RATE); udPut32(f, (uint32_t) SAMPLE_RATE * 4); udPut16(f, 4); udPut16(f, 16);
	fwrite("data", 1, 4, f); udPut32(f, bytes);
	for (unsigned i = 0; i < UD_FRAMES; ++i) {
		unsigned p = (pos + i) % UD_FRAMES;
		udPut16(f, (uint16_t) a[p * 2]);
		udPut16(f, (uint16_t) a[p * 2 + 1]);
	}
	fclose(f);
	return true;
}

#endif
