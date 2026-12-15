package com.mgba.emulator

import android.content.Context

/**
 * 開発版と通常版で同期先を分けるための名前空間（項目48）。
 *
 * 同じ端末に開発版（com.mgba.emulator.dev）と通常版を入れても、同期先で
 * 混ざらないようにするための階層名。判定はパッケージ名だけで行う
 * （端末側の置き場所は Android の仕組みでパッケージごとに分かれている）。
 *
 * 同期先ごとの効き方：
 *   クラウド：ドライブのアプリデータフォルダは、アプリ（パッケージ＋署名）
 *     ごとに分かれる仕組みなので、開発版と通常版はもともと別々。ここでは何もしない。
 *   NAS：設定したフォルダパスの末尾に [segment] を差し込む（NasSync）。
 *   フォルダ：選んだフォルダの下に [segment] のフォルダを差し込む（FolderSync）。
 *
 * 通常版の [segment] は空で、同期先の形は従来と一切変わらない。開発版は
 * 階層が空の状態から始める：以前に共有の置き場所へ書いた開発版のデータは
 * そのまま残り（通常版側の置き場所になる）、開発版は自分の階層へ
 * 端末側のファイルを改めて送り直す。端末側のファイルは消えない。
 */
object SyncSpace {
    /** 開発版が差し込む階層名 */
    const val DEV_SEGMENT = "mgba-dev"

    /** 開発版のパッケージかどうか */
    fun isDev(context: Context): Boolean = context.packageName.endsWith(".dev")

    /** 同期先に差し込む階層名。通常版は ""（従来どおりの置き場所） */
    fun segment(context: Context): String = if (isDev(context)) DEV_SEGMENT else ""

    /** 「/」区切りのパスへ階層名を末尾に差し込む */
    fun joinPath(base: String, segment: String): String {
        if (segment.isEmpty()) return base
        return listOf(base, segment).filter { it.isNotEmpty() }.joinToString("/")
    }
}
