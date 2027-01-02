package com.mgba.emulator

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * クラウド同期と NAS 同期で共用する、同期まわりの小さな部品。
 *
 * 端末名の記録（項目8）：
 *   同期対象ファイル本体の横に、同じ名前へ ".mgba-meta.json" を付けた小さな
 *   サイドカーを置く。中身は {"version":1,"device":"端末名","modified":時刻}。
 *   サイドカーは同期対象そのものには数えない（[isSidecar] を両同期で除外する）。
 *   サイドカーの無い古いファイルは「更新端末は不明」として扱い、表示側は
 *   [deviceFor] が null のとき端末名を出さない（後方互換）。
 *   端末側の控えは SharedPreferences "sync_metadata" に置く。
 *   競合ポップアップや版の表示で端末名が要るときは [deviceFor] を引くこと。
 *
 * 削除の伝播（項目12）の基準は、SyncState の「合意時刻」を使う（ここには持たない）：
 *   合意時刻があり、端末にファイルが無く、同期先の時刻が合意時刻から変わって
 *   いなければ「この端末で消した」とみなして同期先も消す。同期先で新しくなって
 *   いるものは別の端末の更新なので、消さずに受け直す。
 */
object SyncMeta {
    const val PROVIDER_CLOUD = "cloud"
    const val PROVIDER_NAS = "nas"

    const val CATEGORY_SAVES = "saves"
    const val CATEGORY_STATES = "states"
    const val CATEGORY_SETTINGS = "settings"

    private const val PREFS = "sync_metadata"
    private const val SIDECAR_SUFFIX = ".mgba-meta.json"

    /** 自動同期が呼ばれた場面（項目9） */
    enum class Source { LAUNCH, GAME_END, INTERVAL }

    /** 自動同期のタイミング（項目9）。[prefValue] が設定に残る文字列 */
    enum class Timing(val prefValue: String) {
        LAUNCH("launch"),
        GAME_END("game_end"),
        BOTH("both");

        fun allows(source: Source): Boolean = when (this) {
            LAUNCH -> source == Source.LAUNCH
            GAME_END -> source == Source.GAME_END
            // 間隔での追加同期は「両方」のときだけ（起動時だけ／終了時だけの
            // 選択を、間隔の実行が素通りして崩さないため）
            BOTH -> true
        }

        companion object {
            fun fromPref(value: String?): Timing = values().firstOrNull { it.prefValue == value } ?: BOTH
        }
    }

    /** 競合の扱い（項目35）。[prefValue] が設定に残る文字列。既定はポップアップ */
    enum class ConflictPolicy(val prefValue: String) {
        POPUP("popup"),
        NEWER("newer"),
        BOTH("both");

        companion object {
            fun fromPref(value: String?): ConflictPolicy =
                values().firstOrNull { it.prefValue == value } ?: POPUP
        }
    }

    /** 初回復元の進み具合と結果（項目11） */
    data class RestoreProgress(val done: Int, val total: Int)
    data class RestoreResult(val ok: Boolean, val files: Int, val bytes: Long)

    /**
     * 接続テストの結果（項目27）。[failedStep] は失敗した段階
     * （0＝全部成功、1＝接続、2＝書き込み、3＝読み戻し、4＝削除）で、
     * [error] はその段階の実際のエラーの中身（成功時は null）。
     * [speedBps] は速度の計測結果（バイト/秒。測っていない同期先では -1）、
     * [speedFailed] は測ろうとして測れなかったとき（読み取り専用など）に true。
     */
    data class TestOutcome(
        val failedStep: Int,
        val error: String?,
        val speedBps: Long = -1,
        val speedFailed: Boolean = false
    )

    /**
     * 転送速度（バイト/秒）：片道 [oneWayBytes] バイトを上げて下げるのに掛かった
     * 上げ [upNs] と下げ [downNs]（ナノ秒）から、往復の量÷往復の時間で出す。
     * 時間が測れていなければ -1。
     */
    fun transferBps(oneWayBytes: Long, upNs: Long, downNs: Long): Long {
        val totalNs = upNs + downNs
        if (oneWayBytes <= 0 || totalNs <= 0) return -1
        return oneWayBytes * 2 * 1_000_000_000L / totalNs
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- 端末名 ----

    /**
     * この端末の表示名。クラウド側が appProperties に書く名前（CloudSync の deviceName）と
     * 同じ出所・同じ優先順位にして、表示側で名前が食い違わないようにする：
     * 端末の設定名 → メーカー＋型番 → 機種コード → "Android"。
     */
    fun deviceName(context: Context): String {
        val named = runCatching {
            android.provider.Settings.Global.getString(context.contentResolver, "device_name")
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val base = if (named != null) named else {
            val parts = listOf(Build.MANUFACTURER, Build.MODEL)
                .map { it?.trim().orEmpty() }
                .filter { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
                .distinctBy { it.lowercase() }
            val name = if (parts.isNotEmpty()) parts.joinToString(" ") else Build.DEVICE?.trim().orEmpty()
            name.ifEmpty { "Android" }
        }
        // 開発版（パッケージ名が .dev で終わる）は通常版と区別する（F-493）。
        // 同じ端末に両版があると、サイドカーや競合コピーの端末名が同じに
        // なって「どちらの版が上げた版か」が見分けられなくなるため
        val suffix = if (context.packageName.endsWith(".dev")) " (dev)" else ""
        if (suffix.isEmpty()) return base.take(80)
        return base.take(80 - suffix.length) + suffix
    }

    // ---- サイドカー（同期先に置く端末名の記録） ----

    fun isSidecar(name: String): Boolean = name.endsWith(SIDECAR_SUFFIX)

    /** 差分転送のブロック対応表（項目46）かどうか。同期対象そのものには数えない */
    fun isBlockMap(name: String): Boolean = StateDelta.isBlockMap(name)

    fun sidecarName(name: String): String = name + SIDECAR_SUFFIX

    /** サイドカーの中身を作る（[device] の端末が [modified] の版を上げた、という記録） */
    fun sidecarBytes(device: String, modified: Long): ByteArray = JSONObject()
        .put("version", 1)
        .put("device", device)
        .put("modified", modified)
        .toString().toByteArray(Charsets.UTF_8)

    /** サイドカーの中身から端末名を読む。壊れている・端末名が無いものは null（不明）。
     *  形式の版が数値で 1 以外なら将来の形式として扱い端末名は読まない
     *  （版の項目が無いものは従来形式としてそのまま読む） */
    fun parseDevice(bytes: ByteArray): String? = runCatching {
        val o = JSONObject(bytes.toString(Charsets.UTF_8))
        val v = o.opt("version")
        if (v is Number && v.toInt() != 1) return null
        o.optString("device").trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    /**
     * 上げるときのサイドカーの一時ファイル（キャッシュ置き場。本体と同じ名前＋接尾辞で、
     * 中身の更新時刻も本体に合わせる。アップロードの部品はファイル名をそのまま使うため、
     * 一時ファイルの名前がそのまま同期先の名前になる）
     */
    fun writeSidecarTemp(context: Context, provider: String, category: String, name: String, modified: Long): File {
        val dir = File(context.cacheDir, "syncmeta/$provider/$category").apply { mkdirs() }
        val f = File(dir, sidecarName(name))
        f.writeBytes(sidecarBytes(deviceName(context), modified))
        f.setLastModified(modified)
        return f
    }

    /** 受けるときのサイドカーの一時ファイルの置き先（受けたら [consumeSidecarTemp] で読み、消す） */
    fun sidecarTempTarget(context: Context, provider: String, category: String, name: String): File {
        val dir = File(context.cacheDir, "syncmeta-in/$provider/$category").apply { mkdirs() }
        return File(dir, sidecarName(name))
    }

    /**
     * 受けたサイドカーを読み、端末名の控えへ反映する。サイドカーが届いていなければ
     * そのファイルの更新端末は不明として控えを消す（古い端末名を残さないため）
     */
    fun consumeSidecarTemp(context: Context, provider: String, category: String, name: String) {
        val tmp = sidecarTempTarget(context, provider, category, name)
        val device = if (tmp.exists()) parseDevice(runCatching { tmp.readBytes() }.getOrDefault(ByteArray(0))) else null
        if (device != null) recordDevice(context, provider, category, name, device) else clearDevice(context, provider, category, name)
        tmp.delete()
    }

    // ---- 端末名の控え（端末側） ----

    private fun deviceKey(provider: String, category: String, name: String): String =
        "device|" + provider + "|" + category + "|" + URLEncoder.encode(name, "UTF-8")

    /** [provider] で最後に送受信が分かった更新端末（状態表示用）。無ければ null */
    fun lastDevice(context: Context, provider: String): String? =
        runCatching { prefs(context).getString("lastDevice|$provider", null) }.getOrNull()
            ?.takeIf { it.isNotBlank() }

    /** ファイルの更新端末の控え。競合ポップアップ・版の表示はここを引く */
    fun deviceFor(context: Context, provider: String, category: String, name: String): String? =
        runCatching { prefs(context).getString(deviceKey(provider, category, name), null) }.getOrNull()
            ?.takeIf { it.isNotBlank() }

    fun recordDevice(context: Context, provider: String, category: String, name: String, device: String) {
        val clean = device.trim().takeIf { it.isNotEmpty() } ?: return
        prefs(context).edit()
            .putString(deviceKey(provider, category, name), clean)
            .putString("lastDevice|$provider", clean)
            .apply()
    }

    fun clearDevice(context: Context, provider: String, category: String, name: String) {
        prefs(context).edit().remove(deviceKey(provider, category, name)).apply()
    }

    // ---- サイドカー取得の控え（F-463） ----
    // サイドカーは同期のたびに全件ダウンロードしていた。最後に取得した
    // サイドカーの同期先での更新時刻を控えておき、一覧側の時刻と一致する
    // 間は受け直さない（中身はその時刻の版で取得済みのため）。

    private fun sidecarModKey(provider: String, category: String, name: String): String =
        "devicemod|" + provider + "|" + category + "|" + URLEncoder.encode(name, "UTF-8")

    /** 最後に取得したサイドカーの同期先での更新時刻。控えが無ければ -1 */
    fun sidecarModified(context: Context, provider: String, category: String, name: String): Long =
        runCatching { prefs(context).getLong(sidecarModKey(provider, category, name), -1L) }.getOrDefault(-1L)

    fun recordSidecarModified(context: Context, provider: String, category: String, name: String, modified: Long) {
        prefs(context).edit().putLong(sidecarModKey(provider, category, name), modified).apply()
    }

    fun clearSidecarModified(context: Context, provider: String, category: String, name: String) {
        prefs(context).edit().remove(sidecarModKey(provider, category, name)).apply()
    }

    /** その同期先・分類の更新端末の控えを全て消す（分類フォルダの作り直し用） */
    fun clearProviderFolder(context: Context, provider: String, category: String) {
        val p = prefs(context)
        val e = p.edit()
        var touched = false
        for (k in p.all.keys) {
            if (k.startsWith("device|$provider|$category|") || k.startsWith("devicemod|$provider|$category|")) {
                e.remove(k)
                touched = true
            }
        }
        if (touched) e.apply()
    }

    /** その同期先（provider）の更新端末の控えを全て消す（同期先の切り替え用） */
    fun clearProvider(context: Context, provider: String) {
        val p = prefs(context)
        val e = p.edit()
        var touched = false
        for (k in p.all.keys) {
            if (k.startsWith("device|$provider|") || k.startsWith("devicemod|$provider|") || k == "lastDevice|$provider") {
                e.remove(k)
                touched = true
            }
        }
        if (touched) e.apply()
    }

    // ---- 端末の一覧と整理（項目31） ----

    /**
     * [provider] で記録のある端末名の一覧（項目31の根拠は、この控えとサイドカー由来の
     * 記録だけ。通信はしない）。最後に更新した端末の控えも含める。並びは名前順。
     */
    fun knownDevices(context: Context, provider: String): List<String> {
        val prefix = "device|" + provider + "|"
        val out = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)
        for ((key, value) in prefs(context).all) {
            if (key.startsWith(prefix) && value is String && value.isNotBlank()) out += value
        }
        lastDevice(context, provider)?.let { out += it }
        return out.toList()
    }

    /**
     * [device] の端末名の控えを [provider] 分だけ全部消す（項目31の整理の端末側）。
     * 「最後の端末」の控えがその端末なら、それも消す。
     */
    fun clearDeviceRecords(context: Context, provider: String, device: String) {
        val p = prefs(context)
        val prefix = "device|" + provider + "|"
        val e = p.edit()
        var changed = false
        for ((key, value) in p.all) {
            if (key.startsWith(prefix) && value == device) { e.remove(key); changed = true }
        }
        if (p.getString("lastDevice|$provider", null) == device) { e.remove("lastDevice|$provider"); changed = true }
        if (changed) e.apply()
    }

    // ---- ネットワーク（項目10） ----

    /**
     * いま Wi-Fi または有線 LAN につながっているか。
     * NAS はインターネットの要らない相手なので、到達可能性（VALIDATED）までは求めない。
     */
    fun onWifiOrEthernet(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        if (caps != null) {
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        @Suppress("DEPRECATION")
        val info = runCatching { cm.activeNetworkInfo }.getOrNull() ?: return false
        @Suppress("DEPRECATION")
        return info.isConnected && (info.type == ConnectivityManager.TYPE_WIFI || info.type == ConnectivityManager.TYPE_ETHERNET)
    }

    /**
     * いまの接続がモバイル通信（携帯回線）かどうか。
     * true = モバイル通信、false = モバイル通信ではない（接続が無い場合を含む）、
     * null = 判定できない。呼び出し側は null を安全側（モバイル通信の可能性あり）
     * として扱うこと。
     */
    fun cellularState(context: Context): Boolean? {
        val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return null
        // 取得そのものが例外で失敗したときは「接続が無い（false）」ではなく判定不能（null）。
        // false に倒すと、呼び出し側が警告なしで同期を始めてしまうため
        val networkResult = runCatching { cm.activeNetwork }
        if (networkResult.isFailure) return null
        val network = networkResult.getOrNull() ?: return false
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        if (caps != null) {
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        }
        @Suppress("DEPRECATION")
        val info = runCatching { cm.activeNetworkInfo }.getOrNull() ?: return null
        @Suppress("DEPRECATION")
        if (!info.isConnected) return false
        @Suppress("DEPRECATION")
        return when (info.type) {
            ConnectivityManager.TYPE_MOBILE,
            ConnectivityManager.TYPE_MOBILE_DUN,
            ConnectivityManager.TYPE_MOBILE_HIPRI -> true
            ConnectivityManager.TYPE_WIFI,
            ConnectivityManager.TYPE_ETHERNET,
            ConnectivityManager.TYPE_WIMAX -> false
            else -> null
        }
    }

    /** いまの接続がモバイル通信（携帯回線）か（判定できなければ false） */
    fun isCellular(context: Context): Boolean = cellularState(context) == true

    // ---- モバイル通信の確認待ち（自動同期の見送り記録） ----

    private fun mobilePendingKey(backend: String) = "mobilePending|" + backend

    /** 自動同期がモバイル通信のため確認待ちである印を立てる */
    fun markMobilePending(context: Context, backend: String) {
        prefs(context).edit().putBoolean(mobilePendingKey(backend), true).apply()
    }

    /** モバイル通信の確認待ちの印を消す（承認・拒否のどちらでも呼ぶ） */
    fun clearMobilePending(context: Context, backend: String) {
        prefs(context).edit().remove(mobilePendingKey(backend)).apply()
    }

    /** 確認待ちの同期先の一覧（クラウド・NAS・フォルダの順） */
    fun mobilePendingBackends(context: Context): List<String> {
        val p = prefs(context)
        return SyncState.ALL_BACKENDS.filter { runCatching { p.getBoolean(mobilePendingKey(it), false) }.getOrDefault(false) }
    }

    // ---- 端末の状態（項目36：自動同期の見送り判定） ----

    /**
     * いまの電池残量（0〜100 の百分率）。取れなければ -1。
     * 粘着ブロードキャストを読むだけなので、レシーバ登録は残らない。
     */
    fun batteryLevelPct(context: Context): Int {
        val intent = runCatching {
            context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return -1
        val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return -1
        return (level * 100) / scale
    }

    /** 充電中か（USB・AC・無線のいずれか） */
    fun isCharging(context: Context): Boolean {
        val intent = runCatching {
            context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
        return status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
            status == android.os.BatteryManager.BATTERY_STATUS_FULL
    }

    /** 残量が [thresholdPct] 以下か。残量が取れないときは「少なくない」として同期を止めない */
    fun batteryLow(context: Context, thresholdPct: Int): Boolean {
        val pct = batteryLevelPct(context)
        return pct >= 0 && pct <= thresholdPct
    }

    // ---- 初回復元の対象（項目11） ----

    /** 端末側に同期対象が 1 つでもあるか（初回＝対象が何も無い状態の判定） */
    fun hasLocalTargets(context: Context): Boolean {
        fun anyIn(dir: File): Boolean =
            (dir.listFiles() ?: emptyArray()).any { it.isFile && !it.name.endsWith(".beforesync") && !it.name.endsWith(".mgbatmp") }
        if (anyIn(UserData.dir(context, "saves"))) return true
        if (anyIn(UserData.dir(context, "states"))) return true
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        return (prefsDir.listFiles() ?: emptyArray()).any {
            it.isFile && it.name.startsWith("game_") && it.name.endsWith(".xml")
        }
    }
}
