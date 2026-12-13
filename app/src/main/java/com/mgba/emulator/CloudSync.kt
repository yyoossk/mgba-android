package com.mgba.emulator

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Google ドライブとの同期（電池セーブ・ステート・ゲームごとの設定）。
 *
 * 置き場所はドライブの「アプリデータフォルダ」（このアプリだけが使える隠しフォルダ）で、
 * 中に saves / states / settings の 3 つのフォルダを作って、端末側と同じ名前で置く。
 * 端末側の置き場所は RomStore と同じ：
 *   files/saves/ の .sav、files/states/ の .ss*、shared_prefs/ の game_*.xml。
 *
 * 競合の規則：ファイルごとに更新時刻を比べ、新しいほうで古いほうを置き換える。
 * アップロード時にドライブ側の更新時刻へ端末の更新時刻をそのまま書くので、
 * 時刻の比べ方は端末が変わっても同じになる。消したファイルは伝えない
 * （片方で消しても、もう片方のセーブを消さないための割り切り）。
 * ローカルを上書きするときは、横に .beforesync の予備を残す（SaveSync と同じ）。
 *
 * 同期のきっかけ：アプリの起動時（MainActivity）とゲームを離れたとき
 * （EmulatorActivity の終了処理でセーブが書き出された後）に自動で、
 * あとは設定の「いますぐ同期」。遊んでいる最中は走らない。
 * 登録情報（パッケージ名・署名 SHA-1）は CloudConfig にまとめてある。
 */
object CloudSync {
    private const val PREFS = "cloud_drive"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_AUTO = "auto"
    private const val KEY_LAST_SYNC = "lastSync"
    private const val KEY_STATUS = "status"

    const val STATUS_NONE = 0
    const val STATUS_OK = 1
    const val STATUS_FAILED = 2
    const val STATUS_NOT_REGISTERED = 3

    /** 時刻の比べ方のゆるみ（SaveSync と同じ 2 秒。ファイルシステムの時刻の粗さ対策） */
    private const val TOLERANCE_MS = 2000L

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "cloud-sync").apply { isDaemon = true } }
    private val syncing = AtomicBoolean(false)

    /** トークンの取り直しがユーザーの操作を要するとき、その画面の Intent（設定画面が拾って出す） */
    @Volatile var pendingAuthIntent: Intent? = null
        private set

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- アカウント ----

    fun signInOptions(): GoogleSignInOptions =
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(CloudConfig.SCOPE_APPDATA))
            .build()

    fun signInIntent(context: Context): Intent =
        GoogleSignIn.getClient(context, signInOptions()).signInIntent

    fun accountEmail(context: Context): String? =
        GoogleSignIn.getLastSignedInAccount(context)?.email ?: prefs(context).getString(KEY_ACCOUNT, null)

    fun isSignedIn(context: Context): Boolean = GoogleSignIn.getLastSignedInAccount(context) != null

    enum class SignInResult { OK, CANCELLED, NOT_REGISTERED, FAILED }

    fun handleSignInResult(context: Context, data: Intent?): SignInResult {
        if (data == null) return SignInResult.CANCELLED
        return try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
            prefs(context).edit().putString(KEY_ACCOUNT, account?.email ?: "").apply()
            SignInResult.OK
        } catch (e: ApiException) {
            when (e.statusCode) {
                // 10 = DEVELOPER_ERROR：Google Cloud Console への登録が無い（または SHA-1 が違う）
                10 -> { setStatus(context, STATUS_NOT_REGISTERED); SignInResult.NOT_REGISTERED }
                12501 -> SignInResult.CANCELLED
                else -> SignInResult.FAILED
            }
        }
    }

    /** サインアウト。以後の自動同期はアカウントが無いので止まる */
    fun signOut(context: Context, onDone: () -> Unit) {
        GoogleSignIn.getClient(context, signInOptions()).signOut().addOnCompleteListener {
            prefs(context).edit().remove(KEY_ACCOUNT).remove(KEY_LAST_SYNC).putInt(KEY_STATUS, STATUS_NONE).apply()
            pendingAuthIntent = null
            onDone()
        }
    }

    // ---- 設定と状態 ----

    fun auto(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun status(context: Context): Int = prefs(context).getInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 同期の入り口 ----

    /** 自動同期（起動時・ゲームを離れたとき）。サインインしていて、自動が入っているときだけ */
    fun requestSync(context: Context) {
        val app = context.applicationContext
        if (!isSignedIn(app) || !auto(app)) return
        enqueue(app, null)
    }

    /** 手動の「いますぐ同期」。終わったら onDone をメインの糸で呼ぶ */
    fun syncNow(context: Context, onDone: ((Boolean) -> Unit)? = null) {
        enqueue(context.applicationContext, onDone)
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（手動は列に入れる）
        executor.execute {
            syncing.set(true)
            val ok = runCatching { doSync(app) }.getOrDefault(false)
            syncing.set(false)
            onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(ok) } }
        }
    }

    // ---- 同期本体（裏の糸でだけ呼ぶ） ----

    private fun doSync(context: Context): Boolean {
        val account = GoogleSignIn.getLastSignedInAccount(context)?.account ?: run {
            setStatus(context, STATUS_FAILED)
            return false
        }
        val api = DriveApi(context) { token(context, account, it) }
        if (api.token() == null) { setStatus(context, STATUS_FAILED); return false }
        var ok = true
        // 電池セーブ
        ok = syncDir(api, "saves", File(context.filesDir, "saves")) && ok
        // ステート（.ss* と、その画面写真 .ss*.png）
        ok = syncDir(api, "states", File(context.filesDir, "states")) && ok
        // ゲームごとの設定（shared_prefs の game_*.xml）
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        ok = syncDir(api, "settings", prefsDir) { it.name.startsWith("game_") && it.name.endsWith(".xml") } && ok
        if (ok) {
            prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
        } else setStatus(context, STATUS_FAILED)
        return ok
    }

    /** 同期から外す名前（予備や一時ファイル） */
    private fun syncable(name: String) = !name.endsWith(".beforesync") && !name.endsWith(".mgbatmp")

    private fun syncDir(api: DriveApi, folderName: String, localDir: File, filter: (File) -> Boolean = { syncable(it.name) }): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        val folderId = api.ensureFolder(folderName) ?: return false
        val remote = api.listFiles(folderId) ?: return false
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            val lf = localByName[name]
            when {
                lf == null -> ok = download(api, rf, File(localDir, name)) && ok
                rf.modified > lf.lastModified() + TOLERANCE_MS -> ok = download(api, rf, lf) && ok
                lf.lastModified() > rf.modified + TOLERANCE_MS -> ok = api.upload(folderId, rf.id, lf) && ok
                else -> Unit // ほぼ同じ時刻：同期済みとみなす
            }
        }
        for ((name, lf) in localByName) {
            if (name !in remote) ok = api.upload(folderId, null, lf) && ok
        }
        return ok
    }

    /** ドライブから受ける。上書きするときは .beforesync の予備を残し、時刻はドライブ側に合わせる */
    private fun download(api: DriveApi, rf: DriveApi.Remote, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        if (!api.download(rf.id, tmp)) { tmp.delete(); return false }
        if (rf.size >= 0 && tmp.length() != rf.size) { tmp.delete(); return false }
        if (target.exists()) runCatching { target.copyTo(File(target.parentFile, target.name + ".beforesync"), overwrite = true) }
        // 先に消してから付け替えると、その間に止まったとき受け先が無くなる。
        // 付け替えは上書きでそのまま行い、できないときだけ写しに切り替える（SaveEditCore.writeAtomic と同じ流儀）
        val moved = runCatching {
            if (tmp.renameTo(target)) true
            else { tmp.copyTo(target, overwrite = true); tmp.delete(); true }
        }.getOrDefault(false)
        if (!moved) { tmp.delete(); return false }
        target.setLastModified(rf.modified)
        return true
    }

    // ---- トークン ----

    /** @param invalidate 前のトークンを捨ててから取り直す（401 のとき） */
    private fun token(context: Context, account: Account, invalidate: String?): String? {
        if (invalidate != null) runCatching { GoogleAuthUtil.invalidateToken(context, invalidate) }
        return try {
            GoogleAuthUtil.getToken(context, account, CloudConfig.TOKEN_REQUEST)
        } catch (e: UserRecoverableAuthException) {
            pendingAuthIntent = e.intent
            null
        } catch (e: Exception) {
            null
        }
    }

    // ---- ドライブ REST（素の HTTPS） ----

    private class DriveApi(private val context: Context, private val tokenProvider: (String?) -> String?) {
        private var current: String? = null

        fun token(): String? {
            if (current == null) current = tokenProvider(null)
            return current
        }

        private fun refresh(): String? {
            val old = current
            current = tokenProvider(old)
            return current
        }

        data class Remote(val id: String, val modified: Long, val size: Long)

        /** アプリデータフォルダ直下のフォルダを探す（無ければ作る） */
        fun ensureFolder(name: String): String? {
            val q = "name = '${esc(name)}' and 'appDataFolder' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
            val found = listQuery(q)
            if (found != null && found.length() > 0) return found.getJSONObject(0).optString("id").ifEmpty { null }
            val meta = JSONObject()
                .put("name", name)
                .put("mimeType", "application/vnd.google-apps.folder")
                .put("parents", JSONArray().put("appDataFolder"))
            val (code, body) = request("POST", "https://www.googleapis.com/drive/v3/files", meta.toString().toByteArray(Charsets.UTF_8), "application/json; charset=UTF-8") ?: return null
            if (code !in 200..299) return null
            return runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id").ifEmpty { null } }.getOrNull()
        }

        /** フォルダの中のファイル一覧（名前 → 情報） */
        fun listFiles(folderId: String): Map<String, Remote>? {
            val q = "'$folderId' in parents and mimeType != 'application/vnd.google-apps.folder' and trashed = false"
            val arr = listQuery(q) ?: return null
            val out = LinkedHashMap<String, Remote>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name")
                if (name.isEmpty()) continue
                out[name] = Remote(o.optString("id"), parseTime(o.optString("modifiedTime")), o.optLong("size", -1L))
            }
            return out
        }

        private fun listQuery(q: String): JSONArray? {
            val all = JSONArray()
            var page: String? = null
            while (true) {
                var url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=nextPageToken,files(id,name,modifiedTime,size)&pageSize=1000&q=" +
                    URLEncoder.encode(q, "UTF-8")
                if (page != null) url += "&pageToken=" + URLEncoder.encode(page, "UTF-8")
                val (code, body) = request("GET", url, null, null) ?: return null
                if (code !in 200..299) return null
                val json = runCatching { JSONObject(body.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
                val files = json.optJSONArray("files") ?: JSONArray()
                for (i in 0 until files.length()) all.put(files.get(i))
                page = json.optString("nextPageToken").ifEmpty { null }
                if (page == null) break
            }
            return all
        }

        /** アップロード（新規は folderId の下、更新は existingId）。ドライブ側の更新時刻＝端末の更新時刻にする。
         *  ファイルの中身は少しずつ流して送る（ステートは大きくなることがあるので、全体をメモリへ載せない） */
        fun upload(folderId: String, existingId: String?, file: File): Boolean {
            val meta = JSONObject().put("name", file.name).put("modifiedTime", formatTime(file.lastModified()))
            if (existingId == null) meta.put("parents", JSONArray().put(folderId))
            val boundary = "mgba" + System.nanoTime().toString(16)
            val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
            val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            val url = if (existingId == null) "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
                else "https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=multipart"
            val (code, _) = requestStreaming(if (existingId == null) "POST" else "PATCH", url, head, file, tail, "multipart/related; boundary=$boundary") ?: return false
            return code in 200..299
        }

        fun download(id: String, out: File): Boolean {
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null) ?: return false
            if (code !in 200..299) return false
            return runCatching { out.writeBytes(body); true }.getOrDefault(false)
        }

        /** 401 が返ったらトークンを取り直して 1 回だけやり直す */
        private fun request(method: String, url: String, body: ByteArray?, contentType: String?): Pair<Int, ByteArray>? {
            var retried = false
            while (true) {
                val t = token() ?: return null
                val r = raw(method, url, body, contentType, t) ?: return null
                if (r.first == 401 && !retried) { retried = true; refresh() ?: return null; continue }
                return r
            }
        }

        /** [request] の流し送り版（401 のときだけ、頭から送り直して 1 回だけやり直す。ファイルは読み直せるので再送できる） */
        private fun requestStreaming(method: String, url: String, head: ByteArray, file: File, tail: ByteArray, contentType: String?): Pair<Int, ByteArray>? {
            var retried = false
            while (true) {
                val t = token() ?: return null
                val r = rawStreaming(method, url, head, file, tail, contentType, t) ?: return null
                if (r.first == 401 && !retried) { retried = true; refresh() ?: return null; continue }
                return r
            }
        }

        private fun rawStreaming(method: String, url: String, head: ByteArray, file: File, tail: ByteArray, contentType: String?, token: String): Pair<Int, ByteArray>? = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
            conn.setFixedLengthStreamingMode(head.size.toLong() + file.length() + tail.size.toLong())
            conn.outputStream.use { out ->
                out.write(head)
                file.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.write(tail)
            }
            val code = conn.responseCode
            val data = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            code to data
        } catch (e: Exception) {
            null
        }

        private fun raw(method: String, url: String, body: ByteArray?, contentType: String?, token: String): Pair<Int, ByteArray>? = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val data = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            code to data
        } catch (e: Exception) {
            null
        }

        private fun esc(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

        private fun parseTime(s: String): Long {
            for (fmt in arrayOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")) {
                val r = runCatching { SimpleDateFormat(fmt, Locale.US).parse(s)?.time }.getOrNull()
                if (r != null) return r
            }
            return 0L
        }

        private fun formatTime(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))
    }
}
