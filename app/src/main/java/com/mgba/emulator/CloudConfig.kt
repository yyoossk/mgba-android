package com.mgba.emulator

/**
 * Google ドライブ同期の「登録情報」を 1 か所にまとめたもの。
 *
 * ドライブの API は、Google Cloud Console に登録された Android の OAuth クライアントが
 * 無いと呼べない（サイドロードしたアプリでも同じ）。登録に必要な値は次の 2 つで、
 * どちらもこのアプリについて確定している：
 *   ・パッケージ名: [PACKAGE_NAME]
 *   ・署名証明書の SHA-1: [SIGNING_SHA1]
 *     （リポジトリの app/update-signing.keystore の証明書。CI のビルドは assembleDebug を
 *       この鍵で署名するので、公開されている APK もこの証明書で署名されている。
 *       確認コマンド: keytool -list -v -keystore app/update-signing.keystore
 *                     -storepass android -alias mgba）
 *
 * コード側にクライアント ID の文字列は要らない。Android の OAuth クライアントは
 * パッケージ名と署名証明書で照合されるため、登録さえ済めば [CloudSync] の
 * サインインがそのまま通る。開発版（applicationIdSuffix ".dev"）はパッケージ名が
 * 違うので、使うなら別にもう 1 件、同じ SHA-1 で登録が要る。
 */
object CloudConfig {
    const val PACKAGE_NAME = "com.mgba.emulator"
    const val SIGNING_SHA1 = "5F:36:79:A2:E4:27:18:DD:B8:36:04:F3:0A:A4:B5:8E:55:40:7D:11"

    /** このアプリ専用の置き場所（アプリデータフォルダ）だけを読む・書くスコープ */
    const val SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

    /**
     * アプリが作った・開いたファイルだけを扱うスコープ（項目40のセーブ共有用）。
     * アプリデータフォルダの中身は共有リンクの対象にできないため、共有は
     * このスコープで見えるフォルダへコピーを置いて行う。ドライブ全体を
     * 読むスコープ（drive / drive.readonly）は要求しない。
     */
    const val SCOPE_FILE = "https://www.googleapis.com/auth/drive.file"
}
