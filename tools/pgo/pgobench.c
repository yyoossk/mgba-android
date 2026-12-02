/* PGO 用：ROM をそのまま N フレーム動かして時間を測る */
#include <mgba/core/core.h>
#include <mgba/core/config.h>

#include <mgba/core/blip_buf.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
int main(int argc, char** argv) {
	int frames = atoi(argv[1]);
	double total = 0;
	for (int a = 2; a < argc; ++a) {
		struct mCore* c = mCoreFind(argv[a]);
		if (!c) continue;
		c->init(c);
		mCoreInitConfig(c, NULL);
		mCoreLoadConfig(c);
		void* buf = calloc(256 * 256, 4);
		c->setVideoBuffer(c, buf, 256);
		c->setAudioBufferSize(c, 2048);
		mCoreLoadFile(c, argv[a]);
		c->reset(c);
		double t0 = now();
		for (int i = 0; i < frames; ++i) {
			c->setKeys(c, (i / 13) % 5 == 0 ? 1 << ((i / 13) % 8) : 0);
			c->runFrame(c);
			/* 音を捨てる（本物と同じく毎フレーム読み出す） */
			int16_t tmp[4096];
			for (int ch = 0; ch < 2; ++ch) {
				struct blip_t* b = c->getAudioChannel(c, ch);
				while (blip_samples_avail(b) > 0) blip_read_samples(b, tmp, 2048, 0);
			}
		}
		double dt = now() - t0;
		total += dt;
		printf("%-20s %6.0f fps\n", argv[a], frames / dt);
		c->deinit(c);
		free(buf);
	}
	printf("合計 %.3f 秒\n", total);
	return 0;
}
