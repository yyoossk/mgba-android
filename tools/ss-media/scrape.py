#!/usr/bin/env python3
"""
ScreenScraper から GB / GBC / GBA のゲーム画像（全部の地域・全部の種類）を集めて、
GitHub の画像集リポジトリ（ss-media-gb / ss-media-gbc / ss-media-gba）に入れる。

  - ゲームの一覧は No-Intro の DAT（libretro-database の metadat/no-intro）から。
  - 1 日の上限（ScreenScraper のリクエスト数）まで進めて止まり、次の日に続きから。
  - 画像は WebP にする（小さいドット絵などは劣化なし、大きいものは 1600px まで縮めて画質 88）。
  - アプリが使う index.json（CRC32 → ゲーム番号 → 画像の一覧）を作る。

画像の置き場所： media/<ゲーム番号>/<種類>_<地域>.webp   （例 media/3045/box-2D_jp.webp）

使い方（GitHub Actions から呼ぶ。手元でも動く）：
  SS_DEVID=… SS_DEVPASSWORD=… SS_USER=… SS_PASSWORD=… \
  python3 scrape.py --system gba --repo-dir ./ss-media-gba --dat "Nintendo - Game Boy Advance.dat" --deadline 1733300000
"""
import argparse
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

SYSTEM_IDS = {"gb": 9, "gbc": 10, "gba": 12}
SYSTEM_NAMES = {"gb": "Game Boy", "gbc": "Game Boy Color", "gba": "Game Boy Advance"}
API = os.environ.get("SS_API", "https://api.screenscraper.fr/api2")
IMAGE_FORMATS = {"png", "jpg", "jpeg", "gif", "webp", "bmp"}
MAX_EDGE = 1600            # これより大きい画像は縮める
LOSSLESS_AREA = 512 * 512  # これ以下の PNG/GIF は劣化なしの WebP
MISS_RETRY_DAYS = 30       # 見つからなかった ROM を探し直すまでの日数
GAME_REFRESH_DAYS = 90     # 画像が増えていないか見直すまでの日数
RESERVE = 30               # 1 日の上限のうち、残しておく数


class Stop(Exception):
    """今日はここまで（上限・API 停止など）"""


def log(*a):
    print(*a, flush=True)


# ---------------------------------------------------------------- DAT


def parse_dat(text):
    """clrmamepro 形式・XML 形式の DAT から (名前, ファイル名, 大きさ, crc, md5, sha1) を取り出す"""
    out = []
    for m in re.finditer(r'game\s*\(\s*name\s+"((?:[^"\\]|\\.)*)"(.*?)\n\)', text, re.S):
        name = m.group(1).replace('\\"', '"')
        for r in re.finditer(r'^\s*rom\s*\((.*)\)\s*$', m.group(2), re.M):
            body = r.group(1)
            def f(key, pat=r'(\S+)'):
                mm = re.search(r'\b' + key + r'\s+' + pat, body)
                return mm.group(1) if mm else ""
            fname = (f("name", r'"((?:[^"\\]|\\.)*)"') or f("name")).replace('\\"', '"')
            out.append({"game": name, "file": fname, "size": f("size"),
                        "crc": f("crc").upper(), "md5": f("md5").upper(), "sha1": f("sha1").upper()})
    if not out:
        for m in re.finditer(r'<(?:game|machine)\s+name="([^"]*)"[^>]*>(.*?)</(?:game|machine)>', text, re.S):
            name = html_unescape(m.group(1))
            for r in re.finditer(r'<rom\s+([^>]*)/?>', m.group(2)):
                attrs = dict(re.findall(r'(\w+)="([^"]*)"', r.group(1)))
                out.append({"game": name, "file": html_unescape(attrs.get("name", "")), "size": attrs.get("size", ""),
                            "crc": attrs.get("crc", "").upper(), "md5": attrs.get("md5", "").upper(),
                            "sha1": attrs.get("sha1", "").upper()})
    return [r for r in out if re.fullmatch(r'[0-9A-F]{8}', r["crc"])]


def html_unescape(s):
    return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", '"').replace("&apos;", "'")


# ---------------------------------------------------------------- ScreenScraper


class Client:
    def __init__(self, system):
        self.creds = {
            "devid": os.environ["SS_DEVID"],
            "devpassword": os.environ["SS_DEVPASSWORD"],
            "softname": os.environ.get("SS_SOFTNAME") or "mgba-android-media",
            "ssid": os.environ.get("SS_USER", ""),
            "sspassword": os.environ.get("SS_PASSWORD", ""),
        }
        self.system = system
        self.lock = threading.Lock()
        self.remaining = None   # 今日あと何回使えるか
        self.ko_remaining = None
        self.used = 0
        self.stopped = None

    def _count(self, n=1):
        with self.lock:
            self.used += n
            if self.remaining is not None:
                self.remaining -= n
                if self.remaining <= RESERVE:
                    self.stopped = self.stopped or "1 日の上限に近づいたので止めます"
            if self.stopped:
                raise Stop(self.stopped)

    def check(self):
        if self.stopped:
            raise Stop(self.stopped)

    def _update_quota(self, ssuser):
        if not isinstance(ssuser, dict):
            return
        try:
            mx = int(ssuser.get("maxrequestsperday") or 0)
            today = int(ssuser.get("requeststoday") or 0)
            ko_mx = int(ssuser.get("maxrequestskoperday") or 0)
            ko_today = int(ssuser.get("requestskotoday") or 0)
        except ValueError:
            return
        with self.lock:
            if mx > 0:
                self.remaining = mx - today
            if ko_mx > 0:
                self.ko_remaining = ko_mx - ko_today
            if self.remaining is not None and self.remaining <= RESERVE:
                self.stopped = "1 日の上限に近づいたので止めます（%d / %d）" % (today, mx)
            if self.ko_remaining is not None and self.ko_remaining <= 5:
                self.stopped = "見つからなかった回数の 1 日の上限に近づいたので止めます"

    def _get(self, url, timeout=60):
        """戻り値 (HTTP の番号, 中身)。通信の失敗は何度かやり直す"""
        last = None
        for attempt in range(5):
            self.check()
            req = urllib.request.Request(url, headers={"User-Agent": "mgba-android-media/1.0"})
            try:
                with urllib.request.urlopen(req, timeout=timeout) as r:
                    return r.status, r.read()
            except urllib.error.HTTPError as e:
                body = e.read() if hasattr(e, "read") else b""
                if e.code == 429:  # 同時に使える数を超えた：少し待つ
                    time.sleep(5 + attempt * 5)
                    continue
                if e.code >= 500:
                    last = e.code
                    time.sleep(10 * (attempt + 1))
                    continue
                return e.code, body
            except Exception as e:  # 通信の切断・時間切れ
                last = type(e).__name__
                time.sleep(10 * (attempt + 1))
        log("  通信に失敗しました（%s）" % last)
        return 0, b""

    def _fatal(self, code, body):
        text = body[:400].decode("utf-8", "replace")
        if code == 430 or "quota" in text.lower():
            return "1 日の上限に達しました"
        if code == 431:
            return "見つからなかった回数が 1 日の上限に達しました"
        if code == 403:
            return "開発者 ID（SS_DEVID / SS_DEVPASSWORD）が違います"
        if code == 426 or "blacklist" in text.lower():
            return "このソフト名（softname）が使えなくなっています"
        if code in (401, 423) or "fermé" in text or "closed" in text.lower():
            return "ScreenScraper の API が今止まっています（混雑・メンテナンス）"
        return None

    def user_info(self):
        q = dict(self.creds, output="json")
        code, body = self._get(API + "/ssuserInfos.php?" + urllib.parse.urlencode(q))
        self._count()
        if code != 200:
            raise Stop(self._fatal(code, body) or ("ユーザー情報を取れませんでした（HTTP %d）" % code))
        data = json.loads(body.decode("utf-8", "replace"))
        user = data.get("response", {}).get("ssuser", {})
        self._update_quota(user)
        return user

    def game_info(self, rom):
        """ROM 1 本を調べる。戻り値は jeu（見つからなければ None）"""
        q = dict(self.creds, output="json", systemeid=SYSTEM_IDS[self.system], romtype="rom",
                 crc=rom["crc"], md5=rom["md5"], sha1=rom["sha1"], romnom=rom["file"] or rom["game"])
        if rom["size"]:
            q["romtaille"] = rom["size"]
        code, body = self._get(API + "/jeuInfos.php?" + urllib.parse.urlencode(q))
        self._count()
        text = body[:300].decode("utf-8", "replace")
        if code == 404 or "non trouv" in text:
            with self.lock:
                if self.ko_remaining is not None:
                    self.ko_remaining -= 1
            return None
        if code != 200:
            why = self._fatal(code, body)
            if why:
                with self.lock:
                    self.stopped = self.stopped or why
                raise Stop(why)
            log("  %s：HTTP %d（あとでやり直します）" % (rom["game"], code))
            raise RuntimeError("http %d" % code)
        body = body.replace(b"],\n\t\t}", b"]\n\t\t}")  # ScreenScraper のたまに壊れた JSON を直す
        data = json.loads(body.decode("utf-8", "replace"))
        resp = data.get("response", {})
        self._update_quota(resp.get("ssuser"))
        return resp.get("jeu")

    def media(self, url):
        """画像を 1 枚取る（url には ID が入っているので、記録・表示しない）"""
        code, body = self._get(url, timeout=120)
        self._count()
        if code != 200 or len(body) < 16 or body[:7] in (b"NOMEDIA", b"CRCOK",) or body.lstrip()[:1] == b"<":
            return None
        return body


# ---------------------------------------------------------------- 画像


def to_webp(data):
    from PIL import Image
    im = Image.open(io.BytesIO(data))
    src_fmt = (im.format or "").upper()
    try:
        im.seek(0)
    except EOFError:
        pass
    if im.mode not in ("RGB", "RGBA"):
        im = im.convert("RGBA" if ("transparency" in im.info or im.mode in ("LA", "PA", "P")) else "RGB")
    w, h = im.size
    if max(w, h) > MAX_EDGE:
        s = MAX_EDGE / float(max(w, h))
        im = im.resize((max(1, round(w * s)), max(1, round(h * s))), Image.LANCZOS)
        w, h = im.size
    out = io.BytesIO()
    if src_fmt in ("PNG", "GIF", "BMP") and w * h <= LOSSLESS_AREA:
        im.save(out, "WEBP", lossless=True, method=6)
    else:
        im.save(out, "WEBP", quality=88, method=5)
    return out.getvalue()


def safe(s):
    return re.sub(r'[^A-Za-z0-9-]', "", s or "") or "xx"


# ---------------------------------------------------------------- 状態とインデックス


class Store:
    def __init__(self, repo_dir, system):
        self.dir = repo_dir
        self.system = system
        self.path = os.path.join(repo_dir, "db", "state.json")
        self.lock = threading.Lock()
        if os.path.exists(self.path):
            with open(self.path, encoding="utf-8") as f:
                self.state = json.load(f)
        else:
            self.state = {"roms": {}, "games": {}}
        self.new_files = 0
        self.dirty = False

    def save(self, dat):
        with self.lock:
            os.makedirs(os.path.dirname(self.path), exist_ok=True)
            with open(self.path, "w", encoding="utf-8") as f:
                json.dump(self.state, f, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
            self.write_index(dat)
            self.dirty = False

    def write_index(self, dat):
        crc, names, games = {}, {}, {}
        for gid, g in self.state["games"].items():
            files = sorted(g.get("media", {}).keys())
            if files:
                games[gid] = {"n": g.get("n", ""), "m": files}
        for r in dat:
            st = self.state["roms"].get(r["crc"])
            if st and st.get("g") and str(st["g"]) in games:
                crc[r["crc"]] = st["g"]
                names[r["game"]] = st["g"]
        idx = {
            "v": 1,
            "system": self.system,
            "updated": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "source": "ScreenScraper (https://www.screenscraper.fr) - CC BY-NC-SA 4.0",
            "path": "media/{id}/{file}",
            "crc": dict(sorted(crc.items())),
            "names": dict(sorted(names.items())),
            "games": dict(sorted(games.items(), key=lambda kv: int(kv[0]))),
        }
        path = os.path.join(self.dir, "index.json")
        try:
            with open(path, encoding="utf-8") as f:
                old = json.load(f)
            if {k: v for k, v in old.items() if k != "updated"} == {k: v for k, v in idx.items() if k != "updated"}:
                return  # 中身が同じなら書き換えない（日付だけの commit を作らない）
        except (OSError, ValueError):
            pass
        with open(path, "w", encoding="utf-8") as f:
            json.dump(idx, f, ensure_ascii=False, separators=(",", ":"))


def git(repo_dir, *args, check=True):
    return subprocess.run(["git", "-C", repo_dir] + list(args), check=check, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def commit_push(store, dat, msg):
    store.save(dat)
    git(store.dir, "add", "--sparse", "-A", "--", "index.json", "db", "media", check=False)
    if git(store.dir, "diff", "--cached", "--quiet", check=False).returncode == 0:
        return
    git(store.dir, "commit", "-q", "-m", msg)
    for attempt in range(4):
        r = git(store.dir, "push", "-q", "origin", "HEAD", check=False)
        if r.returncode == 0:
            log("  push しました：" + msg)
            return
        log("  push に失敗（%d 回目）：%s" % (attempt + 1, r.stdout.strip()[-300:]))
        time.sleep(15 * (attempt + 1))
    raise RuntimeError("push できませんでした")


# ---------------------------------------------------------------- 本体


def game_name(jeu):
    noms = jeu.get("noms") or []
    by = {n.get("region"): n.get("text") for n in noms if isinstance(n, dict)}
    for r in ("ss", "wor", "us", "eu", "jp"):
        if by.get(r):
            return by[r]
    return noms[0].get("text", "") if noms else ""


def process_game(client, store, jeu):
    """ゲームの画像を全部（地域・種類ごと）取る。戻り値は新しく入れた枚数"""
    gid = str(jeu.get("id"))
    with store.lock:
        g = store.state["games"].setdefault(gid, {"media": {}})
        g["n"] = game_name(jeu)
        g["names"] = {n.get("region"): n.get("text") for n in (jeu.get("noms") or []) if isinstance(n, dict)}
        have = dict(g.get("media", {}))
    added = 0
    seen = set()
    for m in jeu.get("medias") or []:
        if not isinstance(m, dict) or (m.get("format") or "").lower() not in IMAGE_FORMATS or not m.get("url"):
            continue
        base = safe(m.get("type")) + "_" + safe(m.get("region") or "all")
        name = base + ".webp"
        k = 2
        while name in seen:
            name = "%s_%d.webp" % (base, k)
            k += 1
        seen.add(name)
        key = m.get("md5") or m.get("crc") or m.get("sha1") or ""
        if name in have and (not key or have[name] == key):
            continue
        data = client.media(m["url"])
        if data is None:
            continue
        try:
            webp = to_webp(data)
        except Exception as e:
            log("  画像を変換できませんでした（%s %s）：%s" % (gid, name, type(e).__name__))
            continue
        path = os.path.join(store.dir, "media", gid, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(webp)
        with store.lock:
            store.state["games"][gid]["media"][name] = key or hashlib.md5(data).hexdigest()
            store.new_files += 1
            store.dirty = True
        added += 1
    with store.lock:
        store.state["games"][gid]["t"] = int(time.time())
        store.dirty = True
    return added


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--system", required=True, choices=sorted(SYSTEM_IDS))
    ap.add_argument("--repo-dir", required=True)
    ap.add_argument("--dat", required=True)
    ap.add_argument("--deadline", type=float, default=time.time() + 5 * 3600)
    ap.add_argument("--threads", type=int, default=4, help="同時に使う数の上限（実際は ScreenScraper のアカウントの上限まで）")
    ap.add_argument("--commit-every", type=int, default=400, help="何枚ごとに push するか")
    ap.add_argument("--no-git", action="store_true", help="push しない（試し用）")
    a = ap.parse_args()

    with open(a.dat, encoding="utf-8", errors="replace") as f:
        dat = parse_dat(f.read())
    log("%s：DAT のROM %d 本" % (SYSTEM_NAMES[a.system], len(dat)))
    store = Store(a.repo_dir, a.system)
    client = Client(a.system)

    now = time.time()
    todo, wanted_games = [], set()
    for r in dat:
        st = store.state["roms"].get(r["crc"])
        if st is None or (not st.get("g") and now - st.get("t", 0) > MISS_RETRY_DAYS * 86400):
            todo.append(r)
    # 見直しの時期が来たゲーム（その中の ROM を 1 本だけ調べ直す）
    for r in dat:
        st = store.state["roms"].get(r["crc"])
        if st and st.get("g"):
            gid = str(st["g"])
            g = store.state["games"].get(gid)
            if gid not in wanted_games and (g is None or now - g.get("t", 0) > GAME_REFRESH_DAYS * 86400):
                wanted_games.add(gid)
                todo.append(r)
    log("今回調べる ROM：%d 本" % len(todo))
    if not todo:
        if not a.no_git:
            commit_push(store, dat, "%s: index を更新" % a.system)
        return 0

    try:
        user = client.user_info()
    except Stop as e:
        log("止めました：%s" % e)
        return 3
    threads = max(1, min(a.threads, int(user.get("maxthreads") or 1)))
    log("同時に %d 本ずつ。今日の残り：%s 回" % (threads, client.remaining))

    done_games = set()
    last_push = time.time()
    counters = {"found": 0, "miss": 0, "files": 0}
    push_lock = threading.Lock()

    def maybe_push(force=False):
        nonlocal last_push
        if a.no_git:
            return
        with push_lock:
            if force or store.new_files >= a.commit_every or (store.dirty and time.time() - last_push > 900):
                n = store.new_files
                store.new_files = 0
                commit_push(store, dat, "%s: 画像 %d 枚を追加" % (a.system, n))
                last_push = time.time()

    def work(r):
        if time.time() > a.deadline:
            raise Stop("時間切れ（続きは次回）")
        client.check()
        try:
            jeu = client.game_info(r)
        except RuntimeError:
            return
        with store.lock:
            if jeu is None or not jeu.get("id"):
                store.state["roms"][r["crc"]] = {"g": 0, "t": int(time.time())}
                counters["miss"] += 1
                store.dirty = True
                return
            gid = str(jeu["id"])
            store.state["roms"][r["crc"]] = {"g": int(jeu["id"]), "t": int(time.time())}
            counters["found"] += 1
            store.dirty = True
            first = gid not in done_games
            done_games.add(gid)
        if first:
            n = process_game(client, store, jeu)
            with store.lock:
                counters["files"] += n
        maybe_push()

    stop_reason = "全部終わりました"
    with ThreadPoolExecutor(max_workers=threads) as ex:
        futures = [ex.submit(work, r) for r in todo]
        for i, fu in enumerate(futures):
            try:
                fu.result()
            except Stop as e:
                stop_reason = str(e)
                with client.lock:
                    client.stopped = client.stopped or stop_reason
            except Exception as e:
                log("  エラー：%s %s" % (type(e).__name__, e))
            if (i + 1) % 100 == 0:
                log("  %d / %d 本（見つかった %d・無し %d・画像 %d 枚・今日の残り %s 回）" % (
                    i + 1, len(todo), counters["found"], counters["miss"], counters["files"], client.remaining))
    if client.stopped:
        stop_reason = client.stopped
    log("%s：%s（見つかった %d・無し %d・画像 %d 枚）" % (
        SYSTEM_NAMES[a.system], stop_reason, counters["found"], counters["miss"], counters["files"]))
    if a.no_git:
        store.save(dat)
    else:
        maybe_push(force=True)
    # 上限で止まったときは 3 を返して、次の機種に進まないようにする
    return 3 if client.stopped and "時間切れ" not in client.stopped else 0


if __name__ == "__main__":
    sys.exit(main())
