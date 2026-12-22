package com.mgba.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * スキンを探してダウンロードする画面（アプリの中のブラウザ）。
 * スキンを配っているサイトを開き、ダウンロードを押すと、そのまま読み込んで本体の枠にする。
 * スキンはアプリには入っていない：作った人のページから、使う人が自分でダウンロードする。
 */
class SkinBrowserActivity : AppCompatActivity() {
    companion object {
        /** スキンを配っているサイト（名前の文字列, URL） */
        val SITES = listOf(
            "Skins4Delta" to "https://skins4delta.com/",
            "DeltaStyles" to "https://deltastyles.com/",
            "Delta Skins" to "https://delta-skins.github.io/",
            "LitRitt" to "https://litritt.gitbook.io/designs/",
            "Pizza Boy (itch.io)" to "https://itch.io/search?q=pizza+boy+skin",
            "RetroArch" to "https://github.com/libretro/common-overlays",
        )

        fun open(context: Context) = context.startActivity(Intent(context, SkinBrowserActivity::class.java))
    }

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var busy = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・画面を作る前）
        title = getString(R.string.shell_browse_title)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // サイトの切り替え
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding((4 * d).toInt(), 0, (4 * d).toInt(), 0) }
        for ((name, url) in SITES) row.addView(Button(this).apply {
            text = name
            isAllCaps = false
            setOnClickListener { web.loadUrl(url) }
        })
        // 一番上の段：サイトの切り替え（横スクロール）＋バッテリー残量（右端。全てのメニューで共用の部品）
        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        topBar.addView(HorizontalScrollView(this).apply { addView(row) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(BatteryIndicator.create(this, gated = false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins((4 * d).toInt(), 0, (6 * d).toInt(), 0) })
        root.addView(topBar)
        status = TextView(this).apply {
            text = getString(R.string.shell_browse_hint)
            textSize = 13f
            setPadding((12 * d).toInt(), (4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
        }
        root.addView(status)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (4 * d).toInt()))
        web = WebView(this)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        // 端末の上の表示（時計や電池の帯）がサイト切り替えのボタンに被るため、この画面を開いている間は隠す。
        // 隠すのはこの画面のウィンドウだけなので、閉じれば前の画面の表示に戻る。
        // この画面専用の隠し方（タップでは一切出ず、端からのスワイプでだけ出る方式）を使う。
        // 一時表示型の共用の隠し方だと、タップのたびに表示が一瞬出てしまうため使わない。
        window.decorView.post { SystemBars.hideNoTapReveal(this) }
        // スワイプで出た表示は隠し直されるまで残る方式のため、この画面を開いている間は、
        // 表示が見える状態になったらその場で隠し直す。すぐ隠れるので、ボタンに被ったままにはならない。
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            if (insets.isVisible(WindowInsetsCompat.Type.systemBars())) {
                v.post { if (!isFinishing && !isDestroyed) SystemBars.hideNoTapReveal(this) }
            }
            insets
        }

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.loadWithOverviewMode = true
        web.settings.useWideViewPort = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, p: Int) {
                progress.progress = p
                progress.visibility = if (p in 1..99) View.VISIBLE else View.GONE
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, req: WebResourceRequest?): Boolean {
                val u = req?.url ?: return false
                // スキンのファイルへのリンクは、ページとして開かずにダウンロードする
                val path = u.path?.lowercase() ?: ""
                if (path.endsWith(".deltaskin") || path.endsWith(".zip")) { download(u.toString(), null, null); return true }
                return u.scheme != "http" && u.scheme != "https"
            }
        }
        web.setDownloadListener { url, ua, disposition, mime, _ -> download(url, disposition, mime, ua) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
        web.loadUrl(savedInstanceState?.getString("url") ?: SITES[0].second)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // ダイアログ等から画面に戻ってきたとき、端末の表示が戻っていることがあるため隠し直す。
        if (hasFocus) SystemBars.hideNoTapReveal(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.url?.let { outState.putString("url", it) }
    }

    override fun onDestroy() {
        web.destroy()
        io.shutdown()
        super.onDestroy()
    }

    /** ダウンロードして、スキンとして読み込む（裏で） */
    private fun download(url: String, disposition: String?, mime: String?, ua: String? = null) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, R.string.shell_browse_unsupported, Toast.LENGTH_LONG).show()
            return
        }
        if (busy) return
        busy = true
        val fileName = URLUtil.guessFileName(url, disposition, mime).replace(Regex("[\\\\/:*?\"<>|]"), "_")
        status.text = getString(R.string.shell_browse_downloading, fileName)
        val cookies = CookieManager.getInstance().getCookie(url)
        val agent = ua ?: web.settings.userAgentString
        val ctx = applicationContext
        io.execute {
            val dir = File(cacheDir, "skindl").apply { deleteRecursively(); mkdirs() }
            val f = File(dir, fileName)
            val result = runCatching {
                var u = URL(url)
                var conn = u.openConnection() as HttpURLConnection
                var redirects = 0
                while (true) {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", agent)
                    cookies?.let { conn.setRequestProperty("Cookie", it) }
                    val code = conn.responseCode
                    val loc = if (code in 300..399) conn.getHeaderField("Location") else null
                    if (loc != null && redirects < 8) {
                        conn.disconnect()
                        u = URL(u, loc)
                        conn = u.openConnection() as HttpURLConnection
                        redirects++
                        continue
                    }
                    if (code != 200) throw java.io.IOException("HTTP $code")
                    break
                }
                var total = 0L
                conn.inputStream.use { inp ->
                    f.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > 300L * 1024 * 1024) throw java.io.IOException("too large")
                            out.write(buf, 0, n)
                        }
                    }
                }
                conn.disconnect()
                ShellImport.importFile(ctx, Uri.fromFile(f))
            }.getOrElse { ShellImport.Result(null, null, R.string.shell_browse_failed) }
            dir.deleteRecursively()
            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result.id != null) {
                    ShellImport.useImported(ctx, result.id)
                    status.text = getString(R.string.shell_imported, result.name ?: fileName)
                    Toast.makeText(ctx, getString(R.string.shell_imported, result.name ?: fileName), Toast.LENGTH_LONG).show()
                } else {
                    status.text = getString(result.error ?: R.string.shell_import_failed)
                    Toast.makeText(ctx, result.error ?: R.string.shell_import_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
