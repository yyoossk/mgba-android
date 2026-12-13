package com.mgba.emulator

/**
 * 第 1 世代「バグ技支援」ハブの純粋ロジック。Android 非依存（ホストテスト対象）。
 *
 * ハブに出す機能は [PokeGen1Detect] の同定結果だけから決める：
 * 同定できない（[Gen1Detection.NotGen1]）・機能集合が空なら、ハブ項目自体を出さない。
 * 並びは機能番号順（F1 → F5）で固定する。
 */
object PokeGen1Hub {

    /** 同定結果 → ハブに並べる機能（番号順）。NotGen1 では常に空 */
    fun featuresOf(detection: Gen1Detection): List<Gen1Feature> = when (detection) {
        is Gen1Detection.Identified -> Gen1Feature.values().filter { it in detection.features }
        Gen1Detection.NotGen1 -> emptyList()
    }

    /** ハブ項目を出すかどうか（機能が 1 つ以上ある同定済みのときだけ） */
    fun isAvailable(detection: Gen1Detection): Boolean = featuresOf(detection).isNotEmpty()
}

/**
 * F4 一括書き込みの検証（純粋ロジック）。
 * 書き込み自体は行わない。アドレス解釈と範囲検証だけを担う。
 */
object Gen1BulkWrite {

    /** GB アドレス空間の上限 */
    const val MAX_ADDRESS = 0xFFFF

    /**
     * 開始アドレス文字列（16 進。"0x" 接頭辞可）→ アドレス。
     * 解釈できない・範囲外（0x0000–0xFFFF の外）は null。
     */
    fun parseAddress(text: String): Int? {
        val t = text.trim().removePrefix("0x").removePrefix("0X")
        if (t.isEmpty()) return null
        val v = t.toIntOrNull(16) ?: return null
        return if (v in 0..MAX_ADDRESS) v else null
    }

    /**
     * 書き込み範囲の検証。問題が無ければ null、あれば機械可読の理由キーを返す。
     * 開始アドレス＋バイト数が 0xFFFF を越える場合は書き込む前に弾く。
     */
    fun validateRange(startAddress: Int, byteCount: Int): String? = when {
        startAddress !in 0..MAX_ADDRESS -> "address_out_of_range"
        byteCount <= 0 -> "empty_data"
        // Long で計算する（Int のままだと byteCount が大きいときに加算が溢れて
        // 範囲外を正常と誤判定する。G4 監査で検出）
        startAddress.toLong() + byteCount - 1 > MAX_ADDRESS -> "range_overflow"
        else -> null
    }
}
