/*
 * OpenGL のとき：ゲームの絵を AHardwareBuffer（CPU と GPU が同じメモリーを使える入れ物）に直接書いて、
 * そのまま GPU に読ませる（glTexSubImage2D のコピーと、ドライバーの中での待ちがなくなる）。
 * 使えない端末では、今までどおり glTexSubImage2D で送る。
 *
 * mgba_jni.c から #include される（GL の部分の中）。
 */
#ifndef AHB_C_INCLUDED
#define AHB_C_INCLUDED

#if defined(__ANDROID__) && __ANDROID_API__ >= 26
#include <android/hardware_buffer.h>

typedef void* (*PfnGetNativeClientBuffer)(const struct AHardwareBuffer*);
typedef void* (*PfnCreateImage)(EGLDisplay, EGLContext, EGLenum, void*, const EGLint*);
typedef EGLBoolean (*PfnDestroyImage)(EGLDisplay, void*);
typedef void (*PfnImageTargetTexture)(GLenum, void*);
typedef void* (*PfnCreateSync)(EGLDisplay, EGLenum, const EGLint*);
typedef EGLint (*PfnClientWaitSync)(EGLDisplay, void*, EGLint, uint64_t);
typedef EGLBoolean (*PfnDestroySync)(EGLDisplay, void*);

static bool ahbWanted = true;     /* 設定 */
static bool ahbOn = false;
static AHardwareBuffer* ahbBuf[2];
static void* ahbImage[2];
static void* ahbFence[2];         /* その絵を GPU が読み終わったか */
static uint32_t ahbStride[2];
static PfnDestroyImage ahbDestroyImage;
static PfnCreateSync ahbCreateSync;
static PfnClientWaitSync ahbWaitSync;
static PfnDestroySync ahbDestroySync;

static void ahbRelease(void) {
	for (int i = 0; i < 2; ++i) {
		if (ahbFence[i] && ahbDestroySync) ahbDestroySync(eglDpy, ahbFence[i]);
		ahbFence[i] = NULL;
		if (ahbImage[i] && ahbDestroyImage) ahbDestroyImage(eglDpy, ahbImage[i]);
		ahbImage[i] = NULL;
		if (ahbBuf[i]) AHardwareBuffer_release(ahbBuf[i]);
		ahbBuf[i] = NULL;
	}
	ahbOn = false;
}

/* glTex[0・1] を AHardwareBuffer につなぐ（glCreateObjects のあと） */
static void ahbSetup(void) {
	ahbRelease();
	if (!ahbWanted) return;
	const char* eext = eglQueryString(eglDpy, EGL_EXTENSIONS);
	const char* gext = (const char*) glGetString(GL_EXTENSIONS);
	if (!eext || !gext || !strstr(eext, "EGL_ANDROID_get_native_client_buffer") || !strstr(eext, "EGL_ANDROID_image_native_buffer") ||
	    !strstr(eext, "EGL_KHR_fence_sync") || !strstr(gext, "GL_OES_EGL_image")) {
		return;
	}
	PfnGetNativeClientBuffer getBuf = (PfnGetNativeClientBuffer) eglGetProcAddress("eglGetNativeClientBufferANDROID");
	PfnCreateImage createImage = (PfnCreateImage) eglGetProcAddress("eglCreateImageKHR");
	PfnImageTargetTexture target = (PfnImageTargetTexture) eglGetProcAddress("glEGLImageTargetTexture2DOES");
	ahbDestroyImage = (PfnDestroyImage) eglGetProcAddress("eglDestroyImageKHR");
	ahbCreateSync = (PfnCreateSync) eglGetProcAddress("eglCreateSyncKHR");
	ahbWaitSync = (PfnClientWaitSync) eglGetProcAddress("eglClientWaitSyncKHR");
	ahbDestroySync = (PfnDestroySync) eglGetProcAddress("eglDestroySyncKHR");
	if (!getBuf || !createImage || !target || !ahbDestroyImage || !ahbCreateSync || !ahbWaitSync || !ahbDestroySync) return;
	for (int i = 0; i < 2; ++i) {
		AHardwareBuffer_Desc d = {
			.width = TEX_W, .height = TEX_H, .layers = 1,
			.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
			.usage = AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN | AHARDWAREBUFFER_USAGE_CPU_READ_RARELY | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE,
		};
		if (AHardwareBuffer_allocate(&d, &ahbBuf[i]) != 0) goto fail;
		AHardwareBuffer_Desc got;
		AHardwareBuffer_describe(ahbBuf[i], &got);
		ahbStride[i] = got.stride;
		void* p = NULL;
		if (AHardwareBuffer_lock(ahbBuf[i], AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &p) == 0 && p) {
			memset(p, 0, (size_t) got.stride * 4 * TEX_H);
			AHardwareBuffer_unlock(ahbBuf[i], NULL);
		}
		const EGLint attrs[] = { 0x30D2 /* EGL_IMAGE_PRESERVED_KHR */, EGL_TRUE, EGL_NONE };
		ahbImage[i] = createImage(eglDpy, EGL_NO_CONTEXT, 0x3140 /* EGL_NATIVE_BUFFER_ANDROID */, getBuf(ahbBuf[i]), attrs);
		if (!ahbImage[i]) goto fail;
		glBindTexture(GL_TEXTURE_2D, glTex[i]);
		target(GL_TEXTURE_2D, ahbImage[i]);
		if (glGetError() != GL_NO_ERROR) goto fail;
	}
	ahbOn = true;
	LOGI("絵を AHardwareBuffer で GPU に渡します（コピーなし）");
	return;
fail:
	LOGI("AHardwareBuffer を使えないので、ふつうに送ります");
	ahbRelease();
	/* テクスチャを元に戻す */
	for (int i = 0; i < 2; ++i) {
		glBindTexture(GL_TEXTURE_2D, glTex[i]);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, TEX_W, TEX_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
	}
}

/* tex 番の絵の y0〜y1 行を書く。できなければ false（glTexSubImage2D で送る） */
static bool ahbUpload(int tex, const color_t* src, unsigned w, unsigned y0, unsigned y1) {
	if (!ahbOn) return false;
	if (ahbFence[tex]) {
		/* 前にこの絵を読んだ描画が終わるまで待つ（書いている途中を見せない） */
		ahbWaitSync(eglDpy, ahbFence[tex], 0x0001 /* EGL_SYNC_FLUSH_COMMANDS_BIT_KHR */, 50000000ULL);
		ahbDestroySync(eglDpy, ahbFence[tex]);
		ahbFence[tex] = NULL;
	}
	void* p = NULL;
	if (AHardwareBuffer_lock(ahbBuf[tex], AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &p) != 0 || !p) return false;
	uint8_t* dst = p;
	for (unsigned y = y0; y < y1; ++y) {
		memcpy(dst + (size_t) y * ahbStride[tex] * 4, src + (size_t) y * MAX_W, (size_t) w * 4);
	}
	AHardwareBuffer_unlock(ahbBuf[tex], NULL);
	return true;
}

/* 描いたあと：2 枚とも、この描画が読み終わったら書いてよい */
static void ahbAfterDraw(void) {
	if (!ahbOn) return;
	for (int i = 0; i < 2; ++i) {
		if (ahbFence[i]) ahbDestroySync(eglDpy, ahbFence[i]);
		ahbFence[i] = ahbCreateSync(eglDpy, 0x30F9 /* EGL_SYNC_FENCE_KHR */, NULL);
	}
}
#else
static bool ahbWanted = false;
static void ahbRelease(void) {}
static void ahbSetup(void) {}
static bool ahbUpload(int tex, const color_t* src, unsigned w, unsigned y0, unsigned y1) { (void) tex; (void) src; (void) w; (void) y0; (void) y1; return false; }
static void ahbAfterDraw(void) {}
#endif

#endif
