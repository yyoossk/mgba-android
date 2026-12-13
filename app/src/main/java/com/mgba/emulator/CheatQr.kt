package com.mgba.emulator

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File

/**
 * チートを QR コードで渡すための変換。
 *   中身は「mgbacheat:」＋ mGBA 形式のテキストを UTF-8 パーセントエンコードしたもの。
 *   通信プレイの QR（mgbanet://）とは接頭辞で見分ける。
 *   パーセントエンコードの形はフレンドの QR（Friends.encodeQrValue）とそろえる
 *   （英数字と -_.~ 以外は全て %XX）。
 */
object CheatQr {
    const val PREFIX = "mgbacheat:"

    /** 選んだチートを mGBA 形式のテキストにする（CheatFile.save と同じ形・同じ書き方） */
    fun textOf(list: List<Cheat>, tmp: File): String {
        CheatFile.save(tmp, list)
        return tmp.readText()
    }

    /** mGBA 形式のテキスト → QR に入れる文字列 */
    fun payload(text: String): String = PREFIX + Friends.encodeQrValue(text)

    /**
     * 1 つの QR に入るか。QrCode.bitmap と同じ条件（ZXing・余白 2）で実際に作ってみて判定する。
     * 入らない場合は例外になるので、そのときは false（呼び出し側は一部だけ送ったりせず断る）
     */
    fun fits(payload: String): Boolean = runCatching {
        QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 200, 200, mapOf(EncodeHintType.MARGIN to 2))
        true
    }.getOrDefault(false)

    /**
     * 読み取った文字列 → mGBA 形式のテキスト。
     * 接頭辞が無い・% の形が不正・そのまま出てよい文字以外が混ざる・UTF-8 として読めない場合は null
     * （encodeQrValue が出す形以外は、自分で作った QR ではないものとして扱う）
     */
    fun decode(scanned: String): String? {
        if (!scanned.startsWith(PREFIX)) return null
        val body = scanned.substring(PREFIX.length)
        if (body.isEmpty()) return null
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < body.length) {
            val ch = body[i]
            when {
                ch == '%' -> {
                    if (i + 2 >= body.length) return null
                    val hi = Character.digit(body[i + 1], 16)
                    val lo = Character.digit(body[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    bytes.write(hi shl 4 or lo)
                    i += 3
                }
                ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~' -> {
                    bytes.write(ch.code)
                    i++
                }
                else -> return null
            }
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            null
        }
    }
}
