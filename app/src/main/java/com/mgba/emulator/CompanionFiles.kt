package com.mgba.emulator

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.CRC32

/**
 * 下画面コンパニオンの外部ファイル（GBA DS 型のプロファイル / GBADuo 型のパック）の
 * 索引・ダウンロード・照合・キャッシュ。
 * GBA DS 型の置き場所は GitHub リポジトリ yyoossk/mgba-companions のみ
 * （原本 GBA DS にはダウンロードできるファイルが無く、データは原本アプリ組み込みのため）。
 * GBADuo 型は本家 khumam/gba-duo-companions を最優先で取得し、
 * 無ければ yyoossk/mgba-companions（種類別 → 国別のフォルダ構成）を見る。
 * 取得の流儀はボックスアート/ラベルと同じ: 索引を週1で取り直し、
 * ゲームコード → CRC32 の順に照合し、filesDir にキャッシュする。
 * 解決結果は ROM ごとに filesDir/companion/rom/<saveKey>/ へ置き、
 * パネルや設定画面はその有無だけを見て項目を出すかどうか決める。
 */
object CompanionFiles {
    const val REPO_RAW = "https://raw.githubusercontent.com/yyoossk/mgba-companions/main/"

    /** GBADuo 型の本家（作者本人の公式リポジトリ）。索引は companions.json、配布は各パックの release zip */
    private const val DUO_OFFICIAL_RAW = "https://raw.githubusercontent.com/khumam/gba-duo-companions/main/"
    private const val DUO_OFFICIAL_INDEX = DUO_OFFICIAL_RAW + "companions.json"
    private const val WEEK = 7L * 24 * 3600 * 1000
    private const val DAY = 24L * 3600 * 1000

    /**
     * スタブの patch（ドットパス）で配列の添字として受け付ける最大値。
     * 配布分の実測では添字は最大16・対象の配列は最大19要素・末尾への追加は最大2個までで、
     * 1024 はその60倍超の余裕を持たせた歯止め。これを超える節は deepSet が適用を打ち切る
     */
    private const val MAX_PATCH_INDEX = 1024

    /**
     * raw 取得で1パックから落とすファイル総数の上限と、pack.require を辿る深さの上限。
     * 配布分の実測では到達ファイルは最大で宣言分＋モジュール18件・深さ2までで、
     * どちらもその10倍超の余裕を持たせた歯止め
     */
    private const val MAX_PACK_FETCH_FILES = 256
    private const val MAX_PACK_REQUIRE_DEPTH = 16

    /**
     * zip パック（unzipPack／CompanionChoice.importPackZip）で受け付けるエントリ総数の上限。
     * 本家パックの実態: 宣言ファイル＋モジュールは最大で二十数件だが、画像アセット入りの
     * パックは大きく、本家公式 zip（FireRed 用）の実測でエントリ総数1170件あったため、
     * その約3.5倍の余裕を持たせた歯止め。空エントリを大量に詰めた zip（百万件規模）で
     * 展開と後始末が塞がるのを防ぐ
     */
    const val MAX_PACK_ZIP_ENTRIES = 4096

    /** スクリプト本文から pack.require("名前") の文字列リテラルを拾うための正規表現 */
    private val PACK_REQUIRE_RE = Regex("""pack\.require\s*\(\s*["']([^"']+)["']""")

    /** 直近の resolve でパック取得が通信・取得失敗に終わったか（解決済みの印を付けない判定に使う） */
    private var packFetchFailed = false

    /** 直近の resolve でデイジーの取得（索引・設定・名前表）が失敗に終わったか（解決済みの印を付けない判定に使う） */
    private var daisyFetchFailed = false

    /** コンパニオンを一切関わらせない ROM の大きさ（これを超えるものが対象） */
    const val BIG_ROM_SIZE = 32L * 1024 * 1024

    /** ROM の大きさ（バイト）。ファイルはそのまま、フォルダの ROM はプロバイダへ聞く。取れなければ -1 */
    fun romSize(context: Context, e: RomStore.RomEntry): Long =
        e.file?.length() ?: e.uri?.let { Folders.fileSize(context, it) } ?: -1L

    /**
     * 32MB を超える大きな ROM か。この大きさの ROM ではコンパニオンを一切動かさない
     * （利用者の確定指示 2026-12-19）。大きさが取れないときは小さいものとして扱う
     */
    fun isBigRom(context: Context, e: RomStore.RomEntry): Boolean = romSize(context, e) > BIG_ROM_SIZE

    fun baseDir(context: Context) = UserData.dir(context, "companion")
    private fun indexDir(context: Context) = File(baseDir(context), "index").apply { mkdirs() }
    fun romDir(context: Context, saveKey: String) = File(File(baseDir(context), "rom"), saveKey).apply { mkdirs() }

    fun hasMap(context: Context, saveKey: String): Boolean =
        File(romDir(context, saveKey), "map.json").isFile

    fun hasPack(context: Context, saveKey: String): Boolean =
        File(File(romDir(context, saveKey), "pack"), "manifest.json").isFile

    fun hasDaisy(context: Context, saveKey: String): Boolean =
        File(romDir(context, saveKey), "daisy.json").isFile

    /** PokeDaisy 型の解決済みデータ（ゲーム情報＋設定＋名前表を 1 ファイルにまとめたもの） */
    fun daisyJson(context: Context, saveKey: String): JSONObject? = runCatching {
        JSONObject(File(romDir(context, saveKey), "daisy.json").readText())
    }.getOrNull()

    fun mapProfileJson(context: Context, saveKey: String): JSONObject? = runCatching {
        JSONObject(File(romDir(context, saveKey), "map.json").readText())
    }.getOrNull()

    fun packDir(context: Context, saveKey: String): File? =
        File(romDir(context, saveKey), "pack").takeIf { File(it, "manifest.json").isFile }

    fun packManifestJson(context: Context, saveKey: String): JSONObject? = runCatching {
        JSONObject(File(File(romDir(context, saveKey), "pack"), "manifest.json").readText())
    }.getOrNull()

    /** 地域の優先順（ラベルと同じ: 端末ロケールが日本語なら JP を先に） */
    private fun regionOrder(context: Context): List<String> {
        val ja = context.resources.configuration.locales[0].language == "ja"
        return if (ja) listOf("JP", "US", "EU") else listOf("US", "EU", "JP")
    }

    private fun download(url: String): ByteArray? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "mGBA-for-Android")
        conn.inputStream.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(1 shl 16)
            var total = 0
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                total += n
                if (total > 32 * 1024 * 1024) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** 索引（gbads/index.json / gbduo/index.json）。週1で取り直す */
    private fun index(context: Context, kind: String): JSONObject? {
        val f = File(indexDir(context), "$kind.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + kind + "/index.json")?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** このアプリ自身の versionCode（取れなければ null） */
    private fun ownVersionCode(context: Context): Long? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrNull()

    /**
     * アプリの版が前回起動時から変わっていたら、共用キャッシュを取り直す対象にする。
     * 索引や名前表は週1でしか取り直さないため、サーバー側のデータを直しても、
     * 版を上げただけでは端末の写しが古いまま残り、実機で即座に確認できない。
     * そこで更新後の最初の起動で、index フォルダの共用キャッシュ一式
     * （各索引・daisy の名前表／共用ファイル／経験値表・logo-masks）を捨て、
     * あわせてゲームごとの解決の印（24時間の stamp）も消して、
     * 新しい索引で即座に解決し直すようにする。
     * 解決済みのデータそのもの（rom 配下の map.json / pack / daisy.json）は消さない
     * （解決し直しで置き換わる。取り直しが失敗してもコンパニオンが消えたままにならない）。
     * 1回限りのフラグではなく「前回起動した版」の記録で判定するので、今後の更新でも毎回効く。
     * 解決が走るより前に、起動の早い段階で呼ぶこと。
     */
    fun resetCachesOnVersionChange(context: Context) {
        val cur = ownVersionCode(context) ?: return
        val p = context.getSharedPreferences("companion_files", Context.MODE_PRIVATE)
        val prev = runCatching { p.getLong("lastVersionCode", -1L) }.getOrDefault(-1L)
        if (prev == cur) return
        // 先に新しい版を記録する（消去の途中で落ちても、起動のたびに消し直さないため）
        p.edit().putLong("lastVersionCode", cur).apply()
        if (prev < 0L) return // 初回起動は記録だけ（消す対象はまだ無い）
        runCatching { indexDir(context).listFiles()?.forEach { it.deleteRecursively() } }
        runCatching {
            File(baseDir(context), "rom").listFiles()?.forEach { dir ->
                if (dir.isDirectory) File(dir, "resolved.stamp").delete()
            }
        }
    }

    /** ROM ヘッダーのゲームコード（GBA は 0xAC の4文字） */
    fun gameCode(context: Context, e: RomStore.RomEntry): String? = runCatching {
        val head = ByteArray(0xC0)
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val n = input.use { it.read(head) }
        if (n < 0xB0) return null
        val code = String(head, 0xAC, 4, Charsets.US_ASCII).trim { it <= ' ' || it == '\u0000' }
        code.takeIf { it.length == 4 && it.all { c -> c.isLetterOrDigit() } }
    }.getOrNull()

    /** ROM の CRC32（16進8桁・大文字）。ラベルと同じ流儀 */
    fun crcOf(context: Context, e: RomStore.RomEntry): String? = RomIdent.crc(context, e) ?: runCatching {
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val crc = CRC32()
        input.use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
            }
        }
        String.format(Locale.US, "%08X", crc.value)
    }.getOrNull()

    private fun saveKey(context: Context, e: RomStore.RomEntry): String =
        GameConfig.gamePrefsName(RomStore(context), e.name)

    /**
     * この ROM 用のファイルを探して romDir へ置く（片方だけ見つかってもよい）。
     * ネットワークを使うので必ずバックグラウンドで呼ぶこと。
     * 24時間以内の解決済み（無しマーカー含む）はやり直さない。
     * @return 見つかった種類（"map" / "pack"）の集合
     */
    @Synchronized
    fun resolve(context: Context, e: RomStore.RomEntry, force: Boolean = false): Set<String> {
        // 大きな ROM（32MB 超）にはコンパニオンを一切関わらせない: 解決も取得もせず「無し」を返す
        if (isBigRom(context, e)) return emptySet()
        val key = saveKey(context, e)
        val dir = romDir(context, key)
        if (force) {
            // 明示的な取り直し（設定画面で項目をタップ）だけが、削除の記録を消して再取得できる
            if (isDeleted(context, key)) setDeleted(context, key, false)
        } else if (isDeleted(context, key)) {
            // 削除済みのゲームは、自動の経路では二度と取得しない
            return foundKinds(context, key)
        }
        val stamp = File(dir, "resolved.stamp")
        if (!force && stamp.exists() && System.currentTimeMillis() - stamp.lastModified() < DAY) {
            return foundKinds(context, key)
        }
        val code = gameCode(context, e)
        val found = mutableSetOf<String>()
        // --- GBA DS 型 ---
        if (code != null) resolveMap(context, dir, code, e.nameWithoutExtension)?.let {
            found += it
            // ロゴ抽出用の ROM パッチ（原本 logo.patch）: 元 ROM は書き換えず、
            // 検証付きでパッチした写しを別ファイルに作り、その場所を記録する
            runCatching { makeLogoRom(context, dir, e) }
        }
        // --- GBADuo 型 ---
        packFetchFailed = false
        resolvePack(context, dir, code, crcOf(context, e))?.let { found += it }
        // --- PokeDaisy 型 ---
        daisyFetchFailed = false
        runCatching { resolveDaisy(context, dir, e) }.getOrNull()?.let { found += it }
        // パック取得やデイジー取得が失敗に終わった回は解決済みの印を付けない（一時的な失敗を24時間固定しない）
        if (!packFetchFailed && !daisyFetchFailed) runCatching { stamp.writeText(System.currentTimeMillis().toString()) }
        return found
    }

    fun foundKinds(context: Context, saveKey: String): Set<String> {
        val out = mutableSetOf<String>()
        if (hasMap(context, saveKey)) out += "map"
        if (hasPack(context, saveKey)) out += "pack"
        if (hasDaisy(context, saveKey)) out += "daisy"
        return out
    }

    // ---------- ダウンロード済みコンパニオンの削除 ----------

    /**
     * 削除の記録の置き場所。共用キャッシュの掃除（版上げ時の resetCachesOnVersionChange）でも
     * 消えないよう、ファイルではなく SharedPreferences に持つ
     * （記録が消えると、削除したゲームが自動取得に戻ってしまうため）
     */
    private fun deletedKeys(context: Context): MutableSet<String> =
        // 保存値そのものの型が違うと getStringSet の呼び出し自体が ClassCastException で
        // 落ちるので、runCatching で包み、型違いは「記録が無い」と同じ扱いに倒す
        // （正規の集合なら中身はそのまま複写される。要素の型違いは今回の対象外）
        runCatching {
            context.getSharedPreferences("companion_files", Context.MODE_PRIVATE)
                .getStringSet("deletedSaveKeys", emptySet())
        }.getOrNull()?.toMutableSet() ?: mutableSetOf()

    /** このゲームのコンパニオンを削除済みにしたか（自動取得の対象外になっているか） */
    fun isDeleted(context: Context, saveKey: String): Boolean = saveKey in deletedKeys(context)

    private fun setDeleted(context: Context, saveKey: String, deleted: Boolean) {
        val set = deletedKeys(context)
        if (deleted) set += saveKey else set -= saveKey
        context.getSharedPreferences("companion_files", Context.MODE_PRIVATE)
            .edit().putStringSet("deletedSaveKeys", set).apply()
    }

    /**
     * ダウンロード済みのコンパニオンを、このゲーム分だけ消し、削除の記録を残す。
     * 消すのは自動取得分（マップのプロファイル・パック・デイジーの解決済みデータと、
     * ロゴ抽出用の ROM の写し・解決の印）。ユーザーが直接取り込んだ分（imported）と
     * 使うコンパニオンの選択（choice.txt）はダウンロードではないので消さない。
     * 他のゲームのフォルダには触れない。
     */
    fun deleteDownloaded(context: Context, saveKey: String) {
        val dir = romDir(context, saveKey)
        runCatching { File(dir, "map.json").delete() }
        runCatching { File(dir, "pack").deleteRecursively() }
        runCatching { File(dir, "daisy.json").delete() }
        runCatching { File(dir, "logo-rom.gba").delete() }
        runCatching { File(dir, "resolved.stamp").delete() }
        setDeleted(context, saveKey, true)
    }

    /** GBA DS 型: 索引の matchNames（名前）→ codes の順で引き、地域別のスタブ（<コード>.json）があればそれを優先する */
    private fun resolveMap(context: Context, dir: File, code: String, romName: String): String? {
        val idx = index(context, "gbads") ?: return null
        val profiles = idx.optJSONArray("profiles") ?: return null
        var entry: JSONObject? = null
        var byName = false
        // 名前での照合を先に見る: ヘッダーのコードが基盤ゲームのままのハックロムは、
        // コードでは基盤ゲームと区別できないため、ファイル名で引く（デイジー型と同じ流儀）
        val q = daisyNameNorm(romName)
        if (q.length >= 4) {
            for (i in 0 until profiles.length()) {
                val p = profiles.optJSONObject(i) ?: continue
                val keys = p.optJSONArray("matchNames") ?: continue
                for (j in 0 until keys.length()) {
                    if (daisyNameHit(daisyNameNorm(keys.optString(j)), q)) { entry = p; byName = true; break }
                }
                if (entry != null) break
            }
        }
        if (entry == null) {
            for (i in 0 until profiles.length()) {
                val p = profiles.optJSONObject(i) ?: continue
                val codes = p.optJSONArray("codes") ?: continue
                for (j in 0 until codes.length()) if (codes.optString(j) == code) entry = p
                if (entry != null) break
            }
        }
        val base = entry?.optString("file")?.takeIf { it.isNotEmpty() } ?: return null
        // 地域フォルダのスタブ（コード名ファイル。variantOf + memShift + patch）を地域順に試す。
        // 名前で当たった専用プロファイルはコード引きのスタブで上書きしない
        var memShift: Int? = null
        var basePath = base
        var stub: JSONObject? = null
        for (region in if (byName) emptyList() else regionOrder(context)) {
            val bytes = download(REPO_RAW + "gbads/$region/$code.json") ?: continue
            val s = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: continue
            if (!s.has("variantOf")) continue
            stub = s
            memShift = s.optInt("memShift", 0)
            s.optString("variantOf").takeIf { it.isNotEmpty() }?.let { rel ->
                // variantOf はスタブからの相対パス（例 ../US/xxx.json）
                basePath = normalizeRel("gbads/$region/", rel).removePrefix("gbads/")
            }
            break
        }
        val bytes = download(REPO_RAW + "gbads/" + basePath) ?: return null
        val profile = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: return null
        // ベース側の variants にも memShift がある（スタブが無い地域向け）
        if (memShift == null) {
            val variants = profile.optJSONArray("variants")
            if (variants != null) for (i in 0 until variants.length()) {
                val v = variants.optJSONObject(i) ?: continue
                if (v.optString("code") == code) memShift = v.optInt("memShift", 0)
            }
        }
        val shift = memShift ?: 0
        // スタブのパッチ（ドットパスの絶対値）をベースへ適用する。
        // patchNoShift のアドレスは絶対値なので、エンジンへ渡すときに一律で加わる
        // memShift と相殺するよう、ここで shift を引いておく
        stub?.optJSONObject("patch")?.let { patch ->
            val noShift = stub.optJSONArray("patchNoShift")
            val noShiftSet = mutableSetOf<String>()
            if (noShift != null) for (i in 0 until noShift.length()) noShiftSet += noShift.optString(i)
            val keys = patch.keys()
            while (keys.hasNext()) {
                val path = keys.next()
                var value = patch.opt(path)
                if (path in noShiftSet && shift != 0) {
                    value = hexLong(value) - shift
                }
                deepSet(profile, path, value)
            }
        }
        // ロゴのマスク（名前参照）を実データへ差し替える
        profile.optJSONObject("logo")?.let { logo ->
            val maskName = logo.optString("mask")
            if (maskName.isNotEmpty()) {
                logoMasks(context)?.optJSONObject(maskName)?.let { logo.put("maskData", it) }
            }
        }
        profile.put("__code", code)
        profile.put("__memShift", shift)
        File(dir, "map.json").writeText(profile.toString())
        return "map"
    }

    /**
     * ロゴ抽出用のパッチ済み ROM の写しを作る（map.json の logo.patch が対象）。
     * 元のバイト列が一致する（orig が無い場合は 0xFF の埋め草）ときだけ書き換える。
     * 作れたら map.json へ "__logoRom" として絶対パスを記録する。
     */
    private fun makeLogoRom(context: Context, dir: File, e: RomStore.RomEntry) {
        val mapFile = File(dir, "map.json")
        val profile = runCatching { JSONObject(mapFile.readText()) }.getOrNull() ?: return
        val patch = profile.optJSONObject("logo")?.optJSONArray("patch") ?: return
        if (patch.length() == 0) return
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return
        val rom = input.use { it.readBytes() }
        val out = rom.copyOf()
        for (i in 0 until patch.length()) {
            val p = patch.optJSONObject(i) ?: continue
            val addr = hexLong(p.opt("addr"))
            if (addr == 0L) continue
            val off = (addr and 0x1FFFFFF).toInt()
            val bytes = jsonBytes(p.opt("bytes")) ?: continue
            if (off < 0 || off + bytes.size > out.size) return
            val orig = jsonBytes(p.opt("orig"))
            for (j in bytes.indices) {
                val want = orig?.getOrNull(j) ?: 0xFF.toByte()
                if (out[off + j] != want) return // 版が違う ROM には当てない
            }
            bytes.copyInto(out, off)
        }
        val target = File(dir, "logo-rom.gba")
        target.writeBytes(out)
        profile.put("__logoRom", target.absolutePath)
        mapFile.writeText(profile.toString())
    }

    /** JSON の数値配列をバイト列にする（無ければ null） */
    private fun jsonBytes(v: Any?): ByteArray? {
        val a = v as? JSONArray ?: return null
        return ByteArray(a.length()) { i -> (a.optInt(i) and 0xFF).toByte() }
    }

    /** ロゴマスク集（gbads/logo-masks.json）。週1で取り直す */
    private fun logoMasks(context: Context): JSONObject? {
        val f = File(indexDir(context), "logo-masks.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + "gbads/logo-masks.json")?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** 数値でも "0x.." 文字列でもよい */
    private fun hexLong(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16) ?: 0L
        else -> 0L
    }

    /** ドットパス（数値の節は配列の添字）で JSON へ値を置く */
    private fun deepSet(root: JSONObject, dotted: String, value: Any?) {
        val parts = dotted.split('.')
        var cur: Any = root
        for (i in 0 until parts.size - 1) {
            val seg = parts[i]
            val nextIsIndex = parts[i + 1].toIntOrNull() != null
            cur = when (cur) {
                is JSONObject -> {
                    val existing = cur.opt(seg)
                    if (existing is JSONObject || existing is JSONArray) existing
                    else {
                        val created: Any = if (nextIsIndex) JSONArray() else JSONObject()
                        cur.put(seg, created)
                        created
                    }
                }
                is JSONArray -> {
                    val idx = seg.toIntOrNull() ?: return
                    // 巨大な添字で配列を際限なく伸ばさないよう、上限を超える節は適用を打ち切る
                    if (idx < 0 || idx > MAX_PATCH_INDEX) return
                    while (cur.length() <= idx) cur.put(JSONObject())
                    val existing = cur.opt(idx)
                    if (existing is JSONObject || existing is JSONArray) existing
                    else {
                        val created: Any = if (nextIsIndex) JSONArray() else JSONObject()
                        cur.put(idx, created)
                        created
                    }
                }
                else -> return
            }
        }
        val last = parts.last()
        when (cur) {
            is JSONObject -> cur.put(last, value)
            is JSONArray -> {
                val idx = last.toIntOrNull() ?: return
                if (idx < 0 || idx > MAX_PATCH_INDEX) return
                while (cur.length() <= idx) cur.put(JSONObject())
                cur.put(idx, value)
            }
        }
    }

    /** GBADuo 型: 本家（khumam/gba-duo-companions）を最優先し、無ければ当方の置き場を見る */
    private fun resolvePack(context: Context, dir: File, code: String?, crc: String?): String? {
        resolvePackOfficial(context, dir, code)?.let { return it }
        return resolvePackRepo(context, dir, code, crc)
    }

    /**
     * 本家: 索引（companions.json）の games[].gameCode で引く（本家の索引に CRC は無い）。
     * 取得は公式の配布 zip（download）を展開するのが第1経路で、
     * 追加の Lua モジュールや素材も一式そろう。駄目なら raw のパックフォルダから拾う。
     */
    private fun resolvePackOfficial(context: Context, dir: File, code: String?): String? {
        if (code == null) return null
        val idx = officialDuoIndex(context) ?: return null
        val list = idx.optJSONArray("companions") ?: return null
        var hit: JSONObject? = null
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val games = p.optJSONArray("games") ?: continue
            var ok = false
            for (j in 0 until games.length()) {
                if (games.optJSONObject(j)?.optString("gameCode") == code) ok = true
            }
            if (ok) { hit = p; break }
        }
        val entry = hit ?: return null
        val target = File(dir, "pack")
        val zipUrl = entry.optString("download")
        if (zipUrl.isNotEmpty()) {
            val bytes = download(zipUrl)
            if (bytes != null && unzipPack(bytes, target)) return "pack"
        }
        val path = entry.optString("path").takeIf { it.isNotEmpty() && !it.contains("..") && !it.contains("/") } ?: return null
        return if (fetchPackFiles(target, DUO_OFFICIAL_RAW + path + "/")) "pack" else null
    }

    /** 本家の索引（companions.json）。週1で取り直す */
    private fun officialDuoIndex(context: Context): JSONObject? {
        val f = File(indexDir(context), "gbduo-official.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(DUO_OFFICIAL_INDEX)?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** zip を一時フォルダへ展開し、manifest.json のある階層（直下か1階層下）を pack フォルダへ移す */
    private fun unzipPack(bytes: ByteArray, target: File): Boolean {
        val tmp = File(target.parentFile, "pack.tmp")
        var ok = false
        try {
            tmp.deleteRecursively()
            tmp.mkdirs()
            var total = 0L
            var tooBig = false
            var entries = 0
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    // エントリ数の歯止め（読み飛ばす分も含め全件を数える。超えたら容量超過と同じく失敗にする）
                    entries++
                    if (entries > MAX_PACK_ZIP_ENTRIES) { tooBig = true; break }
                    val name = e.name.replace('\\', '/')
                    if (name.contains("..")) continue
                    val out = File(tmp, name).canonicalFile
                    if (!out.path.startsWith(tmp.canonicalPath + File.separator)) continue
                    if (e.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = z.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > 64L * 1024 * 1024) { tooBig = true; break }
                            o.write(buf, 0, n)
                        }
                    }
                    if (tooBig) break
                }
            }
            if (!tooBig) {
                val root = if (File(tmp, "manifest.json").isFile) tmp
                    else tmp.listFiles()?.firstOrNull { File(it, "manifest.json").isFile }
                if (root != null) {
                    target.deleteRecursively()
                    target.mkdirs()
                    root.listFiles()?.forEach { it.copyRecursively(File(target, it.name), overwrite = true) }
                    ok = File(target, "manifest.json").isFile
                }
            }
        } catch (t: Throwable) {
            ok = false
        } finally {
            tmp.deleteRecursively()
        }
        return ok
    }

    /** 当方の置き場: 索引の codes / crc32 で引き、パックのファイルを一式落とす */
    private fun resolvePackRepo(context: Context, dir: File, code: String?, crc: String?): String? {
        val idx = index(context, "gbduo") ?: return null
        val packs = idx.optJSONArray("packs") ?: return null
        var hit: JSONObject? = null
        for (i in 0 until packs.length()) {
            val p = packs.optJSONObject(i) ?: continue
            val codes = p.optJSONArray("codes")
            var ok = false
            if (code != null && codes != null) for (j in 0 until codes.length()) if (codes.optString(j) == code) ok = true
            if (!ok && crc != null) {
                val crcs = p.optJSONArray("crc32")
                if (crcs != null) for (j in 0 until crcs.length()) if (crcs.optString(j).equals(crc, ignoreCase = true)) ok = true
            }
            if (ok) { hit = p; break }
        }
        val rel = hit?.optString("dir")?.takeIf { it.isNotEmpty() } ?: return null
        return if (fetchPackFiles(File(dir, "pack"), REPO_RAW + "gbduo/" + rel + "/")) "pack" else null
    }

    /**
     * base（末尾 / 付き）から manifest.json と、その参照ファイル（レイアウト・スタイル・スクリプト）を落とす。
     * あわせてスクリプト本文の pack.require が使うモジュール（<名前>.lua）も、再帰的に辿って一式落とす
     * （実行側はモジュールが1つでも欠けると読み込み自体が失敗するため）。
     * unzipPack と同じく一時フォルダへ一式落とし、全ファイルが揃ったときにだけ対象フォルダへ移す。
     * 宣言ファイル・モジュールのどれか1つでも取得に失敗したら全体を失敗にし、対象フォルダへは移さない
     * （manifest だけ残ると壊れたパックが「あり」扱いになるため）。
     * 失敗したときは packFetchFailed を立て、resolve が解決済みの印を付けないようにする。
     */
    private fun fetchPackFiles(target: File, base: String): Boolean {
        val ok = fetchPackFilesInner(target, base)
        if (!ok) packFetchFailed = true
        return ok
    }

    private fun fetchPackFilesInner(target: File, base: String): Boolean {
        val manifestBytes = download(base + "manifest.json") ?: return false
        val manifest = runCatching { JSONObject(String(manifestBytes)) }.getOrNull() ?: return false
        // パックの構成ファイル（原本の形式のまま）: レイアウト・スタイル・スクリプト
        val files = linkedSetOf<String>()
        files += manifest.optString("layout", "layout.json")
        manifest.optJSONArray("styles")?.let { a -> for (i in 0 until a.length()) files += a.optString(i) }
        files += manifest.optString("script", "main.lua")
        manifest.optString("gameScript").takeIf { it.isNotEmpty() }?.let { files += it }
        // 宣言された名前が単独ファイル名でないものは取得できないので、その時点で失敗にする
        if (files.any { it.isEmpty() || it.contains("..") || it.contains("/") || it.contains("\\") }) return false
        val tmp = File(target.parentFile, "pack.tmp")
        var ok = false
        try {
            tmp.deleteRecursively()
            tmp.mkdirs()
            File(tmp, "manifest.json").writeBytes(manifestBytes)
            // 宣言ファイルから始め、.lua の本文に出てくる pack.require の対象を幅優先で辿る
            val queue = ArrayDeque<Pair<String, Int>>()
            val queued = mutableSetOf<String>()
            for (name in files) if (queued.add(name)) queue.addLast(name to 0)
            var fetched = 1 // manifest.json 分
            while (queue.isNotEmpty()) {
                val (name, depth) = queue.removeFirst()
                if (fetched >= MAX_PACK_FETCH_FILES) return false
                val bytes = download(base + name) ?: return false
                File(tmp, name).writeBytes(bytes)
                fetched++
                if (name.endsWith(".lua")) {
                    for (m in PACK_REQUIRE_RE.findAll(String(bytes))) {
                        val mod = m.groupValues[1]
                        // 実行側（companion.c の pack.require）と同じ受理条件: 空・「..」・区切り文字を含む名前は対象外
                        if (mod.isEmpty() || mod.contains("..") || mod.contains("/") || mod.contains("\\")) continue
                        val modFile = "$mod.lua"
                        if (modFile !in queued) {
                            if (depth + 1 > MAX_PACK_REQUIRE_DEPTH) return false
                            queued.add(modFile)
                            queue.addLast(modFile to depth + 1)
                        }
                    }
                }
            }
            if (File(tmp, files.first()).isFile) {
                target.deleteRecursively()
                target.mkdirs()
                tmp.listFiles()?.forEach { it.copyRecursively(File(target, it.name), overwrite = true) }
                ok = File(target, "manifest.json").isFile
            }
        } catch (t: Throwable) {
            ok = false
        } finally {
            tmp.deleteRecursively()
        }
        return ok
    }

    /** "gbads/JP/" + "../US/x.json" → "gbads/US/x.json" */
    private fun normalizeRel(baseDir: String, rel: String): String {
        val parts = mutableListOf<String>()
        for (seg in (baseDir + rel).split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts += seg
            }
        }
        return parts.joinToString("/")
    }

    // ---------- PokeDaisy 型 ----------

    /** ROM 全体の SHA-1（原本 PokeDaisy の版識別と同じ）。ストリームで読み、メモリには載せない */
    private fun sha1Of(context: Context, e: RomStore.RomEntry): String? = runCatching {
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val md = java.security.MessageDigest.getInstance("SHA-1")
        input.use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** ROM 先頭 0x200 バイト（GBA コード 0xAC / 版数 0xBC / GB コード 0x13F を読む） */
    private fun headerOf(context: Context, e: RomStore.RomEntry): ByteArray? = runCatching {
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val head = ByteArray(0x200)
        var off = 0
        input.use { s ->
            while (off < head.size) {
                val n = s.read(head, off, head.size - off)
                if (n <= 0) break
                off += n
            }
        }
        if (off < 0x150) null else head.copyOf(off)
    }.getOrNull()

    private fun daisyIndex(context: Context): JSONObject? {
        val f = File(indexDir(context), "daisy.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + "daisy/index.json")?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** 名前表（daisy/names/<名前>.json）。索引フォルダに共用キャッシュする */
    private fun daisyNames(context: Context, name: String): JSONObject? {
        if (name.isEmpty() || name.contains("/") || name.contains("..")) return null
        val dir = File(indexDir(context), "daisy-names").apply { mkdirs() }
        val f = File(dir, "$name.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + "daisy/names/$name.json")?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** Gen 3 の成長率・経験値表（daisy/exp.json）。BOXES のレベル・能力計算に使う */
    private fun daisyExp(context: Context): JSONObject? {
        val f = File(indexDir(context), "daisy-exp.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + "daisy/exp.json")?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** daisy/ 直下の共用ファイル（カード表・ガイド・操作データ。索引フォルダに共用キャッシュする） */
    private fun daisySharedFile(context: Context, rel: String): JSONObject? {
        if (rel.isEmpty() || rel.contains("..")) return null
        val f = File(indexDir(context), "daisy-shared-" + rel.replace('/', '_'))
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + "daisy/" + rel)?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    private fun daisyConfigFile(context: Context, rel: String): JSONObject? {
        if (rel.isEmpty() || rel.contains("..")) return null
        val f = File(indexDir(context), "daisy-" + rel.replace('/', '_'))
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + "daisy/" + rel)?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** 名前の照合用の形（RepoArt の norm と同じ: 括弧書きを外し、英字は小文字にし、英数字と日本語の文字だけを残す） */
    private fun daisyNameNorm(s: String): String = s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
        .replace("&", "and").lowercase()
        .filter { it.isLetterOrDigit() }

    /**
     * ロムハック項目との名前の当たり（RepoArt の hackNameHit と同じ判定）。
     * 正規化済みの登録名 t とファイル名 q: 一致、ファイル名が登録名を含む、
     * または（ファイル名が5文字以上で）登録名がファイル名を含む、のいずれかで当たる。
     */
    private fun daisyNameHit(t: String, q: String): Boolean {
        if (t.length < 4 || q.length < 4) return false
        if (t == q || q.contains(t) || (q.length >= 5 && t.contains(q))) return true
        val t2 = t.replace("ポケットモンスター", "ポケモン")
        val q2 = q.replace("ポケットモンスター", "ポケモン")
        return t2 == q2 || q2.contains(t2) || (q2.length >= 5 && t2.contains(q2))
    }

    /**
     * PokeDaisy 型: 原本の識別と同じ順で照合する。
     * (1) SHA-1 の完全一致（GB/GBC・GBA ハック・英語小売）、
     * (2) 索引の matchNames への名前の当たり（ヘッダーの題名とコードが基盤ゲームのままの
     *     ハックロム用。基盤ゲームのコード＋版数より先に見る）、
     * (3) GBA のゲームコード＋版数（小売とその翻訳移植）、
     * (4) 英語小売（FireRed / Emerald）は SHA-1 集合からコードと版数で設定を選ぶ。
     * 見つかれば、設定と名前表を daisy.json 1 ファイルにまとめて romDir へ置く。
     */
    private fun resolveDaisy(context: Context, dir: File, e: RomStore.RomEntry): String? {
        val idx = daisyIndex(context)
        if (idx == null) { daisyFetchFailed = true; return null }
        val games = idx.optJSONArray("games") ?: return null
        val sha = sha1Of(context, e)
        val head = headerOf(context, e)
        val gbaCode = head?.let {
            if (it.size >= 0xB0) String(it, 0xAC, 4, Charsets.US_ASCII).trim { c -> c <= ' ' || c == '\u0000' } else null
        }
        val rev = head?.let { if (it.size > 0xBC) it[0xBC].toInt() and 0xFF else -1 } ?: -1
        var game: JSONObject? = null
        var bySha = false
        var byName = false
        if (sha != null) {
            for (i in 0 until games.length()) {
                val g = games.optJSONObject(i) ?: continue
                val shas = g.optJSONArray("sha1s") ?: continue
                for (j in 0 until shas.length()) if (shas.optString(j) == sha) { game = g; bySha = true; break }
                if (game != null) break
            }
        }
        if (game == null) {
            // 名前での照合: ヘッダーの題名・コードが基盤ゲームのままのハックは、
            // コード＋版数では基盤ゲームと区別できないため、ファイル名で引く
            val q = daisyNameNorm(e.nameWithoutExtension)
            if (q.length >= 4) {
                for (i in 0 until games.length()) {
                    val g = games.optJSONObject(i) ?: continue
                    val keys = g.optJSONArray("matchNames") ?: continue
                    for (j in 0 until keys.length()) {
                        if (daisyNameHit(daisyNameNorm(keys.optString(j)), q)) { game = g; byName = true; break }
                    }
                    if (game != null) break
                }
            }
        }
        if (game == null && gbaCode != null) {
            for (i in 0 until games.length()) {
                val g = games.optJSONObject(i) ?: continue
                val codes = g.optJSONArray("codes") ?: continue
                for (j in 0 until codes.length()) {
                    val c = codes.optJSONObject(j) ?: continue
                    if (c.optString("code") == gbaCode && c.optInt("rev", -1) == rev) { game = g; break }
                }
                if (game != null) break
            }
        }
        val g = game ?: return null
        // 設定ファイルの取得（gen3 は単体ファイル、gen1/gen2 は全設定入りのファイルから切り出す）
        var configRel = g.optString("config")
        var configKey: String? = null
        if (configRel.contains("#")) {
            configKey = configRel.substringAfter("#")
            configRel = configRel.substringBefore("#")
        }
        // 小売カートでだけ差し替える設定（LeafGreen の小売版）
        val shinyRetail = idx.optJSONArray("shinyRetailSha1s")
        val isRetailHash = sha != null && shinyRetail != null &&
            (0 until shinyRetail.length()).any { shinyRetail.optString(it) == sha }
        if (isRetailHash) g.optString("retailVariant").takeIf { it.isNotEmpty() }?.let { variant ->
            configRel = "gen3/$variant.json"; configKey = null
        }
        val fetchedConfig = daisyConfigFile(context, configRel)
        if (fetchedConfig == null) { daisyFetchFailed = true; return null }
        var config: JSONObject = fetchedConfig
        if (configKey != null) {
            config = config.optJSONObject("configs")?.optJSONObject(configKey) ?: return null
        }
        if (g.optBoolean("retailEn")) {
            // 英語小売: コードと版数で設定を選ぶ（原本の retail 判定と同じ）。
            // BOXES のポインタは原本どおり SaveBlock2 ポインタ + 4 で補う
            val rel = when {
                gbaCode == "BPEE" -> "gen3/emerald_retail.json"
                rev >= 1 -> "gen3/firered_rev1.json"
                else -> "gen3/firered_rev0_retail.json"
            }
            val retailConfig = daisyConfigFile(context, rel)
            if (retailConfig == null) { daisyFetchFailed = true; return null }
            config = retailConfig
            if ((config.optLong("pokemonStoragePtr", 0)) == 0L) {
                config.put("pokemonStoragePtr", config.optLong("saveBlock2Ptr", 0) + 4)
            }
        } else if (!bySha && !byName && (config.optLong("pokemonStoragePtr", 0)) != 0L && !isRetailHash) {
            // コード＋版数だけで一致した非小売 ROM には BOXES を出さない（原本の門番と同じ）。
            // 名前で当たった項目は、そのハック専用の項目なので SHA-1 一致と同じ扱いにする
            config.put("pokemonStoragePtr", 0)
        }
        // 名前表をまとめる。索引に載っている名前表が1つでも取れなければ、欠けたままの
        // daisy.json は書かず、取得失敗としてやり直しに回す（欠けた表は表示から名前が消えるため）
        val names = JSONObject()
        val want = g.optJSONObject("names")
        if (want != null) for (kind in listOf("species", "items", "moves", "mapsec")) {
            val name = want.optString(kind)
            if (name.isNotEmpty()) {
                val table = daisyNames(context, name)
                if (table == null) { daisyFetchFailed = true; return null }
                names.put(kind, table)
            }
        }
        if (g.optBoolean("retailEn") && gbaCode == "BPEE") {
            // 英語小売エメラルドは索引のファイアレッド用（カントー）ではなくホウエンの地名表を使う
            val hoenn = daisyNames(context, "mapSecDataEmerald")
            if (hoenn == null) { daisyFetchFailed = true; return null }
            names.put("mapsec", hoenn)
        }
        val out = JSONObject()
        out.put("game", g)
        out.put("config", config)
        out.put("names", names)
        // 共用ファイルは、設定・名前表と同じく、1つでも取れなければ欠けたままの
        // daisy.json は書かず取得失敗としてやり直しに回す（欠けた状態が解決済みの
        // 印で24時間固定され、操作・ガイドが黙って欠けるのを防ぐため）
        val exp = daisyExp(context)
        if (exp == null) { daisyFetchFailed = true; return null }
        out.put("exp", exp)
        // カードの地域図鑑表（CARD の全項目計算に使う）
        val cardTables = daisySharedFile(context, "card-tables.json")
        if (cardTables == null) { daisyFetchFailed = true; return null }
        out.put("cardTables", cardTables)
        // 書き込み操作のデータ（索引に actions があるゲームだけ）
        val actionsRel = g.optString("actions")
        if (actionsRel.isNotEmpty()) {
            val actions = daisySharedFile(context, actionsRel)
            if (actions == null) { daisyFetchFailed = true; return null }
            out.put("actions", actions)
        }
        // 手書きガイドのデータ（索引に guide があるゲームだけ）
        val guideRel = g.optString("guide")
        if (guideRel.isNotEmpty()) {
            val guide = daisySharedFile(context, guideRel)
            if (guide == null) { daisyFetchFailed = true; return null }
            out.put("guide", guide)
        }
        // ガイドの進行読み取り用 RAM アドレス（第1世代の言語別シフト等、ゲームごとに違う分）
        g.optJSONObject("guideRam")?.let { out.put("guideRam", it) }
        out.put("attribution", idx.optString("attribution"))
        File(dir, "daisy.json").writeText(out.toString())
        return "daisy"
    }

    /** 文字列の JSON 配列を List にする小物（索引・manifest 共用） */
    fun stringList(a: JSONArray?): List<String> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
    }
}
