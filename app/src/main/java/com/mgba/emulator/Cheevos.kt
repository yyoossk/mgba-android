package com.mgba.emulator

import android.content.Context
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * RetroAchievements（実績）の通信をアプリ側で行う。
 *   ネイティブ（cheevos.c）が頼んだ通信を取り出して送り、返事を戻す。
 *   お知らせ（実績を達成など）は画面に出し、ログインできたらトークンを保存してパスワードは消す。
 */
class Cheevos(private val context: Context) {
    private val net = Executors.newFixedThreadPool(2)
    private var lastIdle = 0L
    private var userAgent: String? = null

    /** 定期的に呼ぶ（画面の更新のたび） */
    fun pump(paused: Boolean) {
        while (true) {
            val req = NativeLib.raPollRequest() ?: break
            val ua = userAgent ?: NativeLib.raUserAgent().also { userAgent = it }
            net.execute { send(req, ua) }
        }
        NativeLib.raPollEvent()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        NativeLib.raTakeToken()?.let { token ->
            GameConfig.globalPrefs(context).edit().putString("raToken", token).remove("raPassword").apply()
        }
        // 止まっている間は、届いた返事をここで処理してもらう
        val now = System.currentTimeMillis()
        if (paused && now - lastIdle > 500) {
            lastIdle = now
            NativeLib.raIdle()
        }
    }

    private fun send(req: Array<String>, ua: String) {
        val id = req[0].toIntOrNull() ?: return
        val post = req[2]
        try {
            val c = URL(req[1]).openConnection() as HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", ua)
            if (post.isNotEmpty()) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", req[3].ifEmpty { "application/x-www-form-urlencoded" })
                c.outputStream.use { it.write(post.toByteArray()) }
            }
            val code = c.responseCode
            val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            c.disconnect()
            NativeLib.raResponse(id, code, body)
        } catch (e: Exception) {
            NativeLib.raResponse(id, -2, null) // つながらなかった：あとでやり直してもらう
        }
    }

    fun close() = net.shutdownNow()
}
