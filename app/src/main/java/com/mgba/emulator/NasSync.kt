package com.mgba.emulator

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import jcifs.CIFSContext
import jcifs.smb.SmbFile
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NAS（SMB）との同期。Google ドライブ同期（CloudSync）の NAS 版で、同期の規則はクラウドと
 * 同じにしてある：
 *   端末側：files/saves/ の .sav、files/states/ の .ss*、shared_prefs/ の game_*.xml。
 *   NAS 側：設定した共有・フォルダの下に saves / states / settings の 3 つのフォルダ。
 *   競合はファイルごとに更新時刻を比べ、新しいほうで古いほうを置き換える。
 *   アップロード時は NAS 側の更新時刻へ端末の更新時刻をそのまま書く。
 *   消したファイルは伝えない。ローカルを上書きするときは .beforesync の予備を残す。
 *   きっかけもクラウドと同じ（起動時・ゲームを離れたとき・設定の「いますぐ同期」）。
 *
 * 接続そのものは [NasSmb]（DuoFileManager の LAN 接続レイヤーの移植）が担う。
 * こことは作法を変えていない。
 *
 * 接続の体験も DuoFileManager の LAN と同じ作法：
 *   設定画面には覚えたサーバーの一覧があり、選ぶ（または名前・アドレスで追加する）と、
 *   「接続」は資格情報を先に入れさせず、自動の順序（成功した組み合わせ → 保存済み →
 *   ゲスト → 明示ゲスト → 匿名）でそのまま入れるか試す。サーバーに認証を求められた
 *   ときだけ、その場でユーザー名とパスワードの入力ポップアップが開く。成功したら
 *   入力した対は暗号化ストアへ残し、次からは保存済みとして自動で使われる。
 *   同期（手動・自動）は裏でポップアップを出さない。保存済みで入れなければ認証失敗で終わる。
 *
 * 設定の置き場所：
 *   接続先のサーバー（アドレス） → 設定画面の prefs_v2（nasServer キー。従来どおり）
 *   覚えたサーバーの一覧・自動の入切・前回の同期・状態 → この object の "nas_smb"
 *     （CloudSync の "cloud_drive" と同じ作り分け。一覧は設定バックアップにも乗る）
 *   フォルダパス → 設定画面の prefs_v2（nasPath キー。同期先なので設定として残す）
 *   パスワード → [NasCredentialStore]（Android Keystore で暗号化。平文は残らない）
 */
object NasSync {
    private const val PREFS = "nas_smb"
    private const val KEY_AUTO = "auto"
    private const val KEY_LAST_SYNC = "lastSync"
    private const val KEY_STATUS = "status"
    private const val KEY_LAST_FAIL_LOG = "lastFailLog"

    const val STATUS_NONE = 0
    const val STATUS_OK = 1
    const val STATUS_FAILED = 2

    /** 時刻の比べ方のゆるみ（CloudSync と同じ 2 秒） */
    private const val TOLERANCE_MS = 2000L

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "nas-sync").apply { isDaemon = true } }
    private val syncing = AtomicBoolean(false)

    /** 失敗の種類（設定画面の表示振り分け用） */
    enum class FailureKind { UNREACHABLE, AUTH, NOT_FOUND, OTHER }

    data class TestResult(val ok: Boolean, val kind: FailureKind?, val ntStatus: Int?)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun settings(context: Context) = GameConfig.globalPrefs(context)

    // ---- 設定の読み書き ----

    fun server(context: Context): String = settings(context).getString("nasServer", "")?.trim().orEmpty()

    fun remotePath(context: Context): String =
        settings(context).getString("nasPath", "")?.trim()?.replace('\\', '/')?.trim('/').orEmpty()

    /** きれいなホスト名（Duo のホスト規則で確かめたもの。駄目なら null） */
    private fun cleanHost(context: Context): String? {
        val raw = server(context)
        if (raw.isBlank()) return null
        return runCatching { NasSmb.resolveHost(raw) }.getOrNull()
    }

    /** サーバーが選ばれているか（接続の前提。フォルダパスは問わない） */
    fun hasServer(context: Context): Boolean = cleanHost(context) != null

    /** 同期できる設定になっているか（サーバーとフォルダパスが入り、ホストが規則に合う） */
    fun isConfigured(context: Context): Boolean =
        remotePath(context).isNotBlank() && cleanHost(context) != null

    /** ユーザー名をドメインとユーザー名に分ける（Duo の保存済み接続情報の解釈と同じ） */
    private fun splitDomainUser(raw: String): Pair<String, String> {
        val separator = raw.indexOf('\\')
        return if (separator > 0) raw.substring(0, separator) to raw.substring(separator + 1)
        else "" to raw
    }

    // ---- 覚えたサーバーの一覧（Duo の保存済み接続の一覧と同じ役目） ----

    private const val KEY_SERVERS = "servers"
    private const val KEY_LAST_USER = "lastUser"

    /**
     * 覚えたサーバーの一覧（表示順に並べたもの）。
     * 初回だけ、従来のフォーム形式で残っている値を取り込む：接続先だったサーバーを
     * 一覧の種にし、旧ユーザー名欄の値はポップアップの初期表示用に控えてから、
     * 旧キー（nasUser / nasGuest）は prefs_v2 から消す。
     */
    fun savedServers(context: Context): List<String> {
        val p = prefs(context)
        if (!p.contains(KEY_SERVERS)) {
            val seed = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)
            cleanHost(context)?.let { seed += it }
            val legacyUser = settings(context).getString("nasUser", "")?.trim().orEmpty()
            p.edit()
                .putStringSet(KEY_SERVERS, seed)
                .apply { if (legacyUser.isNotBlank()) putString(KEY_LAST_USER, legacyUser) }
                .apply()
            settings(context).edit().remove("nasUser").remove("nasGuest").apply()
        }
        return p.getStringSet(KEY_SERVERS, emptySet()).orEmpty()
            .filter { it.isNotBlank() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** サーバーを名前・アドレスで追加する。規則に合えばきれいなホスト名、駄目なら null */
    fun addServer(context: Context, raw: String): String? {
        val host = runCatching { NasSmb.resolveHost(raw) }.getOrNull() ?: return null
        val current = prefs(context).getStringSet(KEY_SERVERS, emptySet()).orEmpty().toMutableSet()
        if (current.none { it.equals(host, ignoreCase = true) }) {
            current += host
            prefs(context).edit().putStringSet(KEY_SERVERS, current).apply()
        }
        return host
    }

    /** 接続先のサーバーを選ぶ。資格情報はホストごとに持つので移さない（Duo と同じ） */
    fun selectServer(context: Context, host: String) {
        val old = cleanHost(context)
        settings(context).edit().putString("nasServer", host).apply()
        NasSmb.clearSmbSession(old)
        NasSmb.clearSmbSession(host)
    }

    /** 覚えたサーバーを消す。保存済みの資格情報と覚えた判断も一緒に消す（Duo の removeLanServer と同じ） */
    fun removeServer(context: Context, host: String) {
        val current = prefs(context).getStringSet(KEY_SERVERS, emptySet()).orEmpty()
            .filterNot { it.equals(host, ignoreCase = true) }.toSet()
        prefs(context).edit().putStringSet(KEY_SERVERS, current).apply()
        runCatching { NasCredentialStore(context).remove(host) }
        NasSmb.clearSmbSession(host)
        if (cleanHost(context)?.equals(host, ignoreCase = true) == true) {
            settings(context).edit().remove("nasServer").apply()
        }
    }

    // ---- 資格情報（平文はメモリ内と暗号化ストアだけ。ログには絶対に出さない） ----

    /**
     * ポップアップのユーザー名の初期表示：保存済みの対があればそのユーザー名、
     * 無ければ前回入力した（または旧フォームから取り込んだ）ユーザー名。
     */
    fun savedUsername(context: Context): String {
        val host = cleanHost(context) ?: return ""
        val saved = runCatching { NasCredentialStore(context).load(host) }.getOrNull()
        if (saved != null && saved.username.isNotBlank()) return saved.username
        return prefs(context).getString(KEY_LAST_USER, "")?.trim().orEmpty()
    }

    /** 状態欄の「接続中の名前」用：保存済みの対のユーザー名。無ければ null（ゲスト表示になる） */
    fun connectedUsername(context: Context): String? {
        val host = cleanHost(context) ?: return null
        return runCatching { NasCredentialStore(context).load(host) }.getOrNull()?.username?.takeIf { it.isNotBlank() }
    }

    // ---- 接続の組み立て ----

    /**
     * 今の設定から接続先を作る。ユーザー名は常に空で、本人確認は接続エンジンの
     * 自動の順序（保存済み → ゲスト → 明示ゲスト → 匿名）に任せる（Duo の chooseServer と同じ）。
     * 入力した資格情報で試すのは、ポップアップ経由の [connectWithCredentials] だけ。
     */
    private fun connection(context: Context): NasSmbConnection? {
        val host = cleanHost(context) ?: return null
        installHooks(context)
        return NasSmbConnection(host = host)
    }

    /** Duo の「保存済み接続情報」の差し込み口を NasSync のストアへつなぐ（1 回だけ） */
    @Volatile private var hooksInstalled = false
    private fun installHooks(context: Context) {
        if (hooksInstalled) return
        synchronized(this) {
            if (hooksInstalled) return
            val app = context.applicationContext
            val store = NasCredentialStore(app)
            NasSmb.savedCredentialProvider = { host -> store.load(host) }
            NasSmb.onSavedCredentialRejected = { host -> store.remove(host) }
            hooksInstalled = true
        }
    }

    // ---- 状態 ----

    fun auto(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun status(context: Context): Int = prefs(context).getInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 接続（設定画面の対話的な「接続」） ----

    /** 接続を試す先：同期フォルダが設定されていればそこ、無ければサーバールート（Duo の開き方と同じ） */
    private fun connectTargetPath(context: Context): String = remotePath(context)

    /**
     * 資格情報を先に入れさせない接続。自動の順序でそのまま入れるか試す。
     * 認証を求められたら FailureKind.AUTH で返り、呼び出し側（設定画面）が
     * その場で入力ポップアップを開く。裏の糸で呼ぶこと
     */
    fun testConnection(context: Context): TestResult {
        val app = context.applicationContext
        if (!hasServer(app)) return TestResult(false, FailureKind.OTHER, null)
        val conn = connection(app) ?: return TestResult(false, FailureKind.OTHER, null)
        return try {
            NasSmb.listDirectory(conn, "", connectTargetPath(app))
            TestResult(true, null, null)
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(app, "test", kind, status, e)
            TestResult(false, kind, status)
        }
    }

    /**
     * ポップアップで入力された資格情報で接続する（本人確認は USER のみ。Duo の認証ダイアログの
     * 「接続」と同じ）。成功したら、入力した対を暗号化ストアへ残し（"DOMAIN\user" の形で保存。
     * Duo の rememberSuccessfulLanCredentials と同じ）、覚えた判断を忘れて次からは保存済みとして
     * 自動で使われるようにする。裏の糸で呼ぶこと
     */
    fun connectWithCredentials(context: Context, userRaw: String, password: String): TestResult {
        val app = context.applicationContext
        val host = cleanHost(app) ?: return TestResult(false, FailureKind.OTHER, null)
        installHooks(app)
        val (domain, user) = splitDomainUser(userRaw.trim())
        if (user.isBlank()) return TestResult(false, FailureKind.AUTH, null)
        val conn = NasSmbConnection(host = host, username = user, domain = domain)
        return try {
            NasSmb.listDirectory(conn, password, connectTargetPath(app))
            runCatching { NasCredentialStore(app).save(host, userRaw.trim(), password) }
            prefs(app).edit().putString(KEY_LAST_USER, userRaw.trim()).apply()
            NasSmb.clearSmbSession(host)
            TestResult(true, null, null)
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(app, "connect", kind, status, e)
            TestResult(false, kind, status)
        }
    }

    // ---- 同期の入り口（CloudSync と同じ形） ----

    /** 自動同期（起動時・ゲームを離れたとき）。設定済みで、自動が入っているときだけ */
    fun requestSync(context: Context) {
        val app = context.applicationContext
        if (!isConfigured(app) || !auto(app)) return
        enqueue(app, null)
    }

    /** 手動の「いますぐ同期」。終わったら onDone をメインの糸で呼ぶ */
    fun syncNow(context: Context, onDone: ((TestResult) -> Unit)? = null) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            // クラウド同期と同じローカルファイルを触るので、共有の鍵で直列化する（SyncLock）
            SyncLock.lock.lock()
            val r = try {
                runCatching { syncInternal(app) }.getOrElse { e ->
                    val (kind, status) = classify(e)
                    TestResult(false, kind, status)
                }
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(r) } }
        }
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（CloudSync と同じ）
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            try { runCatching { syncInternal(app) } } finally { SyncLock.lock.unlock() }
            syncing.set(false)
        }
    }

    /** 同期本体の共通部。成否と（失敗なら）種類を返す。裏の糸でだけ呼ぶ */
    private fun syncInternal(context: Context): TestResult {
        if (!isConfigured(context)) {
            setStatus(context, STATUS_FAILED)
            return TestResult(false, FailureKind.OTHER, null)
        }
        val conn = connection(context) ?: run {
            setStatus(context, STATUS_FAILED)
            return TestResult(false, FailureKind.OTHER, null)
        }
        return try {
            // 同期は裏の処理なのでポップアップは出さない。本人確認は自動の順序
            // （保存済み → ゲスト系）だけ。保存済みで入れなければ認証失敗で終わる
            val ok = NasSmb.withSmbAccess(conn, "") { target, ctx ->
                val api = SmbApi(target, ctx, remotePath(context))
                api.openRoot() // ここの失敗はそのまま投げる（接続エンジンが組み直し、分類は呼び出し側）
                var allOk = true
                // 電池セーブ
                allOk = syncDir(api, "saves", File(context.filesDir, "saves")) && allOk
                // ステート（.ss* と、その画面写真 .ss*.png）
                allOk = syncDir(api, "states", File(context.filesDir, "states")) && allOk
                // ゲームごとの設定（shared_prefs の game_*.xml。NAS 側も同じ名前だけを見る。CloudSync の検索と同じ）
                val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
                allOk = syncDir(api, "settings", prefsDir,
                    { it.name.startsWith("game_") && it.name.endsWith(".xml") },
                    { it.startsWith("game_") && it.endsWith(".xml") }) && allOk
                allOk
            }
            if (ok) {
                prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
                TestResult(true, null, null)
            } else {
                setStatus(context, STATUS_FAILED)
                TestResult(false, FailureKind.OTHER, null)
            }
        } catch (e: Throwable) {
            setStatus(context, STATUS_FAILED)
            val (kind, status) = classify(e)
            logFailure(context, "sync", kind, status, e)
            TestResult(false, kind, status)
        }
    }

    // ---- 同期本体（CloudSync の syncDir / download と同じ規則） ----

    /** 同期から外す名前（予備や一時ファイル。CloudSync と同じ） */
    private fun syncable(name: String) = !name.endsWith(".beforesync") && !name.endsWith(".mgbatmp")

    private fun syncDir(api: SmbApi, folderName: String, localDir: File, filter: (File) -> Boolean = { syncable(it.name) }, remoteFilter: (String) -> Boolean = { syncable(it) }): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        var ok = true
        for ((name, rf) in remote) {
            if (!remoteFilter(name)) continue
            val lf = localByName[name]
            when {
                lf == null -> ok = download(api, folderName, name, rf, File(localDir, name)) && ok
                rf.modified > lf.lastModified() + TOLERANCE_MS -> ok = download(api, folderName, name, rf, lf) && ok
                lf.lastModified() > rf.modified + TOLERANCE_MS -> ok = api.upload(folderName, lf) && ok
                else -> Unit // ほぼ同じ時刻：同期済みとみなす
            }
        }
        for ((name, lf) in localByName) {
            if (name !in remote) ok = api.upload(folderName, lf) && ok
        }
        return ok
    }

    /** NAS から受ける。上書きするときは .beforesync の予備を残し、時刻は NAS 側に合わせる（CloudSync と同じ） */
    private fun download(api: SmbApi, folderName: String, name: String, rf: SmbApi.Remote, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        if (!api.download(folderName, name, tmp)) { tmp.delete(); return false }
        if (rf.size >= 0 && tmp.length() != rf.size) { tmp.delete(); return false }
        if (target.exists()) runCatching { target.copyTo(File(target.parentFile, target.name + ".beforesync"), overwrite = true) }
        val moved = runCatching {
            if (tmp.renameTo(target)) true
            else { tmp.copyTo(target, overwrite = true); tmp.delete(); true }
        }.getOrDefault(false)
        if (!moved) { tmp.delete(); return false }
        target.setLastModified(rf.modified)
        return true
    }

    // ---- NAS 側の読み書き（1 回の接続の中で使う） ----

    private class SmbApi(
        private val target: NasSmbConnection,
        private val ctx: CIFSContext,
        private val rootPath: String
    ) {
        data class Remote(val modified: Long, val size: Long)

        private fun childPath(sub: String, name: String? = null): String =
            listOf(rootPath, sub, name).filterNot { it.isNullOrBlank() }.joinToString("/")

        /** 同期のルートを開く。サーバー側のエラー（認証・見つからない等）はそのまま投げる */
        fun openRoot() {
            NasSmb.smbFile(target, ctx, rootPath, directory = true).use { root ->
                root.listFiles() // 開けることの確認（中身は使わない）
            }
        }

        /** フォルダを作る（あれば何もしない） */
        fun ensureDir(sub: String): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub), directory = true).use { dir ->
                if (!dir.exists()) dir.mkdir()
                true
            }
        }.getOrDefault(false)

        /** フォルダの中のファイル一覧（名前 → 情報）。フォルダは含めない（CloudSync と同じ） */
        fun listFiles(sub: String): Map<String, Remote>? = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub), directory = true).use { dir ->
                val out = LinkedHashMap<String, Remote>()
                for (child in dir.listFiles().orEmpty()) {
                    child.use { f ->
                        val name = f.name.trimEnd('/')
                        if (name.isBlank() || f.isDirectory) return@use
                        out[name] = Remote(
                            runCatching { f.lastModified() }.getOrDefault(0L),
                            runCatching { f.length() }.getOrDefault(-1L)
                        )
                    }
                }
                out
            }
        }.getOrNull()

        /** NAS から受ける（少しずつ流す。Duo の転送と同じ 1 MiB バッファ） */
        fun download(sub: String, name: String, out: File): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { src ->
                src.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(NasSmb.TRANSFER_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                        }
                    }
                }
                true
            }
        }.getOrDefault(false)

        /**
         * NAS へ送る。送ったあと、NAS 側の更新時刻へ端末の更新時刻をそのまま書く（CloudSync の規則）。
         * ただし SMB の書き込みは途中で切れると、NAS 側に新しい時刻の欠けたファイルが残り、
         * 次の同期で「向こうが新しい」と誤認して受けてしまう。書き切れた長さを NAS 側の
         * 長さと照合し、合わないものは消して失敗にする（Duo の転送後照合と同じ考え方）。
         */
        fun upload(sub: String, file: File): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub, file.name), directory = false).use { dst ->
                var copied = 0L
                val streamed = runCatching {
                    dst.outputStream.use { output ->
                        file.inputStream().use { input ->
                            val buf = ByteArray(NasSmb.TRANSFER_BUFFER_BYTES)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                copied += n
                            }
                        }
                    }
                }.isSuccess
                val stored = if (streamed) runCatching { dst.length() }.getOrDefault(-1L) else -1L
                val complete = streamed && copied == file.length() && (stored < 0L || stored == file.length())
                if (!complete) {
                    runCatching { dst.delete() }
                    return@use false
                }
                runCatching { dst.setLastModified(file.lastModified()) }
                true
            }
        }.getOrDefault(false)
    }

    // ---- 失敗の分類と記録 ----

    private val NOT_FOUND_STATUSES = setOf(
        0xC0000033.toInt(), // OBJECT_NAME_INVALID
        0xC0000034.toInt(), // OBJECT_NAME_NOT_FOUND
        0xC0000035.toInt(), // OBJECT_PATH_NOT_FOUND
        0xC00000CC.toInt()  // BAD_NETWORK_NAME（共有が無い）
    )

    /** 失敗を表示用の種類に分ける。パスワードは絶対に含めない */
    fun classify(e: Throwable): Pair<FailureKind, Int?> {
        val status = NasSmb.ntStatusOf(e)
        if (e is NasSmb.SmbAuthenticationRequiredException || NasSmb.isAuthFailure(e)) {
            return FailureKind.AUTH to status
        }
        if (status != null && status in NOT_FOUND_STATUSES) return FailureKind.NOT_FOUND to status
        var current: Throwable? = e
        var notFound = false
        var unreachable = false
        repeat(10) {
            val problem = current ?: return@repeat
            if (problem is java.net.UnknownHostException || problem is java.net.ConnectException ||
                problem is java.net.NoRouteToHostException || problem is java.net.SocketTimeoutException
            ) unreachable = true
            val message = problem.message.orEmpty().lowercase(java.util.Locale.ROOT)
            if ("cannot be found" in message || "could not be found" in message || "no such file" in message ||
                "name not found" in message || "bad network name" in message
            ) notFound = true
            if ("failed to connect" in message || "connection refused" in message || "connection timed out" in message ||
                "connect timed out" in message || "no route to host" in message || "unknown host" in message ||
                "host unreachable" in message || "network is unreachable" in message || "econnrefused" in message ||
                "etimedout" in message || "ehostunreach" in message
            ) unreachable = true
            current = problem.cause
        }
        if (notFound) return FailureKind.NOT_FOUND to status
        if (unreachable) return FailureKind.UNREACHABLE to status
        return FailureKind.OTHER to status
    }

    /** 失敗を記録する（logcat と記録ファイル。パスワード・接続情報の詳細は出さない。記録ファイルは 1 日 1 回まで） */
    private fun logFailure(context: Context, what: String, kind: FailureKind, ntStatus: Int?, e: Throwable) {
        val msg = "NAS 同期（$what）に失敗しました: 種類 $kind" +
            (ntStatus?.let { " / NT ステータス 0x" + Integer.toHexString(it) } ?: "") +
            " / " + (e.message ?: e.javaClass.simpleName)
        Log.e("mGBA", msg)
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong(KEY_LAST_FAIL_LOG, 0L) > 24 * 60 * 60 * 1000L) {
            p.edit().putLong(KEY_LAST_FAIL_LOG, System.currentTimeMillis()).apply()
            runCatching { CrashLog.write(context, "nassync", msg) }
        }
    }
}
