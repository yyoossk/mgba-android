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

static bool safeSavePersist(struct VFileSafe* v) {
	ssize_t size = v->mem->size(v->mem);
	if (size < 0) return false;
	void* data = size ? v->mem->map(v->mem, (size_t) size, MAP_READ) : NULL;
	if (size && !data) return false;
	uint32_t crc = size ? (uint32_t) crc32(0L, data, (uInt) size) : 0;
	if (crc == v->lastCrc && size == v->lastSize) return true; /* 変わっていない */
	if (!safeSaveWriteFile(v->path, data, (size_t) size)) {
		LOGE("セーブを書けませんでした: %s", v->path);
		return false;
	}
	v->lastCrc = crc;
	v->lastSize = size;
	++v->writes;
	return true;
}

static bool _vfsClose(struct VFile* vf) {
	struct VFileSafe* v = (struct VFileSafe*) vf;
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
	safeSavePersist(v); /* 対応づけをやめるとき（ゲームを閉じるときなど）も書く */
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
	return safeSavePersist((struct VFileSafe*) vf);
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
