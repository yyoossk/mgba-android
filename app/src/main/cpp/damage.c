/*
 * mGBA for Android - 変わった所だけを画面の合成に知らせる（第28弾）
 *   OpenGL：EGL_KHR_swap_buffers_with_damage（eglSwapBuffersWithDamageKHR）
 *   Vulkan：VK_KHR_incremental_present（VkPresentRegionsKHR）
 *   絵は毎回ぜんぶ描くが、画面の合成（SurfaceFlinger・HWC）が変わった行だけを扱えるので、
 *   合成の手間と電力が減り、画面に出るまでが少し早くなる端末がある。
 *   前に出した絵と行ごとに比べる（行の要約の値）。設定や画面の大きさが変わったら全体を知らせる。
 */
#ifndef DAMAGE_C_INCLUDED
#define DAMAGE_C_INCLUDED

static bool damageWanted = true;          /* 設定：変わった所だけ知らせる */
struct DamageState {
	uint64_t rowHash[MAX_H];
	bool valid;
	unsigned prevY0, prevY1;   /* 前回の変わった行（前の絵と混ぜる効果のため、今回とまとめる） */
	uint64_t key;              /* 絵の出し方の設定（変わったら全体） */
	int fullLeft;              /* この回数は全体を知らせる */
};
static atomic_int damageRowsAvg = 0; /* 知らせた行の数（ならした値。統計用） */

static uint64_t damageRow(const color_t* p, unsigned w) {
	uint64_t h = 1469598103934665603ULL;
	const uint32_t* q = (const uint32_t*) p;
	for (unsigned x = 0; x < w; ++x) {
		h ^= q[x];
		h *= 1099511628211ULL;
	}
	return h;
}

/* 今の絵で変わった行の範囲（前回とまとめた範囲）。全体なら y0 = 0・y1 = h。変わっていなければ false */
static bool damageCompute(struct DamageState* d, const color_t* src, unsigned w, unsigned h, uint64_t key, unsigned* y0, unsigned* y1) {
	if (h > MAX_H) h = MAX_H;
	unsigned first = h, last = 0;
	for (unsigned y = 0; y < h; ++y) {
		uint64_t v = damageRow(src + (size_t) y * MAX_W, w);
		if (!d->valid || v != d->rowHash[y]) {
			d->rowHash[y] = v;
			if (y < first) first = y;
			last = y + 1;
		}
	}
	if (!d->valid || key != d->key) {
		d->fullLeft = 2;
		d->key = key;
	}
	d->valid = true;
	bool any = first < last;
	unsigned a = first, b = last;
	/* 前回の範囲もまとめる（前の絵と混ぜる効果・液晶の残像のため） */
	if (d->prevY0 < d->prevY1) {
		if (!any) {
			a = d->prevY0;
			b = d->prevY1;
		} else {
			if (d->prevY0 < a) a = d->prevY0;
			if (d->prevY1 > b) b = d->prevY1;
		}
	}
	d->prevY0 = any ? first : 0;
	d->prevY1 = any ? last : 0;
	if (d->fullLeft > 0) {
		--d->fullLeft;
		a = 0;
		b = h;
	}
	if (a >= b) return false;
	/* 周りの点を使う画面効果のため、上下に 2 行広げる */
	a = a >= 2 ? a - 2 : 0;
	b = b + 2 > h ? h : b + 2;
	*y0 = a;
	*y1 = b;
	int avg = atomic_load(&damageRowsAvg);
	atomic_store(&damageRowsAvg, (avg * 15 + (int) (b - a)) / 16);
	return true;
}

static void damageReset(struct DamageState* d) {
	d->valid = false;
	d->prevY0 = d->prevY1 = 0;
}

/* 絵の行の範囲 → 画面の行の範囲（上から数える） */
static void damageToScreen(unsigned y0, unsigned y1, unsigned h, int sh, int* top, int* bottom) {
	*top = (int) ((int64_t) y0 * sh / (int) h);
	*bottom = (int) (((int64_t) y1 * sh + h - 1) / (int) h);
	if (*bottom > sh) *bottom = sh;
}

#endif
