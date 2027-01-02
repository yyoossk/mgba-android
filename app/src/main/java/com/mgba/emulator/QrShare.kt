package com.mgba.emulator

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * QR コードで他の端末の mGBA アプリへデータを渡すための変換と受け渡し。
 *   対象は同期の分類のうちセーブ（saves）・チート（cheats）・設定（settings＝
 *   shared_prefs の game_*.xml）の 3 分類で、置き場所も同期の受け取りと同じ。
 *   形：対象ファイルを 1 つのアーカイブにまとめ、圧縮し、全体の SHA-256 を
 *   付けて Base64 化したものを複数枚の QR に分ける。各 QR は
 *   「mgbaqr:<版>:<セッション>:<通し番号>/<総数>:<全体ハッシュ>:<断片>」。
 *   セッションは全体ハッシュの先頭 8 文字で、別々の送信の断片が混ざらない。
 *   受け側は全枚そろったあと、結合 → ハッシュ照合 → 展開 → 中身の検証を
 *   全て通ったときだけ取り込む（壊れた・関係ない QR では何も取り込まない）。
 */
object QrShare {
    /** データ形式の版（ヘッダーとアーカイブの両方に持つ） */
    const val FORMAT_VERSION = 1
    const val PREFIX = "mgbaqr:"

    private const val MAGIC = "MGQ1"

    /** 1 枚の QR に入れる断片の文字数（カメラで読みやすい大きさに抑える） */
    const val CHUNK_CHARS = 900

    /**
     * 展開後の上限（壊れた・細工されたデータで膨らまないための歯止め）。
     * QR は 1 枚 900 文字のため、圧縮後がこの上限近くになる送信でも
     * 数万枚規模の読み取りが必要で、正規の共有（セーブ・チート・設定）は
     * 桁違いに小さい。受け側のヒープで展開し切れる大きさに抑える。
     */
    private const val MAX_ARCHIVE_BYTES = 64 * 1024 * 1024
    private const val MAX_ENTRIES = 10000

    /** 対象の分類（同期の分類と同じ 3 つ。並びはアーカイブ内の分類番号の順） */
    val FOLDERS = listOf(SyncState.FOLDER_SAVES, SyncExtra.FOLDER_CHEATS, SyncState.FOLDER_SETTINGS)

    data class Entry(val folder: String, val name: String, val data: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is Entry && folder == other.folder && name == other.name && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * (31 * folder.hashCode() + name.hashCode()) + data.contentHashCode()
    }

    private fun folderCode(folder: String): Int = FOLDERS.indexOf(folder)

    private fun codeFolder(code: Int): String? = FOLDERS.getOrNull(code)

    // ---- アーカイブ（形式：MGQ1、版、件数、[分類番号、名前長、名前、データ長、データ]…） ----

    fun buildArchive(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
        out.write(FORMAT_VERSION)
        writeU16(out, entries.size)
        for (e in entries) {
            val code = folderCode(e.folder)
            require(code >= 0) { "unknown folder: ${e.folder}" }
            out.write(code)
            val nameBytes = e.name.toByteArray(Charsets.UTF_8)
            writeU16(out, nameBytes.size)
            out.write(nameBytes)
            writeU32(out, e.data.size)
            out.write(e.data)
        }
        return out.toByteArray()
    }

    /** アーカイブの解析。形が違う・名前が分類の形に合わない・途中で切れている場合は null */
    fun parseArchive(bytes: ByteArray): List<Entry>? {
        if (bytes.size < 7) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != MAGIC) return null
        if (bytes[4].toInt() != FORMAT_VERSION) return null
        var pos = 5
        val count = readU16(bytes, pos) ?: return null
        pos += 2
        if (count > MAX_ENTRIES) return null
        val out = ArrayList<Entry>(count)
        val seen = HashSet<String>()
        repeat(count) {
            if (pos + 3 > bytes.size) return null
            val folder = codeFolder(bytes[pos].toInt()) ?: return null
            pos += 1
            val nameLen = readU16(bytes, pos) ?: return null
            pos += 2
            if (nameLen <= 0 || pos + nameLen > bytes.size) return null
            val name = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes, pos, nameLen)).toString()
            } catch (e: Exception) {
                return null
            }
            pos += nameLen
            if (!nameFits(folder, name)) return null
            if (!seen.add("$folder/$name")) return null
            if (pos + 4 > bytes.size) return null
            val dataLen = readU32(bytes, pos) ?: return null
            pos += 4
            if (dataLen < 0 || dataLen > MAX_ARCHIVE_BYTES || pos + dataLen > bytes.size) return null
            out += Entry(folder, name, bytes.copyOfRange(pos, pos + dataLen))
            pos += dataLen
        }
        if (pos != bytes.size) return null
        return out
    }

    /**
     * 受け取るファイル名が、その分類のファイルの形をしているか。
     * 区切り文字を含む名前（入れ子のパスとして解釈される）や一時ファイルは受けない。
     * 同期の受け取り側の絞り込み（SyncState.remoteNameFits と同じ考え方）にそろえる。
     */
    fun nameFits(folder: String, name: String): Boolean {
        if (name.isEmpty() || name.startsWith(".") || '/' in name || '\\' in name) return false
        if (SyncState.isTempName(name) || SyncMeta.isSidecar(name) || SyncMeta.isBlockMap(name)) return false
        return when (folder) {
            SyncState.FOLDER_SAVES -> SyncState.remoteNameFits(SyncState.FOLDER_SAVES, name)
            SyncExtra.FOLDER_CHEATS -> name.endsWith(".cheats")
            SyncState.FOLDER_SETTINGS -> name.startsWith("game_") && name.endsWith(".xml")
            else -> false
        }
    }

    // ---- 圧縮とハッシュ ----

    fun compress(data: ByteArray): ByteArray {
        val def = Deflater(Deflater.BEST_COMPRESSION)
        def.setInput(data)
        def.finish()
        val out = ByteArrayOutputStream(data.size / 2 + 64)
        val buf = ByteArray(64 * 1024)
        while (!def.finished()) {
            val n = def.deflate(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        def.end()
        return out.toByteArray()
    }

    /** 展開。大きさが上限を超える・途中で壊れている・メモリが足りない場合は null */
    fun decompress(data: ByteArray, maxSize: Int = MAX_ARCHIVE_BYTES): ByteArray? {
        // 圧縮側の事前判定：送信側（compress）の出力は、展開後が上限以下なら
        // 圧縮後も上限＋わずかな形式上の膨らみ以下に収まる。それを超える入力は
        // 展開しても上限以下にはならないため、展開を始める前に弾く
        // （膨らみの余裕は Deflate のブロック形式分として上限の 1%＋64KB を見る）
        if (data.size > maxSize + maxSize / 100 + 64 * 1024) return null
        val inf = Inflater()
        inf.setInput(data)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) return null
                } else {
                    // 書き込んでから判定すると、内部バッファの倍増で上限を
                    // 大きく超えた分までヒープを圧迫するため、書く前に判定する
                    if (n > maxSize - out.size()) return null
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } catch (e: Throwable) {
            // OutOfMemoryError（Error で Exception ではない）も「展開の失敗」
            // として扱い、プロセス終了に直行させない
            return null
        } finally {
            inf.end()
        }
    }

    fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    // ---- 分割（送信側） ----

    /** エントリ一覧 → QR に入れる文字列の一覧（1 件も無い場合は空） */
    fun encode(entries: List<Entry>): List<String> {
        if (entries.isEmpty()) return emptyList()
        val archive = buildArchive(entries)
        val hash = sha256Hex(archive)
        val session = hash.substring(0, 8)
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(compress(archive))
        val chunks = b64.chunked(CHUNK_CHARS)
        val total = chunks.size
        return chunks.mapIndexed { i, part ->
            "$PREFIX$FORMAT_VERSION:$session:${i + 1}/$total:$hash:$part"
        }
    }

    /** QR 共有のコードかどうか（接頭辞だけの判定。取り込みの可否は Assembler が決める） */
    fun isShareCode(text: String): Boolean = text.startsWith(PREFIX)

    // ---- 再結合（受信側） ----

    /**
     * 断片の収集。同じセッション・総数・ハッシュの断片だけをそろえる。
     * 別の送信の断片が来たら、それまでの分は捨てて新しい送信として集め直す。
     */
    class Assembler {
        private var session: String? = null
        private var total: Int = 0
        private var hash: String? = null
        private val parts = HashMap<Int, String>()

        val received: Int get() = parts.size
        val expected: Int get() = total
        val active: Boolean get() = total > 0

        fun reset() {
            session = null
            total = 0
            hash = null
            parts.clear()
        }

        /**
         * 1 枚分を受け入れる。受け入れたら true（既に持っている断片の再読みも true）。
         * 形が違う・版が違う・値の範囲がおかしい場合は false で、何も変えない。
         */
        fun add(text: String): Boolean {
            if (!text.startsWith(PREFIX)) return false
            val fields = text.substring(PREFIX.length).split(":")
            if (fields.size != 5) return false
            if (fields[0] != FORMAT_VERSION.toString()) return false
            val ses = fields[1]
            if (ses.length != 8 || !ses.all { it in '0'..'9' || it in 'a'..'f' }) return false
            val posFields = fields[2].split("/")
            if (posFields.size != 2) return false
            val index = posFields[0].toIntOrNull() ?: return false
            val count = posFields[1].toIntOrNull() ?: return false
            // 総数の上限は送信側が出し得る枚数（大きなセーブでは数万枚になる）
            // より大きく取る。形の検証はセッション・ハッシュの一致が担うため、
            // 上限で弾くと正規の送信まで受けられなくなる
            if (count < 1 || count > 999999 || index < 1 || index > count) return false
            val h = fields[3]
            if (h.length != 64 || !h.all { it in '0'..'9' || it in 'a'..'f' }) return false
            if (!h.startsWith(ses)) return false
            val part = fields[4]
            if (part.isEmpty() || part.length > CHUNK_CHARS) return false
            if (!part.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) return false
            if (session != ses || total != count || hash != h) {
                reset()
                session = ses
                total = count
                hash = h
            }
            parts[index] = part
            return true
        }

        fun isComplete(): Boolean = total > 0 && parts.size == total

        /**
         * 全枚そろった分の検証と取り出し。
         * 結合 → Base64 復号 → ハッシュ照合（アーカイブに対して）→ 展開 → 解析。
         * どれか 1 つでも通らなければ null（呼び出し側は何も取り込まない）。
         */
        fun assemble(): List<Entry>? {
            if (!isComplete()) return null
            val joined = StringBuilder()
            for (i in 1..total) joined.append(parts[i] ?: return null)
            val packed = try {
                Base64.getUrlDecoder().decode(joined.toString())
            } catch (e: Throwable) {
                // 形式違いに加え、復号時のメモリ不足も「検証の失敗」として扱う
                return null
            }
            val archive = decompress(packed) ?: return null
            if (sha256Hex(archive) != hash) return null
            return try {
                parseArchive(archive)
            } catch (e: Throwable) {
                // 解析時の項目コピーでメモリ不足になっても異常終了させない
                null
            }
        }
    }

    // ---- 端末側の収集と取り込み（同期の分類・置き場所にそろえる） ----

    /** 分類の端末側フォルダ（同期の localDir と同じ置き場所） */
    fun localDir(context: Context, folder: String): File = when (folder) {
        SyncState.FOLDER_SETTINGS -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> UserData.dir(context, folder)
    }

    /** 同期が対象にする名前か（隠し・一時・サイドカー・ブロックマップ・再開用は除く） */
    private fun syncableName(name: String): Boolean =
        !name.startsWith(".") && !SyncState.isTempName(name) && !SyncMeta.isSidecar(name) &&
            !SyncMeta.isBlockMap(name) && !name.endsWith(".ssresume")

    /**
     * 共有する中身を集める。
     * romName が null でないときはそのゲーム分だけ（分類ごとの属し方は
     * SyncState.belongsToGame と同じ）、null のときは全ゲーム分
     * （設定は game_*.xml だけ、という同期の絞り込みにそろえる）。
     * 設定 XML は、同期の送信側と同じく未反映の書き込みを出し切ってから読む。
     */
    fun collect(context: Context, romName: String?, categories: Set<String>): List<Entry> {
        val store = if (romName != null) RomStore(context) else null
        val ex = if (store != null && romName != null) {
            SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
        } else null
        if (SyncState.FOLDER_SETTINGS in categories) SyncState.flushSettingsWrites(context)
        val out = ArrayList<Entry>()
        for (folder in FOLDERS) {
            if (folder !in categories) continue
            val dir = localDir(context, folder)
            val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile }
            for (f in files) {
                val take = if (ex != null) {
                    SyncState.belongsToGame(folder, f.name, ex)
                } else {
                    syncableName(f.name) &&
                        (folder != SyncState.FOLDER_SETTINGS || (f.name.startsWith("game_") && f.name.endsWith(".xml")))
                }
                // 受け側の門番（nameFits）を通らない名前は、送っても取り込まれない
                // ため、集める時点で落として「送った分は届く」形にそろえる
                if (!take || !nameFits(folder, f.name)) continue
                val data = runCatching { f.readBytes() }.getOrNull() ?: continue
                out += Entry(folder, f.name, data)
            }
        }
        return out
    }

    // ---- ゲーム別設定 XML の型検証（QR・同期の取り込み共通の歯止め） ----

    /** 設定 XML の 1 項目（タグ名＝型、名前、値。set は値を改行区切りで持つ） */
    private data class SettingEntry(val tag: String, val name: String, val value: String)

    /**
     * [parseSettingsXml] の結果。entries は検証を通った項目だけ。
     * droppedInvalid は、検証を通らず落とした項目（値の形が悪い・value 属性が
     * 無い・未知タグ・名前の無い項目）が元の文書にあったかどうかで、呼び出し側が
     * 「落とした分を消した形へ書き直す必要がある」ことを知るために持つ。
     */
    private data class ParsedSettings(
        val entries: LinkedHashMap<String, SettingEntry>,
        val droppedInvalid: Boolean
    )

    /**
     * プリミティブ項目の value 属性が、そのタグの値として妥当か
     * （Android 側の読み＝XmlUtils.readThisPrimitiveValueXml の契約に合わせる：
     * 数値タグは Java の数値化が通る形だけ＝数値化できない値と桁あふれは不可、
     * 真偽値はアプリが書き出す "true"／"false" の形だけ）。
     * 設定バックアップの SettingsBackup.parseEntry が数値の整数性と範囲を
     * 検証しているのと同じ歯止めを、XML の文字列値に対して行う。
     */
    private fun primitiveValueValid(tag: String, value: String): Boolean = when (tag) {
        "int" -> runCatching { Integer.parseInt(value) }.isSuccess
        "long" -> runCatching { java.lang.Long.parseLong(value) }.isSuccess
        "float" -> runCatching { java.lang.Float.parseFloat(value) }.isSuccess
        "double" -> runCatching { java.lang.Double.parseDouble(value) }.isSuccess
        "boolean" -> value == "true" || value == "false"
        else -> false
    }

    @Volatile private var gameKeyTypes: Map<String, String>? = null

    /**
     * ゲーム別設定の項目本来の型（設定バックアップの SettingsBackup.expectedType と
     * 同じ規則：定義 XML prefs_game が正本で、スイッチは真偽値、一覧と文字入力は
     * 文字列、複数選択は文字列の組。定義に出ないキーのうちアプリが決まった型で
     * 読み書きするものは、読み書き側の実コードに合わせて補う）。
     * 型タグは s=文字列 i=整数 l=長い整数 f=小数 b=真偽 ss=文字列の組。
     * 型の決まらないキーは null（手当てしない＝そのまま残す）。
     */
    private fun gameExpectedType(context: Context, key: String): String? {
        val types = gameKeyTypes ?: run {
            val out = HashMap<String, String>()
            runCatching {
                val parser = context.resources.getXml(R.xml.prefs_game)
                var event = parser.eventType
                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                        val type = when (parser.name) {
                            "SwitchPreferenceCompat", "SwitchPreference", "CheckBoxPreference" -> "b"
                            "ListPreference", "EditTextPreference" -> "s"
                            "MultiSelectListPreference" -> "ss"
                            else -> null
                        }
                        val k = parser.getAttributeValue("http://schemas.android.com/apk/res-auto", "key")
                        if (type != null && k != null) out[k] = type
                    }
                    event = parser.next()
                }
            }
            gameKeyTypes = out
            out
        }
        types[key]?.let { return it }
        // ラウンド5 D2: ゲーム側プログラムキー（SettingsBackup.expectedType の
        // game_* ブロックと一致させる。読み書き側の実コード＝EmulatorActivity の
        // stateSlot／compatMode／lastScript／mposId／recommendAsked と
        // Shell の shellGba／shellGb に合わせる）
        when (key) {
            "stateSlot" -> return "i"
            "compatMode", "lastScript", "mposId", "shellGba", "shellGb" -> return "s"
            "recommendAsked" -> return "b"
        }
        return when {
            key == "padProfiles" || key == "padSeeded" -> "ss"
            key == "customBorder" || key == "panelDisplay" -> "s"
            key.startsWith("key_") || key.startsWith("kp_") || key.startsWith("kpn_") -> "s"
            else -> null
        }
    }

    /** 設定 XML のタグ名を、型タグ（s/i/l/f/b/ss）へ変える */
    private fun tagType(tag: String): String = when (tag) {
        "string" -> "s"
        "set" -> "ss"
        "int" -> "i"
        "long" -> "l"
        "float" -> "f"
        "boolean" -> "b"
        else -> tag
    }

    /**
     * SharedPreferences 形式の XML を項目の一覧として読む（<map> が無ければ null）。
     * 値の妥当性まで見る：数値化できない／桁あふれのプリミティブ値、value 属性の
     * 無いプリミティブ項目、未知タグ、名前の無い項目は項目として数えず、
     * 落としたことがあれば [ParsedSettings.droppedInvalid] で知らせる。
     * これらが残ると Android 側の読み（XmlUtils）が例外になり、そのファイル全体が
     * 空として扱われて正しい項目まで失われるため、タグの型だけでなく値も検証する
     * （SyncState 側の複製パーサと挙動をそろえる）。
     */
    private fun parseSettingsXml(bytes: ByteArray): ParsedSettings? = runCatching {
        val parser = android.util.Xml.newPullParser()
        parser.setInput(bytes.inputStream(), "utf-8")
        val out = LinkedHashMap<String, SettingEntry>()
        var mapSeen = false
        var dropped = false
        var event = parser.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                when (parser.name) {
                    "map" -> mapSeen = true
                    "string" -> {
                        val n = parser.getAttributeValue(null, "name")
                        val v = parser.nextText()
                        if (n != null) out[n] = SettingEntry("string", n, v) else dropped = true
                    }
                    "set" -> {
                        val n = parser.getAttributeValue(null, "name")
                        val items = ArrayList<String>()
                        var docEnded = false
                        var e2 = parser.next()
                        while (!(e2 == org.xmlpull.v1.XmlPullParser.END_TAG && parser.name == "set")) {
                            if (e2 == org.xmlpull.v1.XmlPullParser.START_TAG) {
                                when (parser.name) {
                                    "string" -> items += parser.nextText()
                                    // ラウンド5 D3／ラウンド6 D1: set の子は
                                    // <string> のみを妥当とする。Android 側の
                                    // 読み（XmlUtils.readThisSetXml）は子の型を
                                    // 問わず各子を readThisValueXml で読み、その
                                    // 戻り値を要素として加えるため、値が妥当な
                                    // プリミティブ子でも Integer 等の非文字列
                                    // 要素が集合に入り、要素を String として
                                    // 反復する読み（padProfiles 等）で
                                    // ClassCastException になる。数値化できない
                                    // 子はファイル全体が読めなくなる形でもある。
                                    // よって非文字列の子は値の妥当性によらず
                                    // 不正として落とし、落としたことを
                                    // droppedInvalid で知らせる。
                                    "int", "long", "float", "double", "boolean" -> dropped = true
                                    // 入れ子の set も非文字列の子として不正で
                                    // あり、中身ごと読み飛ばす（中の string が
                                    // 外側の要素として取り込まれないようにし、
                                    // 入れ子の終了タグで外側の set が閉じたと
                                    // 誤認しないようにする）
                                    "set" -> {
                                        dropped = true
                                        var depth = 1
                                        var e3 = parser.next()
                                        while (e3 != org.xmlpull.v1.XmlPullParser.END_DOCUMENT && depth > 0) {
                                            if (e3 == org.xmlpull.v1.XmlPullParser.START_TAG) depth++
                                            else if (e3 == org.xmlpull.v1.XmlPullParser.END_TAG) depth--
                                            if (depth == 0) break
                                            e3 = parser.next()
                                        }
                                        if (e3 == org.xmlpull.v1.XmlPullParser.END_DOCUMENT) docEnded = true
                                    }
                                    else -> {
                                        // 未知タグの子も全体が読めなくなる形の
                                        // ため落とす。中身ごと読み飛ばし、中の
                                        // string が外側の要素として取り込まれ
                                        // ないようにする
                                        dropped = true
                                        var depth = 1
                                        var e3 = parser.next()
                                        while (e3 != org.xmlpull.v1.XmlPullParser.END_DOCUMENT && depth > 0) {
                                            if (e3 == org.xmlpull.v1.XmlPullParser.START_TAG) depth++
                                            else if (e3 == org.xmlpull.v1.XmlPullParser.END_TAG) depth--
                                            if (depth == 0) break
                                            e3 = parser.next()
                                        }
                                        if (e3 == org.xmlpull.v1.XmlPullParser.END_DOCUMENT) docEnded = true
                                    }
                                }
                            }
                            if (e2 == org.xmlpull.v1.XmlPullParser.END_DOCUMENT || docEnded) break
                            e2 = parser.next()
                        }
                        // 子が全て落ちても集合の項目自体は空の集合として残す
                        // （項目ごと消すのではなく、不正な子だけを落とす）
                        if (n != null) out[n] = SettingEntry("set", n, items.joinToString("\n")) else dropped = true
                    }
                    "int", "long", "float", "double", "boolean" -> {
                        val n = parser.getAttributeValue(null, "name")
                        val v = parser.getAttributeValue(null, "value")
                        if (n != null && v != null && primitiveValueValid(parser.name, v)) {
                            out[n] = SettingEntry(parser.name, n, v)
                        } else {
                            dropped = true
                        }
                    }
                    else -> {
                        // 未知タグは Android 側では「Unknown tag」で全体が読めなく
                        // なるため、項目として数えず、中身ごと読み飛ばして落とす
                        dropped = true
                        var depth = 1
                        var e2 = parser.next()
                        while (e2 != org.xmlpull.v1.XmlPullParser.END_DOCUMENT && depth > 0) {
                            if (e2 == org.xmlpull.v1.XmlPullParser.START_TAG) depth++
                            else if (e2 == org.xmlpull.v1.XmlPullParser.END_TAG) depth--
                            if (depth == 0) break
                            e2 = parser.next()
                        }
                    }
                }
            }
            event = parser.next()
        }
        if (mapSeen) ParsedSettings(out, dropped) else null
    }.getOrNull()

    private fun escapeXmlText(s: String): String = buildString {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            else -> append(c)
        }
    }

    private fun escapeXmlAttr(s: String): String = buildString {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            '"' -> append("&quot;"); '\'' -> append("&apos;")
            else -> append(c)
        }
    }

    /** [parseSettingsXml] で読んだ項目を、SharedPreferences 形式の XML として書く */
    private fun writeSettingsXml(entries: Collection<SettingEntry>): ByteArray {
        val sb = StringBuilder()
        sb.append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n")
        for (e in entries) {
            when (e.tag) {
                "string" -> sb.append("    <string name=\"").append(escapeXmlAttr(e.name)).append("\">")
                    .append(escapeXmlText(e.value)).append("</string>\n")
                "set" -> {
                    sb.append("    <set name=\"").append(escapeXmlAttr(e.name)).append("\">\n")
                    if (e.value.isNotEmpty()) {
                        for (item in e.value.split("\n")) {
                            sb.append("        <string>").append(escapeXmlText(item)).append("</string>\n")
                        }
                    }
                    sb.append("    </set>\n")
                }
                else -> sb.append("    <").append(e.tag).append(" name=\"").append(escapeXmlAttr(e.name))
                    .append("\" value=\"").append(escapeXmlAttr(e.value)).append("\" />\n")
            }
        }
        sb.append("</map>\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * ゲーム別設定 XML の検証（設定バックアップの apply と同じ歯止め）：
     * 項目本来の型と違う型の項目は落とす。型違いの値が shared_prefs に入ると、
     * ゲーム個別設定画面（AndroidX の読み）が ClassCastException で落ち続け、
     * 設定画面からは直せなくなるため。型の決まらないキーはそのまま残す。
     * これに加え、[parseSettingsXml] の時点で値の妥当性を通らなかった項目
     * （数値化できない／桁あふれの値、value 属性なし、未知タグ等）も落とす。
     * そちらは Android 側の読み自体が例外になりファイル全体が空として扱われる
     * ためで、正しい項目は従来どおり残す。
     * 設定ファイルの形をしていない（<map> が無い）場合は null。
     * 落とす項目が無ければ元のバイト列をそのまま返す。
     */
    fun sanitizeGameSettingsXml(context: Context, data: ByteArray): ByteArray? {
        val parsed = parseSettingsXml(data) ?: return null
        val entries = parsed.entries
        val kept = entries.values.filter { e ->
            val expected = gameExpectedType(context, e.name)
            expected == null || tagType(e.tag) == expected
        }
        // 型違いで落とす項目も、パース時に値の妥当性で落とした項目も無ければ、
        // 従来どおり元のバイト列をそのまま返す（正規の設定ファイルは不変）
        if (!parsed.droppedInvalid && kept.size == entries.size) return data
        return writeSettingsXml(kept)
    }

    /**
     * 端末側に置かれたゲーム別設定ファイルへ [sanitizeGameSettingsXml] を適用する
     * （同期の受け取り側用）。形をしていないファイルはそのままにする
     * （同期の端末固有キーの統合と同じ扱い）。
     */
    fun sanitizeGameSettingsFile(context: Context, target: File) {
        runCatching {
            val orig = target.readBytes()
            val clean = sanitizeGameSettingsXml(context, orig) ?: return@runCatching
            if (!clean.contentEquals(orig)) target.writeBytes(clean)
        }
    }

    /**
     * 取り込み：分類ごとの置き場所へ、検証付き書き込み（FolderSave.writeVerifiedFile）
     * で置く。書けた件数を返す。
     * 設定（game_*.xml）は、中身を検証してから置く（型違いの項目は落とし、
     * 設定ファイルの形をしていないものは取り込まない）。
     */
    fun importEntries(context: Context, entries: List<Entry>): Int {
        var done = 0
        for (e in entries) {
            if (!nameFits(e.folder, e.name)) continue
            val data = if (e.folder == SyncState.FOLDER_SETTINGS) {
                sanitizeGameSettingsXml(context, e.data) ?: continue
            } else e.data
            val dir = localDir(context, e.folder)
            val target = File(dir, e.name)
            if (FolderSave.writeVerifiedFile(target, data)) done++
        }
        return done
    }

    private fun writeU16(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun readU16(bytes: ByteArray, pos: Int): Int? {
        if (pos + 2 > bytes.size) return null
        return ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
    }

    private fun readU32(bytes: ByteArray, pos: Int): Int? {
        if (pos + 4 > bytes.size) return null
        return ((bytes[pos].toInt() and 0xFF) shl 24) or ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
            ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
    }
}
