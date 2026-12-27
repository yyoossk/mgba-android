/*
 * 電池セーブを安全に書く（第18弾）
 *
 *   mGBA はふつう、セーブのファイルをメモリーに対応づけて（mmap）直接書き換える。
 *   書いている途中でスマホの電源が切れたり、アプリが落ちたりすると、ファイルが半分だけ
 *   書き換わって壊れることがある。
 *
 *   ここでは、セーブはメモリーの中だけで持ち、mGBA が「書き終わった」と知らせたとき（sync）に
 *   一時ファイルへ全部書いてディスクに確定させ（fsync）、それから元のファイルと入れ替える（rename）。
 *   入れ替えは一瞬で終わるので、ファイルはいつも「前のセーブ」か「新しいセーブ」のどちらかになる。
 *
 * mgba_jni.c から #include される。
 */
#ifndef SAFESAVE_C_INCLUDED
#define SAFESAVE_C_INCLUDED

#include <zlib.h>
#include <libgen.h>
#include <sys/stat.h>

static bool safeSaveEnabled = true; /* 設定 */

struct VFileSafe {
	struct VFile d;
	struct VFile* mem;
	char* path;
	uint32_t lastCrc;
	ssize_t lastSize;
	unsigned writes;     /* 書き出した回数（テスト用） */
};

/* ディスクに確定させて入れ替える */
static bool safeSaveWriteFile(const char* path, const void* data, size_t size) {
	size_t plen = strlen(path);
	char* tmp = malloc(plen + 8);
	if (!tmp) return false;
	memcpy(tmp, path, plen);
	memcpy(tmp + plen, ".tmp", 5);
	int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
	if (fd < 0) {
		free(tmp);
		return false;
	}
	const uint8_t* p = data;
	size_t left = size;
	bool ok = true;
	while (left) {
		ssize_t n = write(fd, p, left);
		if (n < 0) {
			if (errno == EINTR) continue;
			ok = false;
			break;
		}
		p += n;
		left -= (size_t) n;
	}
	if (ok && fsync(fd) != 0) ok = false;
	if (close(fd) != 0) ok = false;
	if (ok && rename(tmp, path) != 0) ok = false;
	if (!ok) {
		unlink(tmp);
	} else {
		/* 入れ替えたこと（フォルダーの中身）も確定させる */
		char* dirCopy = strdup(path);
		if (dirCopy) {
			int dfd = open(dirname(dirCopy), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
			if (dfd >= 0) {
				fsync(dfd);
				close(dfd);
			}
			free(dirCopy);
		}
	}
	free(tmp);
	return ok;
}

/* 第28弾：ディスクへの書き込み（fsync）を別のスレッドで行う。
 *   fsync は端末によって数十ミリ秒かかることがあり、エミュレーションのスレッドで待つと 1〜2 フレーム遅れて
 *   音がブツッと途切れる。中身を写してから書き込み係に渡し、エミュレーションはすぐ続ける。
 *   続けて書くときは、いちばん新しい中身だけを書く。ゲームを閉じるときは書き終わるまで待つ。 */
static atomic_bool safeSaveAsync = true; /* 設定 */
static pthread_mutex_t ssLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t ssCond = PTHREAD_COND_INITIALIZER;
static char* ssPath = NULL;   /* 書くのを待っているもの */
static void* ssData = NULL;
static size_t ssSize = 0;
static bool ssBusy = false;   /* 書き込み係が書いている */
static bool ssStarted = false;
static bool ssWriteFailed = false; /* 書き込み係で書けなかったことがある（待ち合わせ側が読むと消える） */

static void* ssThread(void* arg) {
	(void) arg;
	pthread_mutex_lock(&ssLock);
	for (;;) {
		while (!ssPath) pthread_cond_wait(&ssCond, &ssLock);
		char* path = ssPath;
		void* data = ssData;
		size_t size = ssSize;
		ssPath = NULL;
		ssData = NULL;
		ssBusy = true;
		pthread_mutex_unlock(&ssLock);
		bool wrote = safeSaveWriteFile(path, data, size);
		if (!wrote) LOGE("セーブを書けませんでした: %s", path);
		free(path);
		free(data);
		pthread_mutex_lock(&ssLock);
		if (!wrote) ssWriteFailed = true; /* 渡した側は成功と受け取っているので、失敗はここに残して待ち合わせ側へ伝える */
		ssBusy = false;
		pthread_cond_broadcast(&ssCond);
	}
	return NULL;
}

/* 書くのを待っているもの・書いているものが終わるまで待つ */
static void safeSaveFlush(void) {
	pthread_mutex_lock(&ssLock);
	while (ssPath || ssBusy) pthread_cond_wait(&ssCond, &ssLock);
	pthread_mutex_unlock(&ssLock);
}

/* 書き終わるまで待ち、書き込み係で失敗があったかどうかを返す。
 * 非同期の保存は「係へ渡せた」時点で成功を返すため、実際の書き込みの成否は
 * 成功の知らせを出す側がここで待ち合わせて確かめる（失敗の記録は読むと消える） */
static bool safeSaveFlushOk(void) {
	safeSaveFlush();
	pthread_mutex_lock(&ssLock);
	bool failed = ssWriteFailed;
	ssWriteFailed = false;
	pthread_mutex_unlock(&ssLock);
	return !failed;
}

static bool safeSaveQueue(const char* path, const void* data, size_t size) {
	char* p = strdup(path);
	void* d = size ? malloc(size) : NULL;
	if (!p || (size && !d)) {
		free(p);
		free(d);
		return false;
	}
	if (size) memcpy(d, data, size);
	pthread_mutex_lock(&ssLock);
	if (!ssStarted) {
		pthread_t t;
		if (pthread_create(&t, NULL, ssThread, NULL) != 0) {
			pthread_mutex_unlock(&ssLock);
			free(p);
			free(d);
			return false;
		}
		pthread_detach(t);
		ssStarted = true;
	}
	/* 別のファイルを待っていたら、それが係に渡るまで待つ（同じファイルなら新しい中身に置きかえる） */
	while (ssPath && strcmp(ssPath, p) != 0) pthread_cond_wait(&ssCond, &ssLock);
	free(ssPath);
	free(ssData);
	ssPath = p;
	ssData = d;
	ssSize = size;
	pthread_cond_broadcast(&ssCond);
	pthread_mutex_unlock(&ssLock);
	return true;
}

static bool safeSavePersistEx(struct VFileSafe* v, bool async) {
	ssize_t size = v->mem->size(v->mem);
	if (size < 0) return false;
	void* data = size ? v->mem->map(v->mem, (size_t) size, MAP_READ) : NULL;
	if (size && !data) return false;
	uint32_t crc = size ? (uint32_t) crc32(0L, data, (uInt) size) : 0;
	if (crc == v->lastCrc && size == v->lastSize) return true; /* 変わっていない */
	if (async && atomic_load(&safeSaveAsync) && safeSaveQueue(v->path, data, (size_t) size)) {
		v->lastCrc = crc;
		v->lastSize = size;
		++v->writes;
		return true;
	}
	safeSaveFlush(); /* 前に頼んだ古い中身があとから書かれないように */
	if (!safeSaveWriteFile(v->path, data, (size_t) size)) {
		LOGE("セーブを書けませんでした: %s", v->path);
		return false;
	}
	v->lastCrc = crc;
	v->lastSize = size;
	++v->writes;
	return true;
}

static bool safeSavePersist(struct VFileSafe* v) {
	return safeSavePersistEx(v, false);
}

static bool _vfsClose(struct VFile* vf) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	safeSaveFlush();
	safeSavePersist(v);
	v->mem->close(v->mem);
	free(v->path);
	free(v);
	return true;
}
static off_t _vfsSeek(struct VFile* vf, off_t offset, int whence) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	return v->mem->seek(v->mem, offset, whence);
}
static ssize_t _vfsRead(struct VFile* vf, void* buffer, size_t size) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	return v->mem->read(v->mem, buffer, size);
}
static ssize_t _vfsReadline(struct VFile* vf, char* buffer, size_t size) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	return v->mem->readline(v->mem, buffer, size);
}
static ssize_t _vfsWrite(struct VFile* vf, const void* buffer, size_t size) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	return v->mem->write(v->mem, buffer, size);
}
static void* _vfsMap(struct VFile* vf, size_t size, int flags) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	return v->mem->map(v->mem, size, flags);
}
static void _vfsUnmap(struct VFile* vf, void* memory, size_t size) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	v->mem->unmap(v->mem, memory, size);
	safeSaveFlush();
	safeSavePersist(v); /* 対応づけをやめるとき（ゲームを閉じるときなど）も書く。書き終わるまで待つ */
}
static void _vfsTruncate(struct VFile* vf, size_t size) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	v->mem->truncate(v->mem, size);
}
static ssize_t _vfsSize(struct VFile* vf) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
	return v->mem->size(v->mem);
}
static bool _vfsSync(struct VFile* vf, void* buffer, size_t size) {
	(void) buffer;
	(void) size;
	return safeSavePersistEx((struct VFileSafe*) vf, true); /* ゲームの中のセーブ：別のスレッドで書く */
}

/* セーブのファイルを開く（なければ空で始める） */
static struct VFile* safeSaveOpen(const char* path) {
	struct VFileSafe* v = calloc(1, sizeof(*v));
	if (!v) return NULL;
	v->path = strdup(path);
	void* buf = NULL;
	size_t size = 0;
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd >= 0) {
		struct stat st;
		if (fstat(fd, &st) == 0 && st.st_size > 0 && st.st_size < 64 * 1024 * 1024) {
			buf = malloc((size_t) st.st_size);
			if (buf) {
				size_t got = 0;
				while (got < (size_t) st.st_size) {
					ssize_t n = read(fd, (uint8_t*) buf + got, (size_t) st.st_size - got);
					if (n < 0 && errno == EINTR) continue;
					if (n <= 0) break;
					got += (size_t) n;
				}
				size = got;
			}
		}
		close(fd);
	}
	v->mem = VFileMemChunk(buf, size);
	free(buf);
	if (!v->mem || !v->path) {
		if (v->mem) v->mem->close(v->mem);
		free(v->path);
		free(v);
		return NULL;
	}
	v->lastSize = (ssize_t) size;
	v->lastCrc = size ? (uint32_t) crc32(0L, v->mem->map(v->mem, size, MAP_READ), (uInt) size) : 0;
	/* 前に落ちたときの書きかけが残っていたら消す */
	char* tmp = malloc(strlen(path) + 8);
	if (tmp) {
		sprintf(tmp, "%s.tmp", path);
		unlink(tmp);
		free(tmp);
	}
	v->d.close = _vfsClose;
	v->d.seek = _vfsSeek;
	v->d.read = _vfsRead;
	v->d.readline = _vfsReadline;
	v->d.write = _vfsWrite;
	v->d.map = _vfsMap;
	v->d.unmap = _vfsUnmap;
	v->d.truncate = _vfsTruncate;
	v->d.size = _vfsSize;
	v->d.sync = _vfsSync;
	return &v->d;
}

/* 設定に従って開く（安全に書けないときは、今まで通りの開き方） */
static struct VFile* saveFileOpen(const char* path) {
	if (safeSaveEnabled) {
		struct VFile* vf = safeSaveOpen(path);
		if (vf) return vf;
	}
	return VFileOpen(path, O_CREAT | O_RDWR);
}

#endif
