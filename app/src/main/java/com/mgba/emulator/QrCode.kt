package com.mgba.emulator

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** 通信プレイの部屋の情報を QR コードで渡す */
object QrCode {
    fun bitmap(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val px = IntArray(size * size) { if (m.get(it % size, it / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    /** 部屋を作る側：QR コードを出す（入る側がこれを読み取る） */
    fun show(activity: AppCompatActivity, text: String) {
        val d = activity.resources.displayMetrics.density
        val size = (260 * d).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), 0)
            addView(ImageView(activity).apply { setImageBitmap(bitmap(text, size)) }, LinearLayout.LayoutParams(size, size))
            addView(TextView(activity).apply { setText(R.string.net_qr_hint); setPadding(0, (8 * d).toInt(), 0, 0) })
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.net_qr_show)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** 入る側：カメラで読み取る（Google Play 開発者サービスの読み取り画面を使うので、カメラの許可はいらない） */
    fun scan(activity: AppCompatActivity, onText: (String) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        runCatching {
            GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { code -> code.rawValue?.let(onText) }
                .addOnFailureListener { Toast.makeText(activity, R.string.net_qr_unavailable, Toast.LENGTH_LONG).show() }
        }.onFailure { Toast.makeText(activity, R.string.net_qr_unavailable, Toast.LENGTH_LONG).show() }
    }
}
