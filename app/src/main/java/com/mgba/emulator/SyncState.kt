package com.mgba.emulator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * クラウド同期（CloudSync）と NAS 同期（NasSync）で共用する「同期の記録」。
 *
 * 置き場所は専用の SharedPreferences（"sync_state"）。中身は 3 種類：
 *   1. 合意時刻：ファイルごとに「前回の同期で両側が一致した更新時刻」。
 *      これがあると、次回の同期で「端末だけ変わった／同期先だけ変わった／
 *      両方変わった（競合）」を見分けられる。記録が無いファイルは従来どおり
 *      時刻の直接比べで決める（初回の同期は競合にならない）。
 *   2. 未解決の競合：両方変わったファイルの控え。同期ではそのファイルを
 *      飛ばして両側とも触らず、次にライブラリが表示されたときに
 *      どちらを残すか利用者に選んでもらう（SyncUi）。
 *   3. 同期から外すゲーム：ゲームごとに、そのゲームのセーブ・ステート・
 *      設定ファイルを同期対象から外す指定（保存キーと設定ファイル名の対）。
 *
 * 時刻の比べ方のゆるみは両エンジンと同じ 2 秒。
 */
object SyncState {
    const val BACKEND_CLOUD = "cloud"
    const val BACKEND_NAS = "nas"
    /** フォルダ同期（項目25）。SyncMeta の提供者キーとしても同じ文字列を使う */
    const val BACKEND_FOLDER = "folder"

    const val FOLDER_SAVES = "saves"
    const val FOLDER_STATES = "states"
    const val FOLDER_SETTINGS = "settings"

    /** 同期対象のフォルダ（クラウド・NAS で共通の 3 分類） */
    val FOLDERS = listOf(FOLDER_SAVES, FOLDER_STATES, FOLDER_SETTINGS)

    /**
     * 一時ファイルの名前か（3 方式共通の線引き）。大文字小文字を区別しない。
     * ".mgbatmp" は後継の ".mgbatmp2" も含むように「含む」で判定し、
     * ".tmp" は ".sav.tmp" のような二重拡張子も拾う。
     */
    fun isTempName(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".beforesync") || n.contains(".mgbatmp") || n.endsWith(".tmp")
    }

    /**
     * 残った一時ファイルの掃除：1 時間以上前に作られた一時ファイルを消す
     * （作りかけの転送が今まさに走っている可能性がある新しいものは触らない）。
     */
    fun cleanupStaleTemps(dir: File, now: Long = System.currentTimeMillis()) {
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (f in files) {
            if (f.isFile && isTempName(f.name) && now - f.lastModified() > 3600_000L) {
                runCatching { f.delete() }
            }
        }
    }

    private const val PREFS = "sync_state"
    private const val TOLERANCE_MS = 2000L

    /** 端末名サイドカーの接尾辞（SyncMeta と同じ文字列） */
    private const val SIDECAR_SUFFIX = ".mgba-meta.json"

    /**
     * このプロセスが始まった時刻（この object が最初に触られた時刻で近似する）。
     * 起動直後は認可やネットワークの準備ができていないことがあるため、その間の
     * 失敗は「準備不足かもしれない」として、少し置いてからの試し直しの対象にする。
     */
    @Volatile var processStartedAt: Long = System.currentTimeMillis()

    /** 起動直後とみなす幅 */
    const val COLD_WINDOW_MS = 120_000L

    /** 起動直後の失敗を試し直すまでの待ち時間 */
    const val COLD_SETTLE_MS = 20_000L

    /** いまが起動直後の幅の中かどうか */
    fun inColdWindow(): Boolean = System.currentTimeMillis() - processStartedAt < COLD_WINDOW_MS

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun id(folder: String, name: String) = "$folder/$name"

    /** 記録の形式の版（1＝現在の形。形式を変えるときはここを上げて移行処理を足す） */
    private const val SCHEMA_VERSION = 1
    private const val KEY_SCHEMA = "schema_version"

    /** 形式の版の控えを残す（無ければ現在の版として記録するだけ。移行の入口） */
    @Synchronized
    fun migrateIfNeeded(context: Context) {
        runCatching {
            val p = prefs(context)
            if (!p.contains(KEY_SCHEMA)) p.edit().putInt(KEY_SCHEMA, SCHEMA_VERSION).apply()
        }
    }

    /** 型の違う値が入っていても落ちない getString（外部から書かれた場合の備え） */
    private fun getStr(context: Context, key: String): String? =
        runCatching { prefs(context).getString(key, null) }.getOrNull()

    /**
     * 解釈できなかった記録の原文の退避。壊れた JSON を黙って「空」として
     * 扱って次の書き込みで喪失を確定させないため、原文を別キーへ残してから
     * 空として読む（復旧の材料。同じ原文は 1 回だけ残す）。
     */
    private fun stashCorrupt(context: Context, key: String, raw: String) {
        runCatching {
            val p = prefs(context)
            val ck = "corrupt_$key"
            if (runCatching { p.getString(ck, null) }.getOrNull() != raw) {
                p.edit().putString(ck, raw).apply()
            }
        }
    }

    // ---- 記録の解析済みの控え（F-466） ----
    // 合意・分かれた合意・墓標・競合・除外の記録は、呼び出しのたびに保存文字列
    // 全体を解析し直していたため、ファイル数が増えると 1 回の同期の処理量が
    // 二乗になっていた。保存文字列と一致する間だけ、解析済みのものを使い回す。
    // 書き込みは writeObject / writeArray 経由で控えも一緒に更新する。
    // 外部（CloudAccounts 等）が保存先を直接書き換えた場合は、文字列の
    // 不一致で控えが自動的に捨てられるので、古い解析結果が残ることはない。
    private val objCache = HashMap<String, Pair<String?, JSONObject>>()
    private val arrCache = HashMap<String, Pair<String?, JSONArray>>()

    @Synchronized
    private fun readObject(context: Context, key: String): JSONObject {
        val raw = getStr(context, key)
        val hit = objCache[key]
        if (hit != null && hit.first == raw) return hit.second
        val parsed = if (raw == null) JSONObject() else runCatching { JSONObject(raw) }
            .getOrElse { stashCorrupt(context, key, raw); JSONObject() }
        objCache[key] = raw to parsed
        return parsed
    }

    @Synchronized
    private fun readArrayRaw(context: Context, key: String): JSONArray {
        val raw = getStr(context, key)
        val hit = arrCache[key]
        if (hit != null && hit.first == raw) return hit.second
        val parsed = if (raw == null) JSONArray() else runCatching { JSONArray(raw) }
            .getOrElse { stashCorrupt(context, key, raw); JSONArray() }
        arrCache[key] = raw to parsed
        return parsed
    }

    /** 記録オブジェクトを保存し、解析済みの控えも同じものへ更新する */
    @Synchronized
    private fun writeObject(context: Context, key: String, obj: JSONObject) {
        val s = obj.toString()
        prefs(context).edit().putString(key, s).apply()
        objCache[key] = s to obj
    }

    /** 記録の配列を保存し、解析済みの控えも同じものへ更新する */
    @Synchronized
    private fun writeArray(context: Context, key: String, arr: JSONArray) {
        val s = arr.toString()
        prefs(context).edit().putString(key, s).apply()
        arrCache[key] = s to arr
    }

    /** 確定書きのたびに増える控えのキー（[flushRecords] 用） */
    private const val KEY_FLUSH_SEQ = "flush_seq"

    // ---- 確定（commit）の分類（D3） ----
    // 記録の種類ごとに「プロセス終了で失われてはいけないか」と「同期書き出しが
    // 要るか」を分ける：
    // ・sync_state 自身の記録（合意時刻・合意指紋・競合・除外・墓標・分かれた
    //   合意）は、失うと同期済みが未同期に戻る／競合の控えが消えるため、
    //   同期の実行の最後に [flushRecords] の commit() で確定させるのが
    //   真に同期が必要な分。呼び出しは同期エンジンの実行スレッドから
    //   実行ごとに 1 回だけで、そちらは変えない。
    // ・設定 XML（game_*.xml）は生きた SharedPreferences ファイルで、その
    //   書き込み自体の永続化は書き手の apply()（Android の非同期書き出し）が
    //   担う。[flushSettingsWrites] の役割は永続化ではなく「判定・写しが
    //   最新のバイト列を読む」ための出し切りで、バイト列そのものを送る
    //   経路（同期エンジン・QR の写し取り。いずれも裏スレッド）では同期版が
    //   要るが、起動前の注意のような UI スレッド上の助言判定では待つ必要が
    //   無いため、[requestFlushSettingsWrites] の非同期版を使う。判定は
    //   その時点でディスクにある版で行い、未反映だった変更は次の同期・
    //   次の起動判定で拾われる（ここで待たなくても失われる記録はない）。

    /** [requestFlushSettingsWrites] 用の裏スレッド（UI スレッドで commit() を待たないため） */
    private val settingsFlushExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "sync-settings-flush").apply { isDaemon = true }
    }

    /** 非同期の出し切りが既に積まれているか（依頼の積み重ね防止） */
    private val settingsFlushQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * このプロセスに残っている SharedPreferences の未反映の書き込み
     * （apply() の非同期のディスク書き出し）を出し切らせる。設定 XML は
     * 生きた SharedPreferences ファイルで、プレイ中の書き込みの反映が
     * 遅れたまま同期が写しを取ると、古いバイト列が送られ、記録した指紋が
     * 判定時の実物と食い違ったままになる（2026-12-29 の調査で歯止めが
     * 無いことを確認）。commit() はこのプロセスの未反映の書き出しが
     * 終わるまで待つため、値の必ず変わる控えを commit() で書くことで
     * 出し切らせる（[flushRecords] と同じ作法）。同期が設定 XML の写しを
     * 取る前に呼ぶ。同期版は裏スレッド専用（UI スレッドからは
     * [requestFlushSettingsWrites] を使う）。
     */
    @Synchronized
    fun flushSettingsWrites(context: Context) {
        runCatching {
            val p = prefs(context)
            val next = runCatching { p.getLong(KEY_FLUSH_SEQ, 0L) }.getOrDefault(0L) + 1
            p.edit().putLong(KEY_FLUSH_SEQ, next).commit()
        }
    }

    /**
     * 未反映の書き込みの出し切りを裏スレッドへ依頼する（待たない）。
     * UI スレッドからの助言判定（起動前の注意）用：出し切り自体は
     * [flushSettingsWrites] と同じだが、呼び出し側は完了を待たないため
     * UI スレッドでディスク書き込みが走らない。既に積まれている依頼が
     * あれば重ねない（その依頼の commit() が、それまでに積まれた
     * 書き込みを出し切る）。
     */
    fun requestFlushSettingsWrites(context: Context) {
        if (!settingsFlushQueued.compareAndSet(false, true)) return
        val app = context.applicationContext
        runCatching {
            settingsFlushExecutor.execute {
                // 実行開始で印を落とす：出し切りの最中に来た新しい書き込みは、
                // 次の依頼で改めて出し切らせる
                settingsFlushQueued.set(false)
                flushSettingsWrites(app)
            }
        }.onFailure { settingsFlushQueued.set(false) }
    }

    /**
     * 記録を端末へ確定させる（同期の実行の最後に呼ぶ）。合意時刻などの
     * 書き込みは apply() で、ディスクへの書き出しは非同期のため、同期の
     * 直後にプロセスが終わると、最後の合意記録がディスクへ出る前に失われ、
     * 同期済みのファイルが未同期に戻って見えることがある。値が必ず変わる
     * 控えを commit() で書くと、その時点の記録全体がその場でディスクへ出る
     * （失うと困る記録を commit() で書くのは Library 等と同じ作法。実行の
     * 最後に 1 回だけなので、ファイルごとの書き込みには使わない）。
     */
    @Synchronized
    fun flushRecords(context: Context) {
        runCatching {
            val p = prefs(context)
            val next = runCatching { p.getLong(KEY_FLUSH_SEQ, 0L) }.getOrDefault(0L) + 1
            p.edit().putLong(KEY_FLUSH_SEQ, next).commit()
        }
    }

    // ---- 1. 合意時刻 ----

    private fun agreedMap(context: Context, backend: String): JSONObject =
        readObject(context, "agreed_$backend")

    /** 前回の同期で一致した更新時刻。記録が無ければ null。
     *  値が数値でない項目は「記録なし」として扱う（0 として読むと、ほぼ
     *  確実に競合と誤認するため） */
    @Synchronized
    fun agreed(context: Context, backend: String, folder: String, name: String): Long? {
        val m = agreedMap(context, backend)
        val v = m.opt(id(folder, name)) ?: return null
        return if (v is Number) v.toLong() else null
    }

    @Synchronized
    fun setAgreed(context: Context, backend: String, folder: String, name: String, time: Long) {
        val m = agreedMap(context, backend)
        m.put(id(folder, name), time)
        writeObject(context, "agreed_$backend", m)
    }

    @Synchronized
    fun clearAgreed(context: Context, backend: String, folder: String, name: String) {
        val m = agreedMap(context, backend)
        if (!m.has(id(folder, name))) return
        m.remove(id(folder, name))
        writeObject(context, "agreed_$backend", m)
        clearAgreedContent(context, backend, folder, name)
    }

    // ---- 1b. 合意した内容の指紋 ----
    //
    // 合意時刻だけでは「時刻だけが動いた書き換え」（中身は同じなのに更新時刻が
    // 新しくなる）と「中身の変化」を見分けられず、同期が終わったはずのファイルが
    // 次の起動判定で未完了に倒れ続け、同じ中身を上げ直し続けることがあった
    // （2026-12-28 の実機記録：フォルダのゲームで起動のたびに同じセーブと
    // 設定を上げ直し、警告が消えなかった）。合意した版の内容の指紋を
    // 合意時刻と並べて持ち、判定では「時刻が合うか、内容が合意した版と
    // 同一か」のどちらかで同期済みとする。指紋は通常はバイト列の
    // "大きさ:MD5" だが、設定 XML だけは中身（キーと値の集まり）で取る
    // （[agreedFingerprint]。生きた SharedPreferences ファイルは書き手や
    // 整形が違うだけでバイト列が変わるため。2026-12-29）。

    private fun agreedContentMap(context: Context, backend: String): JSONObject =
        readObject(context, "agreedfp_$backend")

    /** 設定 XML 用の中身の指紋の接頭辞（バイト列の指紋「大きさ:MD5」と見分ける） */
    private const val SETTINGS_FP_PREFIX = "xml:"

    /**
     * 合意の指紋として使う値。設定 XML はバイト列ではなく中身（キーと値の
     * 集まり）で取る。設定ファイルは SharedPreferences の生きたファイルで、
     * 書き手や整形（字下げ・項目の並び順）が違っても中身が同じなら同じ版
     * として扱わないと、同期が終わった直後から指紋が外れたままになり、
     * 起動のたびに未同期の警告が出続ける（2026-12-29 の調査）。設定 XML と
     * して解釈できないファイルはバイト列の指紋へ落とす。それ以外の分類は
     * 従来どおりバイト列（大きさ:MD5）。
     */
    private fun agreedFingerprint(folder: String, file: File): String? {
        if (folder == FOLDER_SETTINGS) {
            settingsContentFingerprint(file)?.let { return it }
        }
        return fileFingerprint(file)
    }

    /** MD5 の16進文字列 */
    private fun md5Hex(text: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 設定 XML の中身の指紋（解釈できなければ null） */
    private fun settingsContentFingerprint(f: File): String? = runCatching {
        val entries = (parseSettingsXml(f.readBytes()) ?: return@runCatching null).entries
        SETTINGS_FP_PREFIX + md5Hex(canonicalSettings(entries))
    }.getOrNull()

    /**
     * 設定項目の正規形（指紋の材料）。指紋の「中身」の定義は、同期が共有する
     * 中身とそろえる：端末固有キー（受け取り時に相手の値を持ち込まないキー、
     * [isDeviceLocalSettingKey]）は含めない（端末固有の変更だけで指紋が
     * 外れ、未同期・警告・上げ直しが起きるため）。set は順序を持たない
     * 集まりなので要素を並べ替えてから入れ、項目名・値の区切りは長さ付きで
     * 書く（値に改行や区切り文字が含まれても、違う中身が同じ正規形に
     * ならないように）。
     */
    private fun canonicalSettings(entries: Map<String, SettingEntry>): String {
        val sb = StringBuilder()
        for (e in entries.values.filter { !isDeviceLocalSettingKey(it.name) }.sortedBy { it.name }) {
            sb.append(e.tag).append('\u0001')
            sb.append(e.name.length).append(':').append(e.name).append('\u0001')
            if (e.tag == "set") {
                val items = if (e.value.isEmpty()) emptyList() else e.value.split("\n")
                val sorted = items.sorted()
                sb.append(sorted.size)
                for (item in sorted) sb.append('\u0001').append(item.length).append(':').append(item)
            } else {
                sb.append(e.value.length).append(':').append(e.value)
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /**
     * 直前の版までの設定指紋（全項目を含み、set は文書順のまま改行でつなぐ
     * 正規形）。記録の移行判定にだけ使う（[agreedContentMatches]）。
     */
    private fun legacySettingsContentFingerprint(f: File): String? = runCatching {
        val entries = (parseSettingsXml(f.readBytes()) ?: return@runCatching null).entries
        val sb = StringBuilder()
        for (e in entries.values.sortedBy { it.name }) {
            sb.append(e.tag).append('\u0001').append(e.name).append('\u0001').append(e.value).append('\n')
        }
        SETTINGS_FP_PREFIX + md5Hex(sb.toString())
    }.getOrNull()

    /** 合意した版の内容の指紋を残す（転送が済んだ端末側ファイルについて呼ぶ） */
    @Synchronized
    fun noteAgreedContent(context: Context, backend: String, folder: String, name: String, file: File) {
        val fp = agreedFingerprint(folder, file) ?: return
        val m = agreedContentMap(context, backend)
        if (m.optString(id(folder, name), null) == fp) return
        m.put(id(folder, name), fp)
        writeObject(context, "agreedfp_$backend", m)
    }

    /** 端末側ファイルの中身が、合意した版と同一か（指紋の記録が無ければ false） */
    @Synchronized
    fun agreedContentMatches(context: Context, backend: String, folder: String, name: String, file: File): Boolean {
        val stored = agreedContentMap(context, backend).optString(id(folder, name), null) ?: return false
        val fp = agreedFingerprint(folder, file) ?: return false
        if (stored == fp) return true
        if (folder != FOLDER_SETTINGS) return false
        // 移行（中身の指紋同士）：直前の版までの正規形（端末固有キーを含み、
        // set の要素順をそろえない形）で記録された指紋が残っている場合、
        // いまのファイルの旧正規形の指紋と一致すれば、中身は合意した版と
        // 同一なので、現在の正規形の指紋へ書き換えて同期済みとする
        if (stored.startsWith(SETTINGS_FP_PREFIX)) {
            val legacy = legacySettingsContentFingerprint(file) ?: return false
            if (stored != legacy) return false
            val m = agreedContentMap(context, backend)
            m.put(id(folder, name), fp)
            writeObject(context, "agreedfp_$backend", m)
            return true
        }
        // 移行（旧形式）：設定 XML の旧記録（中身の指紋を導入する前の版が
        // 残した記録）はバイト列の指紋の形をしている。いまのファイルの
        // バイト列がその記録と一致するなら、中身も合意した版と同一なので、
        // 中身の指紋へ書き換えて同期済みとする（版を上げた直後の初回判定で、
        // 中身が同じなのに警告が出ることを防ぐ）。バイト列が変わった場合は、
        // 記録がハッシュだけでは合意した版の中身を復元できないため、移行
        // できない（次の同期で記録し直されるまで判定は従来どおり）
        val byteFp = fileFingerprint(file) ?: return false
        if (stored != byteFp) return false
        val m = agreedContentMap(context, backend)
        m.put(id(folder, name), fp)
        writeObject(context, "agreedfp_$backend", m)
        return true
    }

    /** 合意した内容の指紋を消す（合意時刻を消すときに合わせる） */
    @Synchronized
    fun clearAgreedContent(context: Context, backend: String, folder: String, name: String) {
        val m = agreedContentMap(context, backend)
        if (!m.has(id(folder, name))) return
        m.remove(id(folder, name))
        writeObject(context, "agreedfp_$backend", m)
    }

    /**
     * 一括復元の後始末（F-506）：合意記録はあるのに端末側の実ファイルが
     * 無い項目について、合意記録だけを落とす。復元で消えたファイルを
     * 「この端末で消した」と誤認して同期先まで消さないため（合意記録が
     * 無ければ、削除の伝播も期限切れ削除も働かず、同期先の版が受け直される）。
     * [exists] は (分類, 名前) から端末側の実ファイルがあるかを返す。
     */
    @Synchronized
    fun clearAgreedForMissingLocal(context: Context, backend: String, exists: (String, String) -> Boolean) {
        val m = agreedMap(context, backend)
        val drop = ArrayList<String>()
        val it = m.keys()
        while (it.hasNext()) {
            val k = it.next()
            val slash = k.indexOf('/')
            if (slash <= 0) continue
            if (!exists(k.substring(0, slash), k.substring(slash + 1))) drop += k
        }
        if (drop.isEmpty()) return
        for (k in drop) m.remove(k)
        writeObject(context, "agreed_$backend", m)
    }

    /** 両側とも合意時刻から動いたか（片方だけなら false）。記録が無いときは判定できないので false */
    fun bothChanged(localTime: Long, remoteTime: Long, agreed: Long): Boolean =
        abs(localTime - agreed) > TOLERANCE_MS && abs(remoteTime - agreed) > TOLERANCE_MS

    // ---- 2. 未解決の競合 ----

    data class Conflict(
        val backend: String,
        val folder: String,
        val name: String,
        val localTime: Long,
        val remoteTime: Long,
        /** クラウドだけ：ドライブ側のファイル ID（解決時の受け先）。NAS では null */
        val remoteId: String?,
        val remoteSize: Long,
        /** クラウドだけ：相手側の端末名（アップロード時の appProperties 由来）。無ければ null */
        val device: String?,
        /** 端末側の大きさ（競合の比較表示用。大きさの分からない古い記録では -1） */
        val localSize: Long = -1
    )

    private fun conflictsArray(context: Context, backend: String): JSONArray =
        readArrayRaw(context, "conflicts_$backend")

    private fun parseConflict(backend: String, o: JSONObject): Conflict? {
        val folder = o.optString("folder")
        val name = o.optString("name")
        if (folder.isEmpty() || name.isEmpty()) return null
        return Conflict(
            backend, folder, name,
            o.optLong("localTime"), o.optLong("remoteTime"),
            o.optString("remoteId").takeIf { it.isNotEmpty() },
            o.optLong("remoteSize", -1L),
            o.optString("device").takeIf { it.isNotEmpty() },
            o.optLong("localSize", -1L)
        )
    }

    @Synchronized
    fun conflicts(context: Context, backend: String): List<Conflict> {
        val arr = conflictsArray(context, backend)
        val out = ArrayList<Conflict>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseConflict(backend, o)?.let { out += it }
        }
        return out
    }

    /** 全バックエンド分の未解決の競合（クラウド→NAS→フォルダ の順。追加のフォルダ同期先分も含む） */
    fun allConflicts(context: Context): List<Conflict> {
        val out = ArrayList<Conflict>()
        out += conflicts(context, BACKEND_CLOUD)
        out += conflicts(context, BACKEND_NAS)
        out += conflicts(context, BACKEND_FOLDER)
        // 追加のフォルダ同期先は "folder#<番号>" のキーで記録されるので、保存先を走査して拾う
        for (key in prefs(context).all.keys) {
            if (key.startsWith("conflicts_folder#")) {
                out += conflicts(context, key.removePrefix("conflicts_"))
            }
        }
        return out
    }

    /**
     * 1 つのバックエンド分の記録（合意時刻・合意指紋・競合・分かれた合意・容量の控え）を
     * まとめて消す。フォルダ同期先を取り除いたときに、その同期先の分だけを落とす。
     */
    @Synchronized
    fun clearBackendState(context: Context, backend: String) {
        prefs(context).edit()
            .remove("agreed_$backend")
            .remove("agreedfp_$backend")
            .remove("conflicts_$backend")
            .remove("diverged_$backend")
            .remove("spaceblock_$backend")
            .remove("deleted_$backend")
            .apply()
        objCache.remove("agreed_$backend")
        objCache.remove("agreedfp_$backend")
        objCache.remove("diverged_$backend")
        objCache.remove("deleted_$backend")
        arrCache.remove("conflicts_$backend")
    }

    fun hasConflict(context: Context, backend: String, folder: String, name: String): Boolean =
        conflicts(context, backend).any { it.folder == folder && it.name == name }

    /** その分類フォルダ分の記録（合意・競合）が残っているか */
    fun hasFolderRecords(context: Context, backend: String, folder: String): Boolean {
        if (agreedNames(context, backend).any { it.startsWith("$folder/") }) return true
        return conflicts(context, backend).any { it.folder == folder }
    }

    /**
     * その分類フォルダ分の記録（合意時刻・競合・分かれた合意）だけを消す。
     * 同期先の分類フォルダが削除・作り直されたとき、旧フォルダの記録で
     * 新しいフォルダを判断しないために使う。
     */
    @Synchronized
    fun clearFolderRecords(context: Context, backend: String, folder: String) {
        val m = agreedMap(context, backend)
        val keys = ArrayList<String>()
        val it = m.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k.startsWith("$folder/")) keys += k
        }
        if (keys.isNotEmpty()) {
            for (k in keys) m.remove(k)
            writeObject(context, "agreed_$backend", m)
        }
        run {
            val fm = agreedContentMap(context, backend)
            val fkeys = ArrayList<String>()
            val fit = fm.keys()
            while (fit.hasNext()) {
                val k = fit.next()
                if (k.startsWith("$folder/")) fkeys += k
            }
            if (fkeys.isNotEmpty()) {
                for (k in fkeys) fm.remove(k)
                writeObject(context, "agreedfp_$backend", fm)
            }
        }
        val arr = conflictsArray(context, backend)
        val kept = JSONArray()
        var changedC = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o != null && o.optString("folder") == folder) { changedC = true; continue }
            // 解釈できない要素はそのまま残す（書き戻しで黙って消さない）
            kept.put(if (o != null) o else runCatching { arr.get(i) }.getOrNull() ?: continue)
        }
        if (changedC) writeArray(context, "conflicts_$backend", kept)
        val d = divergedMap(context, backend)
        val dkeys = ArrayList<String>()
        val dit = d.keys()
        while (dit.hasNext()) {
            val k = dit.next()
            if (k.startsWith("$folder/")) dkeys += k
        }
        if (dkeys.isNotEmpty()) {
            for (k in dkeys) d.remove(k)
            writeObject(context, "diverged_$backend", d)
        }
    }

    private fun conflictJson(c: Conflict): JSONObject = JSONObject()
        .put("folder", c.folder)
        .put("name", c.name)
        .put("localTime", c.localTime)
        .put("remoteTime", c.remoteTime)
        .put("remoteId", c.remoteId ?: "")
        .put("remoteSize", c.remoteSize)
        .put("device", c.device ?: "")
        .put("localSize", c.localSize)

    /**
     * 競合の配列から、(folder, name) が一致する要素だけを落とした配列を作る。
     * 解釈できない要素は一致しないものとしてそのまま残す（再構成で黙って
     * 消えると、壊れかけの控えまで失われるため）。
     */
    private fun conflictsWithout(context: Context, backend: String, folder: String, name: String): JSONArray {
        val arr = conflictsArray(context, backend)
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o != null && o.optString("folder") == folder && o.optString("name") == name) continue
            kept.put(if (o != null) o else runCatching { arr.get(i) }.getOrNull() ?: continue)
        }
        return kept
    }

    /** 競合を記録する（同じファイルの古い記録は新しい控えで置き換える） */
    @Synchronized
    fun addConflict(context: Context, conflict: Conflict) {
        val arr = conflictsWithout(context, conflict.backend, conflict.folder, conflict.name)
        arr.put(conflictJson(conflict))
        writeArray(context, "conflicts_${conflict.backend}", arr)
    }

    @Synchronized
    fun removeConflict(context: Context, backend: String, folder: String, name: String) {
        // 一致する要素が無ければ書き戻さない（F-466：同期の判断分岐から
        // ファイルごとに無条件に呼ばれ、そのたびに保存と再解析が走っていた）
        val before = conflictsArray(context, backend)
        val arr = conflictsWithout(context, backend, folder, name)
        if (arr.length() == before.length()) return
        writeArray(context, "conflicts_$backend", arr)
    }

    // ---- 3. 同期から外すゲーム ----

    /**
     * 外す指定 1 件分：セーブ等のファイル名の接頭辞（保存キー）と、設定ファイルの基名。
     * [blocked] は同期しない同期先（バックエンド名）の組で、null は
     * 「すべての同期先から外す」（従来の除外そのもの。将来増える同期先にも効く）。
     * 記録の無いゲームは、すべての同期先と同期する（従来どおり）。
     */
    data class Exclusion(val saveKey: String, val prefsBase: String, val blocked: Set<String>? = null) {
        /** その同期先と同期しないか */
        fun blocks(backend: String): Boolean = blocked == null || backend in blocked
    }

    @Synchronized
    fun exclusions(context: Context): List<Exclusion> {
        val arr = readArrayRaw(context, "excluded")
        val out = ArrayList<Exclusion>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val k = o.optString("key")
            if (k.isEmpty()) continue
            // "blocked" の無い記録は従来の除外（全同期先）として読む＝移行なしで従来どおり。
            // "blocked" が配列でない形で壊れている場合は、空の組（＝どこからも
            // 外さない）として読むと意味が反転してしまうため、全同期先から
            // 外す（null）側に倒す
            val blocked: Set<String>? = if (o.has("blocked")) {
                val ba = o.optJSONArray("blocked")
                if (ba == null) null else {
                    val set = LinkedHashSet<String>()
                    for (j in 0 until ba.length()) {
                        val b = ba.optString(j)
                        if (b.isNotEmpty()) set += b
                    }
                    set
                }
            } else null
            out += Exclusion(k, o.optString("prefs"), blocked)
        }
        return out
    }

    private fun writeExclusions(context: Context, list: List<Exclusion>) {
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject().put("key", e.saveKey).put("prefs", e.prefsBase)
            e.blocked?.let { b ->
                val ba = JSONArray()
                for (x in b) ba.put(x)
                o.put("blocked", ba)
            }
            arr.put(o)
        }
        writeArray(context, "excluded", arr)
    }

    /** ゲームの外す指定（無ければ null） */
    fun gameExclusion(context: Context, store: RomStore, romName: String): Exclusion? {
        val key = store.saveKey(romName)
        return exclusions(context).firstOrNull { it.saveKey == key }
    }

    fun isExcludedGame(context: Context, store: RomStore, romName: String): Boolean =
        gameExclusion(context, store, romName) != null

    /** ゲームがその同期先と同期しないか（記録が無ければ同期する） */
    fun isExcludedFrom(context: Context, backend: String, store: RomStore, romName: String): Boolean =
        gameExclusion(context, store, romName)?.blocks(backend) == true

    /**
     * ゲームの同期先の選択を保存する。
     * blocked = null → すべての同期先から外す。空の組 → すべてと同期する（記録を消す）。
     * それ以外 → その同期先だけ外し、他とは同期する。
     */
    @Synchronized
    fun setGameDestinations(context: Context, store: RomStore, romName: String, blocked: Set<String>?) {
        val key = store.saveKey(romName)
        val prefsBase = GameConfig.gamePrefsName(store, romName)
        val cur = exclusions(context).filterNot { it.saveKey == key }
        val next = when {
            blocked != null && blocked.isEmpty() -> cur
            else -> cur + Exclusion(key, prefsBase, blocked)
        }
        writeExclusions(context, next)
    }

    @Synchronized
    fun setExcludedGame(context: Context, store: RomStore, romName: String, excluded: Boolean) {
        setGameDestinations(context, store, romName, if (excluded) null else emptySet())
    }

    /**
     * ファイルが、あるゲームのものかどうか。
     * セーブは「保存キー.sav」と「保存キー_2P.sav」の形、ステートは「保存キー.」で
     * 始まる形（.ss0・.ss0.png・.ssnames 等）、設定は設定ファイル名そのもの。
     * 接頭辞の一致だけで決めると別のゲーム（例：キーが "AB" で相手が "AB2"）を
     * 巻き込むので、区切りの文字まで見る。
     */
    fun belongsToGame(folder: String, name: String, e: Exclusion): Boolean {
        val key = e.saveKey
        // 空の保存キー（基名が空になる異常な名前のゲーム）は、接頭辞が
        // 全てに一致してしまうため、どのファイルも属さないものとして扱う
        // （状態表示・孤児判定が別ゲームのファイルまで拾うのを防ぐ）
        if (key.isEmpty()) return false
        return when (folder) {
            FOLDER_SAVES -> name == "$key.sav" ||
                (name.length > key.length && name.startsWith(key) && name[key.length] == '_')
            FOLDER_STATES -> name.length > key.length && name.startsWith(key) && name[key.length] == '.'
            FOLDER_SETTINGS -> e.prefsBase.isNotEmpty() && name == e.prefsBase + ".xml"
            // チートは「<保存キー>.cheats」の1形だけ（接頭辞一致では別ゲームを巻き込む）
            "cheats" -> name == "$key.cheats"
            else -> false
        }
    }

    /**
     * 分類フォルダの遠隔名が、その分類のファイルの形をしているか。
     * 分類フォルダに置かれた無関係なファイルを、ゲームのファイルとして
     * 受けたり消したりしないための絞り込み。競合コピーは元の名前で判定する。
     */
    fun remoteNameFits(folder: String, name: String): Boolean {
        // 区切り文字を含む遠隔名は、端末側で入れ子のパスとして解釈されて
        // 受け取りが失敗し続けるため、同期の対象にしない
        if ('/' in name) return false
        val base = conflictBaseName(name)
        return when (folder) {
            FOLDER_SAVES -> base.endsWith(".sav") || base.endsWith(".srm")
            FOLDER_STATES -> base.contains(".ss") || base.contains(".hist-")
            // 設定のコピーは端末側では読み込まれないファイルになるため、
            // 同期先にあるコピーも通常の設定としては扱わない（F-093）
            FOLDER_SETTINGS -> name.startsWith("game_") && name.endsWith(".xml")
            "cheats" -> base.endsWith(".cheats")
            else -> true
        }
    }

    /**
     * 厳密な所属判定（名前の付け替え用）。[belongsToGame] の接頭辞一致は、
     * 保存キーが接頭辞として重なる別のゲーム（例：旧キー "game" に対する
     * "game_2" のセーブ）まで巻き込むため、付け替えでは使えない。こちらは
     * 分類ごとに実在する名前の形だけを認める。付属の接尾辞（.beforesync /
     * .mgbatmp / 競合コピーの印）は判定の前に落とす。
     */
    fun belongsToGameStrict(folder: String, name: String, e: Exclusion): Boolean {
        val key = e.saveKey
        if (key.isEmpty()) return false
        var base = conflictBaseName(name)
        // 端末名サイドカー（本体の名前＋".mgba-meta.json"）は、本体の名前で判定する
        // （落とさないと、名前変更の付け替えでサイドカーだけが旧名に残る）
        if (base.endsWith(SIDECAR_SUFFIX)) base = base.dropLast(SIDECAR_SUFFIX.length)
        for (suf in listOf(".beforesync", ".mgbatmp2", ".mgbatmp")) {
            if (base.endsWith(suf)) { base = base.dropLast(suf.length); break }
        }
        return when (folder) {
            FOLDER_SAVES -> base == "$key.sav" || base == "$key.srm" ||
                base.startsWith(key + "_") &&
                base.substring(key.length + 1).matches(Regex("\\d+P\\.(sav|srm)"))
            FOLDER_STATES -> {
                if (!base.startsWith(key + ".")) false
                else {
                    val seg = base.substring(key.length + 1)
                    (seg.length > 2 && seg.startsWith("ss") && seg[2].isDigit()) ||
                        seg.startsWith("ssresume") || seg.startsWith("ssnames") ||
                        seg.startsWith("sslocks") || seg.startsWith("hist-")
                }
            }
            FOLDER_SETTINGS -> e.prefsBase.isNotEmpty() && base == e.prefsBase + ".xml"
            "cheats" -> base == "$key.cheats"
            // カートリッジメニューの絵と一覧のサムネイル（ファイル名は保存キー＋固定の接尾辞）
            "thumbs" -> listOf(
                ".png", ".box.png", ".label.png", ".labeluser.png", ".labelrepo.png",
                ".box.none", ".label.none",
            ).any { base == key + it }
            else -> false
        }
    }

    /**
     * 端末側のファイルが同期の外の経路（フォルダの実物・PC共有フォルダ・
     * 手動の取り込み）で別の版に置き換わったことを、各バックエンドの
     * 記録へ反映する。合意時刻と合意指紋は書き換えない：この置き換えは
     * どのバックエンドともやり取りしていないため、合意を書き込むと、
     * 同期先に旧版しかないバックエンドまで「一致した」ことになり、状態
     * 表示と警告が実態と食い違う（2026-12-29 の監査）。記録を残したまま
     * にすれば、判定は「合意時刻から動いた＋指紋が合わない」で未同期に
     * 倒れ、次の同期は時刻比べで端末側の新しい版を上げる（合意時刻が
     * ある限り、同期先だけが新しいと誤認して黙って差し戻すこともない）。
     * 置き換わった版の中身が、あるバックエンドの合意した版とたまたま
     * 同一なら、そのバックエンドの指紋がそのまま一致して同期済みになる
     * （それは実態どおり）。ここで片付けるのは、旧い端末側の版を前提に
     * した「分かれた合意」だけ（組み合わせが前提から外れるため）。
     * 未解決の競合があるファイルは記録を触らない（決着は競合の解決に
     * 委ねる）。[localTime] は呼び出し側との形を保つために受けるだけで、
     * 記録には使わない。
     */
    fun noteLocalReplaced(context: Context, folder: String, name: String, localTime: Long) {
        val backends = (ALL_BACKENDS + FolderSync.destinationBackends(context)).distinct()
        for (backend in backends) {
            // 未解決の競合があるファイルは、記録を触らない（取り込んだ版と
            // 競合相手の版の決着は、競合の解決に委ねる）
            if (hasConflict(context, backend, folder, name)) continue
            clearDiverged(context, backend, folder, name)
        }
    }

    // ---- 同期先で消した記録（墓標） ----

    private fun deletedMap(context: Context, backend: String): JSONObject =
        readObject(context, "deleted_$backend")

    /**
     * 同期先で利用者が消したことを記録する（端末側の写しが残っていても、変わっていないうちは上げ直さない）。
     * [local] があれば、その時点の端末側ファイルの指紋（大きさと MD5）も一緒に
     * 残す。墓標の解除判定（[remoteDeletedBlocks]）で「消したときの写しそのままか、
     * 別の中身に作り直されたか」を見分けるため。指紋の形式は "時刻|大きさ|MD5"。
     */
    @Synchronized
    fun noteRemoteDeleted(context: Context, backend: String, folder: String, name: String, time: Long, local: File? = null) {
        val m = deletedMap(context, backend)
        val fp = local?.takeIf { it.isFile }?.let { fileFingerprint(it) }
        if (fp != null) m.put(id(folder, name), "$time|$fp") else m.put(id(folder, name), time)
        writeObject(context, "deleted_$backend", m)
    }

    /** 同期先で消した時刻。記録が無ければ null */
    @Synchronized
    fun remoteDeletedAt(context: Context, backend: String, folder: String, name: String): Long? {
        val m = deletedMap(context, backend)
        if (!m.has(id(folder, name))) return null
        return tombstoneEntry(m, id(folder, name))?.first
    }

    /** 墓標の1件を (時刻, 指紋) に解く。旧形式（数値だけ）は指紋 null */
    private fun tombstoneEntry(m: JSONObject, key: String): Pair<Long, String?>? {
        val raw = m.opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toLong() to null
            is String -> {
                val parts = raw.split("|", limit = 3)
                val t = parts.getOrNull(0)?.toLongOrNull() ?: return null
                t to parts.getOrNull(2)?.takeIf { parts.size == 3 }
            }
            else -> null
        }
    }

    /** ファイルの指紋（"大きさ:MD5"。読めなければ null） */
    private fun fileFingerprint(f: File): String? = runCatching {
        val d = java.security.MessageDigest.getInstance("MD5")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        f.length().toString() + ":" + d.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * 墓標がこの端末側ファイルのアップロードを止めるかどうか。
     * 止めるのは「消したときの写しが、そのまま残っている」場合だけ：
     *   ・端末側が墓標より新しくなっていたら、解除して止めない
     *   ・指紋があり、今のファイルと違えば（復元・作り直しで中身が変わった）、
     *     解除して止めない。時刻を保ったまま戻した復元ファイルでも、中身が
     *     変わっていればここで拾える
     *   ・指紋が無い記録は「消した時点で端末側に無かった」か旧形式の記録で、
     *     いま在るファイルは消した後に現れたものとして解除する（旧形式分は
     *     移行直後の1回だけ、消した写しが上げ直される余地が残る）
     * 解除した墓標は消す（残すと、同じ判定を毎回繰り返す）。
     */
    @Synchronized
    fun remoteDeletedBlocks(context: Context, backend: String, folder: String, name: String, local: File): Boolean {
        val m = deletedMap(context, backend)
        val key = id(folder, name)
        if (!m.has(key)) return false
        val (tombTime, fp) = tombstoneEntry(m, key) ?: run {
            clearRemoteDeleted(context, backend, folder, name)
            return false
        }
        if (local.lastModified() > tombTime) {
            clearRemoteDeleted(context, backend, folder, name)
            return false
        }
        if (fp == null) {
            clearRemoteDeleted(context, backend, folder, name)
            return false
        }
        val now = fileFingerprint(local)
        if (now == null || now != fp) {
            clearRemoteDeleted(context, backend, folder, name)
            return false
        }
        return true
    }

    @Synchronized
    fun clearRemoteDeleted(context: Context, backend: String, folder: String, name: String) {
        val m = deletedMap(context, backend)
        if (!m.has(id(folder, name))) return
        m.remove(id(folder, name))
        writeObject(context, "deleted_$backend", m)
    }

    /** いま遊んでいるゲームの除外指定（無ければ null）。判定はこのプロセス内だけ */
    fun playingExclusion(context: Context): Exclusion? {
        val name = EmulatorActivity.runningRomName ?: return null
        val store = RomStore(context)
        return Exclusion(store.saveKey(name), GameConfig.gamePrefsName(store, name))
    }

    /**
     * いま遊んでいるゲームのセーブ・ステートかどうか。プレイ中のファイルは
     * 終了時の書き出しで中身が変わるため、同期が途中で触ると相手側の進行を
     * 競合なしに上書きしたり、古い版で差し戻したりする。エンジンはこの
     * 判定が真のファイルを今回の同期で触らない（次回、終了後に同期される）。
     */
    fun isPlayingFile(context: Context, folder: String, name: String): Boolean {
        if (folder != FOLDER_SAVES && folder != FOLDER_STATES) return false
        val ex = playingExclusion(context) ?: return false
        return belongsToGameStrict(folder, name, ex)
    }

    /** その同期先との同期から外されたゲームのファイルかどうか（エンジンの絞り込み用） */
    fun isExcludedFile(context: Context, backend: String, folder: String, name: String): Boolean {
        val list = exclusions(context)
        if (list.isEmpty()) return false
        return list.any { it.blocks(backend) && belongsToGame(folder, name, it) }
    }

    // ---- 4. 「両方残す」で分かれたままの合意（項目35） ----

    /**
     * 競合の扱いが「両方残す」のとき、正本の名前では両側が違う版を持ち続ける。
     * その状態を「この組み合わせ（端末の時刻：同期先の時刻）で合意済み」として
     * 記録しておき、次回の同期では、どちらもその時刻から動いていなければ
     * 同期済みとして扱う（片方だけ動いていれば通常の片側変更、両方動いて
     * いれば改めて競合として扱う）。記録はバックエンドごとに持つ。
     */
    private fun divergedMap(context: Context, backend: String): JSONObject =
        readObject(context, "diverged_$backend")

    /** 分かれたまま合意した組み合わせ（端末の時刻, 同期先の時刻）。記録が無ければ null */
    @Synchronized
    fun diverged(context: Context, backend: String, folder: String, name: String): Pair<Long, Long>? {
        val m = divergedMap(context, backend)
        if (!m.has(id(folder, name))) return null
        val parts = m.optString(id(folder, name)).split(":")
        if (parts.size != 2) return null
        val local = parts[0].toLongOrNull() ?: return null
        val remote = parts[1].toLongOrNull() ?: return null
        return local to remote
    }

    @Synchronized
    fun setDiverged(context: Context, backend: String, folder: String, name: String, localTime: Long, remoteTime: Long) {
        val m = divergedMap(context, backend)
        m.put(id(folder, name), "$localTime:$remoteTime")
        writeObject(context, "diverged_$backend", m)
    }

    @Synchronized
    fun clearDiverged(context: Context, backend: String, folder: String, name: String) {
        val m = divergedMap(context, backend)
        if (!m.has(id(folder, name))) return
        m.remove(id(folder, name))
        writeObject(context, "diverged_$backend", m)
    }

    /** 両側とも、分かれた合意の時刻から動いていないか（ゆるみ以内） */
    fun divergedUnchanged(localTime: Long, remoteTime: Long, pair: Pair<Long, Long>): Boolean =
        abs(localTime - pair.first) <= TOLERANCE_MS && abs(remoteTime - pair.second) <= TOLERANCE_MS

    // ---- 5. 競合コピーの名前（項目35「両方残す」） ----

    private const val CONFLICT_MARK = ".conflict-"

    /**
     * 競合で残す片側の版の名前：元の名前＋".conflict-"＋作った端末＋"-"＋その版の
     * 更新時刻（yyyyMMdd-HHmmss）。同じ名前が既にあれば "-2"、"-3" と続ける。
     * 端末名はファイル名に使える文字だけに整える（空なら "device"、相手側の
     * 端末名が分からないときは呼び出し側が "remote" を渡す）。
     */
    /** 競合コピーの基本名（連番を付けない形）。同じ版からは常に同じ名前になる */
    fun conflictCopyBaseName(name: String, device: String?, modified: Long): String {
        val cleanDevice = (device ?: "").trim()
            .replace(Regex("[^A-Za-z0-9_\\-]"), "-")
            .trim('-')
            .ifEmpty { "device" }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date(modified))
        return name + CONFLICT_MARK + cleanDevice + "-" + stamp
    }

    fun conflictCopyName(name: String, device: String?, modified: Long, exists: (String) -> Boolean): String {
        val base = conflictCopyBaseName(name, device, modified)
        if (!exists(base)) return base
        var n = 2
        while (exists("$base-$n")) n++
        return "$base-$n"
    }

    /** 競合コピーの名前から元の名前へ戻す。競合コピーでなければそのまま */
    fun conflictBaseName(name: String): String {
        val at = name.indexOf(CONFLICT_MARK)
        return if (at > 0) name.substring(0, at) else name
    }

    // ---- 6. 容量不足で止めた記録（項目38） ----

    /** 容量不足で同期を止めた記録（必要バイト, 空きバイト, 時刻） */
    data class SpaceBlock(val needed: Long, val free: Long, val time: Long)

    @Synchronized
    fun setSpaceBlock(context: Context, backend: String, needed: Long, free: Long) {
        prefs(context).edit()
            .putString("spaceblock_$backend", "$needed:$free:${System.currentTimeMillis()}")
            .apply()
    }

    fun spaceBlock(context: Context, backend: String): SpaceBlock? {
        val raw = getStr(context, "spaceblock_$backend") ?: return null
        val parts = raw.split(":")
        if (parts.size != 3) return null
        val needed = parts[0].toLongOrNull() ?: return null
        val free = parts[1].toLongOrNull() ?: return null
        val time = parts[2].toLongOrNull() ?: return null
        return SpaceBlock(needed, free, time)
    }

    @Synchronized
    fun clearSpaceBlock(context: Context, backend: String) {
        prefs(context).edit().remove("spaceblock_$backend").apply()
    }

    // ---- 7. 行き場のないファイルの判定（項目39） ----

    /**
     * 同期先のファイルが、この端末にある どのゲームのものでもないか。
     * [localSaveKeys] は端末側の全ゲームの保存キー。競合コピー（項目35）は
     * 元の名前で判定する。判定はセーブとステートだけが対象（設定は呼び出し側で
     * 扱わない）。読み取り専用の判定で、何も変えない。
     */
    fun isOrphan(folder: String, name: String, localSaveKeys: Collection<String>): Boolean {
        if (folder != FOLDER_SAVES && folder != FOLDER_STATES) return false
        val base = conflictBaseName(name)
        return localSaveKeys.none { key ->
            belongsToGame(folder, base, Exclusion(key, "")) ||
                (base != name && belongsToGame(folder, name, Exclusion(key, "")))
        }
    }

    // ---- ゲームごとの同期の状態（項目2のゲーム別表示の根拠） ----

    enum class GameSync { SYNCED, PENDING, CONFLICT, NONE }

    /**
     * 状態判定で数えるファイルの形（3 エンジンの syncable と同じ線引き）。
     * エンジンが同期対象にしないファイル（隠しファイル・一時ファイル・
     * 続きステート .ssresume・端末名サイドカー）は、合意記録が永遠に付かない
     * ため、状態判定でも数えない。塊対応表（.mgba-blocks.json）は NAS だけが
     * 対象から外しているので、NAS のときだけ外す。
     */
    fun isSyncTarget(backend: String, name: String): Boolean {
        if (name.startsWith(".") || isTempName(name) || name.endsWith(".ssresume") ||
            SyncMeta.isSidecar(name)
        ) return false
        if (backend == BACKEND_NAS && SyncMeta.isBlockMap(name)) return false
        return true
    }

    /**
     * 1 本のゲームについて、そのバックエンドでの同期の状態を、合意時刻の記録と
     * 未解決の競合から判定する。根拠はこの記録だけ（実地の通信はしない）：
     *   ・そのゲームのファイルに未解決の競合がある → CONFLICT
     *   ・端末側にファイルが 1 つも無い、または記録が 1 つも無い → NONE
     *   ・全ファイルの記録が現在の更新時刻と一致（ゆるみ以内） → SYNCED
     *   ・それ以外（変わったファイル・記録の無いファイルが混ざる） → PENDING
     * 数える範囲はエンジン側の同期範囲とそろえる：そのバックエンドで同期が
     * 切の分類は数えず（[SyncFirstSetup.category]）、同期対象の形でない
     * ファイル（[isSyncTarget]）も数えない。「両方残す」で分かれた合意が
     * あるファイルは、端末側がその時刻から動いていなければ同期済みとして
     * 扱う（エンジンの divergedUnchanged と同じ見方）。
     */
    fun gameState(context: Context, backend: String, store: RomStore, romName: String): GameSync {
        val key = store.saveKey(romName)
        // その同期先から外されたゲームは、その同期先では対象外（状態なし）
        val stored = exclusions(context).firstOrNull { it.saveKey == key }
        if (stored != null && stored.blocks(backend)) return GameSync.NONE
        val ex = Exclusion(key, GameConfig.gamePrefsName(store, romName))
        // 競合の控えも、同期が切の分類のものは数えない（エンジンが触らないため）
        if (conflicts(context, backend).any {
                SyncFirstSetup.category(context, backend, it.folder) && belongsToGame(it.folder, it.name, ex)
            }) return GameSync.CONFLICT
        // プラグインは belongsToGame の対象外（名前が同期名の形）なので、別に数える
        if (SyncFirstSetup.category(context, backend, SyncExtra.FOLDER_PLUGINS) &&
            conflicts(context, backend).any {
                it.folder == SyncExtra.FOLDER_PLUGINS && SyncExtra.pluginParts(it.name)?.first == key
            }
        ) return GameSync.CONFLICT
        val locals = ArrayList<Pair<String, File>>()
        for (folder in listOf(FOLDER_SAVES, FOLDER_STATES, "cheats")) {
            // 同期が切の分類はエンジンが触らず合意記録も付かないため、数えない
            if (!SyncFirstSetup.category(context, backend, folder)) continue
            val dir = UserData.dir(context, folder)
            for (f in dir.listFiles().orEmpty()) {
                if (f.isFile && belongsToGame(folder, f.name, ex) && isSyncTarget(backend, f.name)
                ) locals += folder to f
            }
        }
        if (SyncFirstSetup.category(context, backend, FOLDER_SETTINGS)) {
            val settingsFile = File(File(context.applicationInfo.dataDir, "shared_prefs"), ex.prefsBase + ".xml")
            if (settingsFile.isFile) locals += FOLDER_SETTINGS to settingsFile
        }
        // プラグイン（エンジンが独立分類として同期する。置き場所が入れ子で
        // 名前も同期名の形のため、他の分類とは別に列挙する）
        if (SyncFirstSetup.category(context, backend, SyncExtra.FOLDER_PLUGINS)) {
            for ((syncName, f) in SyncExtra.pluginLocalFiles(context)) {
                if (SyncExtra.pluginParts(syncName)?.first == key && isSyncTarget(backend, syncName)
                ) locals += SyncExtra.FOLDER_PLUGINS to f
            }
        }
        if (locals.isEmpty()) return GameSync.NONE
        var anyRecord = false
        var allSynced = true
        for ((folder, f) in locals) {
            // 分かれた合意があるファイルは、端末側が分かれた時刻から動いて
            // いなければ同期済み（合意時刻は競合前の古い値のままなので、
            // 合意時刻だけ見ると未同期に倒れてしまう）
            val div = diverged(context, backend, folder, f.name)
            if (div != null && abs(f.lastModified() - div.first) <= TOLERANCE_MS) {
                anyRecord = true
                continue
            }
            val a = agreed(context, backend, folder, f.name)
            if (a == null) {
                // 合意時刻が無くても、内容が合意した版と同一なら同期済み
                // （時刻の記録が無い経路で取り込まれた版を、未同期と誤らないため）
                if (agreedContentMatches(context, backend, folder, f.name, f)) anyRecord = true else allSynced = false
            } else {
                anyRecord = true
                // 時刻が合意から動いていても、中身が合意した版と同一なら
                // 同期済み（時刻だけが動いた書き換えを未完了と誤らないため）
                if (abs(f.lastModified() - a) > TOLERANCE_MS &&
                    !agreedContentMatches(context, backend, folder, f.name, f)
                ) allSynced = false
            }
        }
        if (!anyRecord) return GameSync.NONE
        return if (allSynced) GameSync.SYNCED else GameSync.PENDING
    }

    // ---- 名前の付け替え（項目43：ROM の名前変更への追随） ----

    val ALL_BACKENDS = listOf(BACKEND_CLOUD, BACKEND_NAS, BACKEND_FOLDER)

    /**
     * ゲームの名前が変わったとき、ファイル名がどう変わるか。
     * セーブ・ステートは保存キーの接頭辞の付け替え、設定は基名そのものの付け替え。
     * そのゲームのファイルでなければ null。
     */
    fun renamedFileName(folder: String, name: String, oldEx: Exclusion, newEx: Exclusion): String? {
        // 付け替えの対象は厳密な形だけ（接頭辞の重なる別ゲームの記録を巻き込まない）
        val belongs = if (folder == FOLDER_SAVES || folder == FOLDER_STATES || folder == "cheats") {
            belongsToGameStrict(folder, name, oldEx)
        } else belongsToGame(folder, name, oldEx)
        if (!belongs) return null
        return when (folder) {
            FOLDER_SETTINGS -> newEx.prefsBase + ".xml"
            else -> newEx.saveKey + name.substring(oldEx.saveKey.length)
        }
    }

    /** 合意時刻の記録がある「フォルダ/名前」の一覧（付け替えの列挙用） */
    fun agreedNames(context: Context, backend: String): Set<String> {
        val m = agreedMap(context, backend)
        val out = LinkedHashSet<String>()
        val it = m.keys()
        while (it.hasNext()) out += it.next()
        return out
    }

    /**
     * 1 ファイル分の記録（合意時刻・合意指紋・分かれた合意・墓標・未解決の
     * 競合）を旧名から新名へ付け替える。同期先の付け替えが済んだファイルに
     * ついて、エンジンが呼ぶ。新名の記録が既にあるときは合意時刻・合意指紋・
     * 分かれた合意・墓標は上書きしない（競合として扱えるよう残す）。
     * 合意指紋を付け替えないと、新名のファイルは時刻が合意から動いただけで
     * 指紋照合が常に外れ、次の同期まで未同期に倒れ続ける（2026-12-29 の監査）。
     */
    @Synchronized
    fun renameFileRecord(context: Context, backend: String, folder: String, oldName: String, newName: String) {
        val ok = id(folder, oldName)
        val nk = id(folder, newName)
        val m = agreedMap(context, backend)
        val v = m.opt(ok)
        if (v is Number) {
            if (!m.has(nk)) m.put(nk, v.toLong())
            m.remove(ok)
            writeObject(context, "agreed_$backend", m)
        }
        // 合意指紋・分かれた合意・墓標も同じ扱いで付け替える
        fun moveRecord(map: JSONObject, key: String) {
            val value = map.opt(ok) ?: return
            if (!map.has(nk)) map.put(nk, value)
            map.remove(ok)
            writeObject(context, key, map)
        }
        moveRecord(agreedContentMap(context, backend), "agreedfp_$backend")
        moveRecord(divergedMap(context, backend), "diverged_$backend")
        moveRecord(deletedMap(context, backend), "deleted_$backend")
        // 競合は生の要素の名前だけを書き換える（再構成すると localSize が
        // 落ち、解釈できない要素も黙って消えてしまうため）
        val arr = conflictsArray(context, backend)
        var hit = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("folder") == folder && o.optString("name") == oldName) {
                o.put("name", newName); hit = true
            }
        }
        if (hit) writeArray(context, "conflicts_$backend", arr)
    }

    /** 外す指定（バックエンド共通の記録）を旧名から新名へ付け替える。同期先の選択も引き継ぐ */
    @Synchronized
    fun renameExclusionRecord(context: Context, oldEx: Exclusion, newEx: Exclusion) {
        if (exclusions(context).none { it.saveKey == oldEx.saveKey }) return
        val next = exclusions(context).map {
            if (it.saveKey == oldEx.saveKey) newEx.copy(blocked = it.blocked) else it
        }
        writeExclusions(context, next)
    }

    /**
     * 大文字小文字だけが違う名前の組に含まれる名前の一覧。
     * 大文字小文字を区別しないサーバー・ファイルシステムでは、そういう
     * 名前同士が物理的に同じファイルになって片方が潰れるため、衝突に
     * 含まれる名前は同期で触らない（どちらが正か決められないため）。
     */
    fun caseDuplicateNames(names: Collection<String>): Set<String> {
        val byLower = HashMap<String, ArrayList<String>>()
        for (n in names) byLower.getOrPut(n.lowercase()) { ArrayList() } += n
        val out = HashSet<String>()
        for ((_, group) in byLower) {
            if (group.distinct().size > 1) out += group
        }
        return out
    }

    // ---- ゲーム別設定（settings 分類）の端末固有キーの分離 ----

    /**
     * ゲーム別設定の中で、その端末でだけ意味を持つキー（画面の向き・
     * キー割り当て・描画方式・使うコア・性能依存の値・本体ファイルが
     * 端末側にしかない選択・端末の絶対パス・遊ぶたびに動く値）。
     * 設定ファイルは丸ごと同期されるため、そのままでは別の端末の値が
     * 届いてこの端末の設定を書き換えてしまう。受け取りのときに、
     * この端末の値を残し、相手の値は取り込まない。
     */
    private val DEVICE_LOCAL_SETTING_KEYS = setOf(
        "orientation", "secondScreenPanel", "padProfiles",
        "renderer", "screenEffect", "core", "overclock", "runAhead",
        "shellGba", "shellGb", "customBorder", "lastScript", "dolphinHost",
        "stateSlot", "saveType", "idleLoopAuto"
    )

    fun isDeviceLocalSettingKey(key: String): Boolean =
        key in DEVICE_LOCAL_SETTING_KEYS || key.startsWith("key_") ||
            key.startsWith("kp_") || key.startsWith("kpn_")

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

    /**
     * SharedPreferences 形式の XML を項目の一覧として読む（android.util.XmlUtils は
     * 開発キット側に無いため、他の画面と同じく XmlPullParser で読む）。
     * <map> が無ければ null（設定ファイルの形をしていない）。
     * 値の妥当性まで見る：数値化できない／桁あふれのプリミティブ値、value 属性の
     * 無いプリミティブ項目、未知タグ、名前の無い項目は項目として数えず、
     * 落としたことがあれば [ParsedSettings.droppedInvalid] で知らせる。
     * これらが残ると Android 側の読み（XmlUtils）が例外になり、そのファイル全体が
     * 空として扱われて正しい項目まで失われるため、タグの型だけでなく値も検証する
     * （QrShare 側の複製パーサと挙動をそろえる）。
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
    private fun writeSettingsXml(out: java.io.OutputStream, entries: Collection<SettingEntry>) {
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
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    /**
     * 設定ファイルを受け取った直後のならし：[target]（受け取った新しい
     * ファイル）の中の端末固有キーを、受け取り前の端末側のファイル
     * （[previous]、無ければ null）の値で置き換える。端末側に無かった
     * 端末固有キーは落とす（相手端末の値を持ち込まない）。解釈できない
     * ファイルはそのままにする（従来の丸ごと受け取りと同じ）。
     * 値の妥当性を通らない項目（[parseSettingsXml] が落とした分）も、この
     * 書き直しでファイルから消える。
     */
    fun mergeSettingsDownload(target: File, previous: ByteArray?) {
        runCatching {
            val parsed = parseSettingsXml(target.readBytes()) ?: return@runCatching
            val newEntries = parsed.entries
            val prevEntries = previous?.let { parseSettingsXml(it)?.entries }
            // 値の妥当性で落とした項目があれば、端末固有キーの置き換えが無くても
            // 落とした形へ書き直す（落とした項目がファイルに残ると Android 側で
            // 全体が読めなくなるため）
            var changed = parsed.droppedInvalid
            val it = newEntries.keys.iterator()
            while (it.hasNext()) {
                val k = it.next()
                if (!isDeviceLocalSettingKey(k)) continue
                val local = prevEntries?.get(k)
                if (local != null) {
                    if (newEntries[k] != local) { newEntries[k] = local; changed = true }
                } else {
                    it.remove(); changed = true
                }
            }
            if (prevEntries != null) {
                for ((k, v) in prevEntries) {
                    if (isDeviceLocalSettingKey(k) && k !in newEntries) { newEntries[k] = v; changed = true }
                }
            }
            if (changed) {
                target.outputStream().use { out -> writeSettingsXml(out, newEntries.values) }
            }
        }
    }
}
