package com.mgba.emulator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * QR コードの読み取り（輝度だけの配列から。ZXing は依存に既にあるものを使う）。
 * カメラの画像（Y 面）からも、テストで作った画像からも、同じ入口で読めるよう
 * Android の型に依存しない形にしてある。
 */
object QrDecode {
    /** 輝度が横幅ぶん詰まった配列（width × height）から QR の中身を読む。読めなければ null */
    fun fromLuminance(y: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || y.size < width * height) return null
        val source = PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return runCatching { QRCodeReader().decode(bitmap).text }.getOrNull()
    }
}

/**
 * 使えるカメラの選び方。ポケットカメラ（EmulatorActivity.usableCameraSelector）と
 * 同じ順序・同じ考え方：希望する向き（基本は背面）→ もう一方。どちらも無ければ null。
 * EmulatorActivity 側は画面に私的な実装のため、こちらは同じ規則を共有部品として持つ。
 */
object CameraPick {
    fun usable(provider: ProcessCameraProvider, frontFirst: Boolean): CameraSelector? {
        val back = CameraSelector.DEFAULT_BACK_CAMERA
        val front = CameraSelector.DEFAULT_FRONT_CAMERA
        val ordered = if (frontFirst) listOf(front, back) else listOf(back, front)
        return ordered.firstOrNull { runCatching { provider.hasCamera(it) }.getOrDefault(false) }
    }
}

/**
 * アプリ内蔵のカメラで QR を読む入口（QrCode.scan と同じ形：結果はラムダで返す）。
 * カメラが使えない端末では onUnavailable が呼ばれ、呼び出し側が今までの
 * 読み取り（Google Play 開発者サービスの QrCode.scan）へ切り替える。
 * ユーザーが途中でやめたときは、どちらも呼ばれない。
 */
object QrScanCamera {
    private var pendingText: ((String) -> Unit)? = null
    private var pendingUnavailable: (() -> Unit)? = null

    @Synchronized
    fun start(activity: AppCompatActivity, onText: (String) -> Unit, onUnavailable: () -> Unit) {
        pendingText = onText
        pendingUnavailable = onUnavailable
        activity.startActivity(Intent(activity, QrScanActivity::class.java))
    }

    internal fun deliver(text: String) {
        val f = synchronized(this) { val v = pendingText; clearLocked(); v }
        f?.invoke(text)
    }

    internal fun deliverUnavailable() {
        val f = synchronized(this) { val v = pendingUnavailable; clearLocked(); v }
        f?.invoke()
    }

    /** ユーザーがやめた：何も返さずに捨てる */
    internal fun abandon() {
        synchronized(this) { clearLocked() }
    }

    private fun clearLocked() {
        pendingText = null
        pendingUnavailable = null
    }
}

/**
 * 複数枚の QR を続けて読む入口（QR 共有の受け取り用）。
 * 読めたコードは [onCode] へ 1 枚ずつ渡し、true が返ったら（全枚そろったら）
 * 画面を閉じる。[status] は読み取り画面の下部に出す進み具合の文を返す。
 * 途中で閉じたときは [onClosed] が呼ばれる。完了したときは呼ばれない。
 */
object QrScanMulti {
    const val EXTRA_MULTI = "qrscan_multi"

    private var pendingCode: ((String) -> Boolean)? = null
    private var pendingStatus: (() -> String)? = null
    private var pendingClosed: (() -> Unit)? = null

    @Synchronized
    fun start(
        activity: AppCompatActivity,
        onCode: (String) -> Boolean,
        status: () -> String,
        onClosed: () -> Unit
    ) {
        pendingCode = onCode
        pendingStatus = status
        pendingClosed = onClosed
        activity.startActivity(Intent(activity, QrScanActivity::class.java).putExtra(EXTRA_MULTI, true))
    }

    /** 読めたコードを呼び出し側へ渡す。true＝全てそろったので閉じてよい */
    internal fun handle(text: String): Boolean {
        val f = synchronized(this) { pendingCode } ?: return true
        return f(text)
    }

    internal fun statusText(): String? = synchronized(this) { pendingStatus }?.invoke()

    /** 完了して閉じる（[onClosed] は呼ばない） */
    internal fun complete() {
        synchronized(this) { clearLocked() }
    }

    /** 途中で閉じた・カメラが使えなかった：保留を捨てて [onClosed] を呼ぶ */
    internal fun abandon() {
        val f = synchronized(this) { val v = pendingClosed; clearLocked(); v }
        f?.invoke()
    }

    private fun clearLocked() {
        pendingCode = null
        pendingStatus = null
        pendingClosed = null
    }
}

/**
 * 内蔵カメラの QR 読み取り画面。
 *   プレビュー（TextureView）＋ ImageAnalysis の Y 面を QrDecode で読む。
 *   カメラの許可が無ければこの画面で求める。許可されなければ知らせて閉じる
 *   （切り替え先の GMS 読み取りは許可の仕組みが別だが、断られた直後に
 *   別の読み取り画面を出すことはしない）。
 *   カメラが無い・つなげない端末では deliverUnavailable で呼び出し側へ返す。
 */
class QrScanActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val done = AtomicBoolean(false)
    private var provider: ProcessCameraProvider? = null
    private lateinit var textureView: TextureView

    /** 複数枚モード（QR 共有の受け取り）か */
    private val multi: Boolean by lazy { intent.getBooleanExtra(QrScanMulti.EXTRA_MULTI, false) }

    /** 複数枚モードで直前に渡したコード（同じコードを連続で渡さないための控え） */
    @Volatile private var lastMultiText: String? = null

    /** 複数枚モードの進み具合の表示（単数モードでは出さない） */
    private var statusView: TextView? = null
    private val statusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val statusTick = object : Runnable {
        override fun run() {
            statusView?.text = QrScanMulti.statusText().orEmpty()
            statusHandler.postDelayed(this, 400)
        }
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) bindWhenReady()
        else {
            Toast.makeText(this, R.string.qrscan_denied, Toast.LENGTH_LONG).show()
            if (multi) QrScanMulti.abandon() else QrScanCamera.abandon()
            finish()
        }
    }

    /** プレビューの受け皿（SurfaceTexture）ができてからカメラをつなぐ */
    private fun bindWhenReady() {
        if (textureView.isAvailable) {
            bindCamera()
            return
        }
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = bindCamera()
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        textureView = TextureView(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(textureView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(TextView(this@QrScanActivity).apply {
                setText(if (multi) R.string.qrshare_scan else R.string.qrscan_title)
                setTextColor(Color.WHITE)
                setShadowLayer(3f, 1f, 1f, Color.BLACK)
                textSize = 17f
                setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), 0)
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            if (multi) {
                val st = TextView(this@QrScanActivity).apply {
                    setTextColor(Color.WHITE)
                    setShadowLayer(3f, 1f, 1f, Color.BLACK)
                    textSize = 15f
                    setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (52 * d).toInt())
                }
                statusView = st
                addView(st, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            }
            addView(TextView(this@QrScanActivity).apply {
                setText(R.string.qrscan_hint)
                setTextColor(Color.WHITE)
                setShadowLayer(3f, 1f, 1f, Color.BLACK)
                textSize = 13f
                setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (20 * d).toInt())
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
        setContentView(root)
        if (multi) statusHandler.post(statusTick)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            bindWhenReady()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (done.get()) return@addListener
            val p = runCatching { future.get() }.getOrNull()
            if (p == null) {
                unavailable()
                return@addListener
            }
            provider = p
            val selector = CameraPick.usable(p, frontFirst = false)
            if (selector == null) {
                unavailable()
                return@addListener
            }
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider { request ->
                val texture = textureView.surfaceTexture
                if (texture == null) {
                    request.willNotProvideSurface()
                    return@setSurfaceProvider
                }
                texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
                val surface = Surface(texture)
                request.provideSurface(surface, ContextCompat.getMainExecutor(this)) { surface.release() }
            }
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(1280, 720))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { image -> analyze(image) }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(this, selector, preview, analysis)
            }.onFailure { unavailable() }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * 1 枚の画像から QR を読む。
     * 単数モードは最初の 1 件だけを返して閉じる。複数枚モードは読めるたびに
     * 呼び出し側へ渡し続け、全てそろったと返ってきたら閉じる
     * （同じコードが続けて写っても、別のコードを挟むまでは渡し直さない。
     * 受け側の組み立ても重複には耐える）。
     */
    private fun analyze(image: ImageProxy) {
        try {
            if (done.get()) return
            val text = QrDecode.fromLuminance(tightY(image), image.width, image.height) ?: return
            if (multi) {
                if (text == lastMultiText) return
                lastMultiText = text
                runOnUiThread {
                    if (done.get()) return@runOnUiThread
                    if (QrScanMulti.handle(text)) {
                        QrScanMulti.complete()
                        done.set(true)
                        finish()
                    }
                }
                return
            }
            if (!done.compareAndSet(false, true)) return
            runOnUiThread {
                QrScanCamera.deliver(text)
                finish()
            }
        } finally {
            image.close()
        }
    }

    /** Y 面を、行の余白（rowStride）と画素の間隔（pixelStride）を詰めた配列にする */
    private fun tightY(image: ImageProxy): ByteArray {
        val plane = image.planes[0]
        val width = image.width
        val height = image.height
        val buf = plane.buffer.duplicate()
        if (plane.pixelStride == 1 && plane.rowStride == width && buf.remaining() >= width * height) {
            val bytes = ByteArray(width * height)
            buf.get(bytes)
            return bytes
        }
        val out = ByteArray(width * height)
        for (r in 0 until height) {
            val rowStart = r * plane.rowStride
            if (plane.pixelStride == 1) {
                buf.position(rowStart)
                buf.get(out, r * width, width)
            } else {
                for (c in 0 until width) out[r * width + c] = buf.get(rowStart + c * plane.pixelStride)
            }
        }
        return out
    }

    /**
     * カメラが使えない。
     * 単数モードは呼び出し側の切り替え（GMS 読み取り）へ任せる。複数枚モードは
     * 切り替え先が無いため、知らせて呼び出し側へ戻す。
     */
    private fun unavailable() {
        if (!done.compareAndSet(false, true)) return
        if (multi) {
            Toast.makeText(this, R.string.qrshare_camera_unavailable, Toast.LENGTH_LONG).show()
            QrScanMulti.abandon()
        } else {
            QrScanCamera.deliverUnavailable()
        }
        finish()
    }

    override fun onDestroy() {
        statusHandler.removeCallbacks(statusTick)
        if (!done.getAndSet(true)) {
            // 読み取らずに閉じた（戻る等）
            if (multi) QrScanMulti.abandon() else QrScanCamera.abandon()
        }
        runCatching { provider?.unbindAll() }
        executor.shutdown()
        super.onDestroy()
    }
}
