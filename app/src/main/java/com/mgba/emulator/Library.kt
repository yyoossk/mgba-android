package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.io.File
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** ROM 一覧：検索・並べ替え・お気に入り */
object Library {
    const val SORT_RECENT = 0
    const val SORT_NAME = 1
    const val SORT_PLATFORM = 2
    const val SORT_ADDED = 3
    /** ドラッグで並べ替えた手動の順序（manualOrder に保存した並び） */
    const val SORT_MANUAL = 4
    /** プレイ時間の長い順（並べ替えダイアログの選択肢の並びとは別に、値は 5。4 は手動が使っている） */
    const val SORT_PLAYTIME = 5

    private const val KEY_MANUAL_ORDER = "manualOrder"
    /** お気に入りだけの並び順（favoritesOrder に保存した並び。3 つのメニューのお気に入り表示で共通） */
    private const val KEY_FAVORITES_ORDER = "favoritesOrder"

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    /*
     * プロセスをまたいで両方が書く項目（並び順 "sort"、お気に入り "favorites" と
     * その並び "favoritesOrder"、コレクションの所属 "collectionMembers:<id>" と
     * 表紙 "collectionCover:<id>"、隠したゲーム "hidden"、コレクション一覧
     * "collections"）を、保存ファイルからこのプロセスの写しへ読み直す。
     * "hidden" と "collections" は書くのは本体プロセス（個別メニュー）だけだが、
     * 棚側が対象外のまま写し全体を書き戻すと、本体で隠したゲームや作った
     * コレクションが巻き戻るため、合わせ直しの対象に入れる。
     *
     * SharedPreferences はプロセスごとに読み込んで保持するため、相手のプロセス
     * （棚 :cart3d ⇔ 本体）が書いた値は、このプロセスの写しには反映されない。
     * そのまま読むと古い値で表示がずれ、そのまま書くと写し全体がファイルへ
     * 書き戻され、相手の変更が黙って巻き戻る。そこで、読み取りと書き込みの
     * 入口（本体: refresh・openCart3d・棚の結果の受け取り・並び順の選択、
     * 棚: onResume・パネルの書き込み、個別メニュー: onCreate）でこの読み直しを挟む。
     * ファイルからの読みは FreshPrefs（ファイルが読めないときは何もしない）。
     *
     * 読み直しが自分の書き込みを巻き戻さないよう、対象項目の書き込みは
     * apply() ではなく commit() でファイルまで同期させる（toggleFavorite 等の
     * 書き込み側の流儀）。対象外の項目（片方のプロセスだけが書くもの）は触らない。
     */
    fun syncCrossKeysFromFile(context: Context, p: SharedPreferences) {
        val snap = FreshPrefs.snapshot(context, "library") ?: return
        val cur = p.all
        val keys = ArrayList<String>()
        keys += "sort"
        keys += "favorites"
        keys += KEY_FAVORITES_ORDER
        keys += "hidden"
        keys += "collections"
        for (k in snap.keys) if (k.startsWith("collectionMembers:") || k.startsWith("collectionCover:")) keys += k
        for (k in cur.keys) {
            if ((k.startsWith("collectionMembers:") || k.startsWith("collectionCover:")) && k !in keys) keys += k
        }
        val e = p.edit()
        var touched = false
        for (k in keys) {
            if (!snap.containsKey(k)) {
                // ファイルに無い＝相手が消した（表紙を既定に戻した・コレクションを
                // 消した等）。写しに残っていたら消す（古い値を蘇らせない）
                if (cur.containsKey(k)) { e.remove(k); touched = true }
                continue
            }
            val v = snap[k] ?: continue
            if (v == cur[k]) continue
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toHashSet())
                else -> continue
            }
            touched = true
        }
        if (touched) e.commit()
    }

    /*
     * 保存値が壊れていても落ちないようにする。getStringSet は、同じ名前で違う型の値が
     * 入っていると ClassCastException を投げる（古い版の書き方や保存の破損）。
     * そのときは「お気に入り無し」として読み、次の toggleFavorite / pruneFavorites の
     * 書き込みで正しい形に戻る
     */
    fun favorites(p: SharedPreferences): Set<String> =
        runCatching { p.getStringSet("favorites", emptySet()) }.getOrNull()
            ?.filterIsInstance<String>()?.toSet() ?: emptySet()

    fun toggleFavorite(p: SharedPreferences, name: String): Boolean {
        val set = HashSet(favorites(p))
        val on = !set.remove(name)
        if (on) set += name
        // プロセスをまたぐ項目は commit() でファイルまで同期させる
        // （syncCrossKeysFromFile の説明を参照）
        p.edit().putStringSet("favorites", set).commit()
        // お気に入りを外したら、並び順からも落とす（また入れたときは末尾に付く）
        if (!on) {
            val order = favoritesOrder(p)
            if (name in order) setFavoritesOrder(p, order.filter { it != name })
        }
        return on
    }

    /** お気に入りの状態を指定して書く（複数選択でまとめて付け外しするとき用。toggleFavorite と同じ保存に書く） */
    fun setFavorite(p: SharedPreferences, name: String, on: Boolean) {
        val set = HashSet(favorites(p))
        if (on) set += name else set -= name
        p.edit().putStringSet("favorites", set).commit()
        // お気に入りを外したら、並び順からも落とす（また入れたときは末尾に付く）
        if (!on) {
            val order = favoritesOrder(p)
            if (name in order) setFavoritesOrder(p, order.filter { it != name })
        }
    }

    /*
     * 一覧にもう無いゲームのお気に入りを掃除する。消したゲームの名前が残っていると、
     * 実際のお気に入りが 0 件でも「集合が空でない」判定の一覧とボックスは
     * お気に入りタブを出し続け、ゲームごとの印で判定する 3D 側と食い違っていた
     */
    fun pruneFavorites(p: SharedPreferences, validNames: Set<String>) {
        val cur = favorites(p)
        if (cur.isNotEmpty()) {
            val kept = cur.filterTo(HashSet()) { it in validNames }
            if (kept.size != cur.size) p.edit().putStringSet("favorites", kept).commit()
        }
        // お気に入りの並び順からも、消えたゲームを落とす
        val order = favoritesOrder(p)
        if (order.isNotEmpty()) {
            val keptOrder = order.filter { it in validNames }
            if (keptOrder.size != order.size) setFavoritesOrder(p, keptOrder)
        }
    }

    // ---- 隠したゲーム（表示だけの絞り込み。セーブ・設定・記録などのデータには一切触らない） ----

    /** 隠したゲーム（ROM 名の集合。お気に入りと同じ読み方で、壊れていても落ちない） */
    fun hidden(p: SharedPreferences): Set<String> =
        runCatching { p.getStringSet("hidden", emptySet()) }.getOrNull()
            ?.filterIsInstance<String>()?.toSet() ?: emptySet()

    /** 隠す／戻すを指定して書く（お気に入りの setFavorite と同じ流儀） */
    fun setHidden(p: SharedPreferences, name: String, on: Boolean) {
        val set = HashSet(hidden(p))
        if (on) set += name else set -= name
        // プロセスをまたぐ項目は commit() でファイルまで同期させる
        // （syncCrossKeysFromFile の説明を参照）
        p.edit().putStringSet("hidden", set).commit()
    }

    /**
     * 一覧にもう無いゲームを、手動の並び順（manualOrder）からも掃除する（ほかの prune と同じ役目）。
     * setManualOrder は並び順の方式まで「手動」に変えてしまうので、ここでは値だけを書き直す
     */
    fun pruneManualOrder(p: SharedPreferences, validNames: Set<String>) {
        val order = manualOrder(p)
        if (order.isEmpty()) return
        val kept = order.filter { it in validNames }
        if (kept.size == order.size) return
        val arr = org.json.JSONArray()
        for (n in kept) arr.put(n)
        p.edit().putString(KEY_MANUAL_ORDER, arr.toString()).apply()
    }

    /** 一覧にもう無いゲームを、隠した記録からも掃除する（お気に入りの pruneFavorites と同じ役目） */
    fun pruneHidden(p: SharedPreferences, validNames: Set<String>) {
        val cur = hidden(p)
        if (cur.isNotEmpty()) {
            val kept = cur.filterTo(HashSet()) { it in validNames }
            if (kept.size != cur.size) p.edit().putStringSet("hidden", kept).apply()
        }
    }

    /**
     * ファイル名の変更（RomRename）に合わせて、この保存（「library」）の中のゲーム名で引く記録を
     * 旧名から新名へ付け替える。対象は、お気に入り・隠した集合、手動の並び順（全体・お気に入り・
     * コレクションの中）の JSON の中の名前、コレクションの所属と表紙、初めて見た時刻、
     * カートリッジの色の記録（CartColors の cartColor: / cartAuto:）。
     * 付け替え先に同じ名前の記録が既にある場合は、集合と並びでは新しい名前で 1 件にまとめる
     */
    fun renameGame(p: SharedPreferences, oldName: String, newName: String) {
        if (oldName == newName) return
        val all = p.all
        if (all.isEmpty()) return
        val e = p.edit()
        var touched = false
        fun moveKeyed(key: String, value: Any?) {
            val nk = key.removeSuffix(oldName) + newName
            if (!all.containsKey(nk)) {
                when (value) {
                    is Long -> e.putLong(nk, value)
                    is Int -> e.putInt(nk, value)
                    is Boolean -> e.putBoolean(nk, value)
                    is Float -> e.putFloat(nk, value)
                    is String -> e.putString(nk, value)
                    is Set<*> -> e.putStringSet(nk, value.filterIsInstance<String>().toHashSet())
                }
            }
            e.remove(key)
            touched = true
        }
        for ((key, value) in all) {
            when {
                key == "favorites" || key == "hidden" || key.startsWith("collectionMembers:") -> {
                    val set = (value as? Set<*>)?.filterIsInstance<String>() ?: continue
                    if (oldName in set) {
                        e.putStringSet(key, set.mapTo(HashSet()) { if (it == oldName) newName else it })
                        touched = true
                    }
                }
                key == KEY_MANUAL_ORDER || key == KEY_FAVORITES_ORDER || key.startsWith("manualOrderCol:") -> {
                    val raw = value as? String ?: continue
                    val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: continue
                    var hit = false
                    var newEmitted = false
                    val out = org.json.JSONArray()
                    for (i in 0 until arr.length()) {
                        val n = arr.optString(i)
                        val nn = if (n == oldName) { hit = true; newName } else n
                        // 新しい名前が古い記録として既に並びに残っていたら、付け替え分と二重にしない
                        if (nn == newName) {
                            if (newEmitted) continue
                            newEmitted = true
                        }
                        out.put(nn)
                    }
                    if (hit) {
                        e.putString(key, out.toString())
                        touched = true
                    }
                }
                key.startsWith("collectionCover:") -> {
                    if (value == oldName) {
                        e.putString(key, newName)
                        touched = true
                    }
                }
                key == "firstSeen:$oldName" || key == "cartColor:$oldName" || key == "cartAuto:$oldName" -> moveKeyed(key, value)
            }
        }
        // お気に入り・所属・表紙（プロセスをまたぐ項目）を含む書き換えなので commit() で同期させる
        if (touched) e.commit()
    }

    /*
     * 0 = GBA、1 = ゲームボーイカラー、2 = ゲームボーイ。
     * GB と GBC は拡張子ではなく、ROM のヘッダー（0x143 の CGB フラグ）で分ける。
     *   0x80（ゲームボーイ＆カラー両対応として発売されたもの）・0xC0（カラー専用） → ゲームボーイカラー
     *   それ以外（0x00 など、カラー発売前のもの・両対応として発売されたもの以外） → ゲームボーイ
     * ヘッダーは RomStore.headerBytes で読むので、アプリ内に取り込んだ ROM でも
     * フォルダの ROM（uri だけのもの）でも同じ判定になる。
     * 前はファイルのある ROM しかヘッダーを読んでおらず、フォルダの ROM は拡張子で
     * 分けていたため、拡張子と中身が食い違うと違うタブに入っていた。
     * ヘッダーが読めないときだけ、拡張子で決める（従来どおり）。
     */
    // 覚えるのは最近の 4096 件まで（前は際限なく増え続けた）。読み書きは鍵で守る。
    // 512 のときは、1000 件級のライブラリで並べ替えのたびに覚えた分が押し出され、
    // そのたびにヘッダーを開き直していた（4096 なら通常のライブラリは丸ごと残る）
    private val gbcCache = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 4096
    }

    fun platformOf(store: RomStore, e: RomStore.RomEntry): Int {
        when (e.extension) {
            "gba", "agb", "mb" -> return 0
        }
        val byExt = if (e.extension == "gbc" || e.extension == "cgb") 1 else 2
        val f = e.file
        val key = when {
            f != null -> f.path + "@" + f.length() + "@" + f.lastModified()
            e.uri != null -> "uri:" + e.uri.toString() + "@" + e.name
            else -> return byExt
        }
        synchronized(gbcCache) { gbcCache[key] }?.let { return it }
        val h = store.headerBytes(e)
        val v = if (h != null && h.size > 0x143) {
            when (h[0x143].toInt() and 0xFF) {
                0x80, 0xC0 -> 1
                else -> 2
            }
        } else byExt
        synchronized(gbcCache) { gbcCache[key] = v }
        return v
    }

    /**
     * 絞り込み（名前の一部・お気に入りだけ・隠したゲームを除く）と並べ替え。お気に入りはいつも上（手動の順序のときは並べ替えた順そのまま）。
     * 隠したゲームはここで落とすので、この arrange を通る面（シンプルな一覧・ボックスメニュー・3D の棚への受け渡し・
     * 名前検索）からは全部消える。コレクションの絞り込みは呼び出し側がこの結果へ重ねるため、そちらからも消える。
     * データそのものには触らない（並び変え画面・重複探し・使用容量のような道具系の面は arrange を通らないので従来どおり見える）
     */
    fun arrange(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>, query: String): List<RomStore.RomEntry> {
        val fav = favorites(p)
        val onlyFav = runCatching { p.getBoolean("onlyFavorites", false) }.getOrDefault(false)
        val hidden = hidden(p)
        val rawQ = query.trim()
        if (rawQ.isEmpty()) {
            val filtered = list.filter { (!onlyFav || it.name in fav) && it.name !in hidden }
            return sortedEntries(store, p, filtered)
        }
        // 探す言葉に合うものを、合う強さ（段）ごとに分けてから、段の中を従来どおり並べ替える。
        // 段0＝ファイル名・表示名にそのまま含まれる（従来の探し方）、段1＝かな・記号などを
        // そろえた形で含まれる、段2＝ヘッダーの名前・ローマ字とかなの読み替えで含まれる。
        // 強い段が必ず前に来るので、ぴったり合うものが弱い一致に埋もれることはない
        val q = NameSearch.Query(rawQ)
        val tiers = Array(3) { ArrayList<RomStore.RomEntry>() }
        for (e in list) {
            if (onlyFav && e.name !in fav) continue
            if (e.name in hidden) continue
            val t = NameSearch.tier(q, e.name, store.displayTitle(e.name)) { headerTitle(store, e) } ?: continue
            tiers[t] += e
        }
        val out = ArrayList<RomStore.RomEntry>(list.size)
        for (t in tiers) if (t.isNotEmpty()) out += sortedEntries(store, p, t)
        return out
    }

    // ヘッダーの中にあるゲームの名前（GB は 0x134〜、GBA は 0xA0〜）。検索の読み替えに使う。
    // 覚えるのは最近の 512 件まで（platformOf と同じ鍵の付け方）。読み書きは鍵で守る
    private val titleCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 512
    }

    /**
     * ヘッダーの名前（読めない・ファイルが無いときは null）。
     * フォルダの ROM（uri だけのもの）は開くのが重いので対象にしない（ファイル名と表示名で探す）
     */
    fun headerTitle(store: RomStore, e: RomStore.RomEntry): String? {
        val f = e.file ?: return null
        val key = f.path + "@" + f.length() + "@" + f.lastModified()
        synchronized(titleCache) { titleCache[key] }?.let { return it.ifEmpty { null } }
        val h = store.headerBytes(e) ?: return null
        val raw = if (platformOf(store, e) == 0) {
            if (h.size > 0xA0) String(h, 0xA0, minOf(12, h.size - 0xA0), Charsets.US_ASCII) else ""
        } else {
            if (h.size > 0x134) String(h, 0x134, minOf(16, h.size - 0x134), Charsets.US_ASCII) else ""
        }
        val title = raw.trim('\u0000', ' ')
        synchronized(titleCache) { titleCache[key] = title }
        return title.ifEmpty { null }
    }

    /** 並べ替えだけ（絞り込みなし）。手動の順序が選ばれているときは、その順序が最優先 */
    fun sortedEntries(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>): List<RomStore.RomEntry> =
        sortedEntries(store, p, list, runCatching { p.getInt("sort", SORT_RECENT) }.getOrDefault(SORT_RECENT))

    /** 並べ替えの方式を呼び出し側が決める版（並び変え画面のプレビュー用。保存値は読まない） */
    fun sortedEntries(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>, mode: Int): List<RomStore.RomEntry> {
        val base: List<RomStore.RomEntry>
        if (mode == SORT_MANUAL) {
            val manual = manualOrder(p)
            if (manual.isNotEmpty()) {
                val idx = HashMap<String, Int>(manual.size)
                manual.forEachIndexed { i, n -> idx[n] = i }
                // 比べるための値は先に 1 件ずつそろえる（比べるたびに読み直すと、件数が多いとき何万回にもなる）
                val played = HashMap<String, Long>(list.size)
                val lower = HashMap<String, String>(list.size)
                for (e in list) { played[e.name] = store.lastPlayed(e.name); lower[e.name] = e.name.lowercase() }
                // 手動の順序に無い ROM（あとから追加したもの）は末尾に、最近遊んだ順で付ける
                base = list.sortedWith(compareBy<RomStore.RomEntry> { idx[it.name] ?: Int.MAX_VALUE }
                    .thenByDescending { played[it.name] ?: 0L }.thenBy { lower[it.name] })
                return applyFavoritesOrder(p, base)
            }
        }
        val fav = favorites(p)
        // 比べるための値は先に 1 件ずつそろえる（前は比べるたびに、最終プレイ日時を
        // 読み直し、名前を小文字化し、機種の判定でヘッダーを開いていた。並びの意味は従来と全く同じ）
        val lower = HashMap<String, String>(list.size)
        for (e in list) lower[e.name] = e.name.lowercase()
        val byMode: Comparator<RomStore.RomEntry> = when (mode) {
            SORT_NAME -> compareBy { lower[it.name] }
            SORT_PLATFORM -> {
                val platform = HashMap<String, Int>(list.size)
                for (e in list) platform[e.name] = platformOf(store, e)
                compareBy<RomStore.RomEntry> { platform[it.name] ?: 2 }.thenBy { lower[it.name] }
            }
            SORT_ADDED -> {
                val added = HashMap<String, Long>(list.size)
                for (e in list) added[e.name] = e.file?.lastModified() ?: 0L
                compareByDescending<RomStore.RomEntry> { added[it.name] ?: 0L }.thenBy { lower[it.name] }
            }
            // プレイ時間の長い順。同点（未プレイの 0 同士を含む）は既定の並び（最近遊んだ順→名前）で分ける
            SORT_PLAYTIME -> {
                val ptime = HashMap<String, Long>(list.size)
                val played = HashMap<String, Long>(list.size)
                for (e in list) { ptime[e.name] = store.playTimeMs(e.name); played[e.name] = store.lastPlayed(e.name) }
                compareByDescending<RomStore.RomEntry> { ptime[it.name] ?: 0L }
                    .thenByDescending { played[it.name] ?: 0L }.thenBy { lower[it.name] }
            }
            else -> {
                val played = HashMap<String, Long>(list.size)
                for (e in list) played[e.name] = store.lastPlayed(e.name)
                compareByDescending<RomStore.RomEntry> { played[it.name] ?: 0L }.thenBy { lower[it.name] }
            }
        }
        base = list.sortedWith(compareBy<RomStore.RomEntry> { if (it.name in fav) 0 else 1 }.then(byMode))
        return applyFavoritesOrder(p, base)
    }

    /**
     * お気に入り同士の並びを、専用の順序（favoritesOrder）に合わせる。
     * お気に入りが占める場所はそのままに、中身の順番だけ入れ替えるので、
     * 「すべて」の見え方は変えずに、3 つのメニューのお気に入り表示（タブ・絞り込み）の
     * 並びがどこでも同じになる。順序に無いお気に入りは、今の並びのまま後ろに置く
     */
    private fun applyFavoritesOrder(p: SharedPreferences, list: List<RomStore.RomEntry>): List<RomStore.RomEntry> {
        val order = favoritesOrder(p)
        if (order.isEmpty()) return list
        val fav = favorites(p)
        if (fav.isEmpty()) return list
        val favs = list.filter { it.name in fav }
        if (favs.size < 2) return list
        val idx = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, n -> idx[n] = i }
        val sortedFavs = favs.sortedBy { idx[it.name] ?: Int.MAX_VALUE } // sortedBy は安定：順序に無いものは今の並びを保つ
        val it = sortedFavs.iterator()
        return list.map { e -> if (e.name in fav) it.next() else e }
    }

    /** ドラッグで並べ替えた順序（ROM 名の並び）。JSON の配列で保存する */
    fun manualOrder(p: SharedPreferences): List<String> {
        // getString 自体も、違う型の値が入っていると例外になるので読み取りごと守る
        return runCatching {
            val raw = p.getString(KEY_MANUAL_ORDER, null) ?: return@runCatching emptyList()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    /** 並べ替えた順序を保存し、並べ替えの方式も「手動」にする（ほかの方式を選べば、その方式が優先される） */
    fun setManualOrder(p: SharedPreferences, names: List<String>) {
        val arr = org.json.JSONArray()
        for (n in names) arr.put(n)
        // "sort" も一緒に書くので、プロセスをまたぐ項目として commit() で同期させる
        p.edit().putString(KEY_MANUAL_ORDER, arr.toString()).putInt("sort", SORT_MANUAL).commit()
    }

    /** お気に入りだけの並び順（ROM 名の並び）。manualOrder と同じく JSON の配列で保存する */
    fun favoritesOrder(p: SharedPreferences): List<String> {
        return runCatching {
            val raw = p.getString(KEY_FAVORITES_ORDER, null) ?: return@runCatching emptyList()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    /** お気に入りの並び順を保存する（全体の並べ替え方式は変えない。お気に入り同士の順番だけの記録） */
    fun setFavoritesOrder(p: SharedPreferences, names: List<String>) {
        val arr = org.json.JSONArray()
        for (n in names) arr.put(n)
        p.edit().putString(KEY_FAVORITES_ORDER, arr.toString()).commit()
    }

    // ---- コレクションの中だけの手動の順序（コレクションがあるときだけ意味を持つ） ----
    // 全体の手動の順序（manualOrder）とは別の記録にし、コレクションごとに独立させる。
    // 複数のコレクションに入っているゲームは、コレクションごとに別の位置を持てる。
    // 全体の順序・ほかのコレクションの順序・ほかの並べ替え方式には一切触らない。

    private fun collectionOrderKey(id: String) = "manualOrderCol:$id"

    /** そのコレクションの中だけの手動の順序（ROM 名の並び。manualOrder と同じく JSON の配列） */
    fun collectionManualOrder(p: SharedPreferences, id: String): List<String> {
        return runCatching {
            val raw = p.getString(collectionOrderKey(id), null) ?: return@runCatching emptyList()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    /** コレクションの中の順序を保存する（全体の並べ替え方式は変えない。使うのは、そのコレクションを手動の順序で見るときだけ） */
    fun setCollectionManualOrder(p: SharedPreferences, id: String, names: List<String>) {
        val arr = org.json.JSONArray()
        for (n in names) arr.put(n)
        // ほかの並びの保存（setManualOrder・setFavoritesOrder）と同じく commit() で
        // ファイルまで同期させる（保存直後にプロセスが終わっても記録が残るように）
        p.edit().putString(collectionOrderKey(id), arr.toString()).commit()
    }

    /**
     * コレクション表示の並びへ、そのコレクションの手動の順序を重ねる。
     * 並べ替え方式が「手動」で、そのコレクションの順序が記録されているときだけ効く。
     * 順序に無いゲームは、いまの並びのまま後ろに置く（全体の手動の順序と同じ考え方）。
     * コレクションが 1 つも無い・順序が無いときは、渡された並びをそのまま返す
     */
    fun applyCollectionOrder(p: SharedPreferences, id: String, list: List<RomStore.RomEntry>): List<RomStore.RomEntry> {
        if (list.size < 2) return list
        if (runCatching { p.getInt("sort", SORT_RECENT) }.getOrDefault(SORT_RECENT) != SORT_MANUAL) return list
        val order = collectionManualOrder(p, id)
        if (order.isEmpty()) return list
        val idx = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, n -> idx[n] = i }
        return list.sortedWith(compareBy { idx[it.name] ?: Int.MAX_VALUE }) // sortedWith は安定：順序に無いものは今の並びを保つ
    }

    // ---- コレクション（利用者が作る分類。お気に入りと同じ「library」の保存に、お気に入りと同じ ROM 名の鍵で持つ） ----

    /** コレクション 1 つ（id は作ったときに決まる不変の印。名前を変えても所属は付いてくる） */
    data class Collection(val id: String, val name: String)

    private const val KEY_COLLECTIONS = "collections"
    private const val KEY_COLLECTION_FILTER = "collectionFilter"
    private fun membersKey(id: String) = "collectionMembers:$id"

    /** コレクションの一覧（作った順）。保存値が壊れていても落ちないよう守る（お気に入りと同じ） */
    fun collections(p: SharedPreferences): List<Collection> =
        runCatching { collectionsFromRaw(p.getString(KEY_COLLECTIONS, null)) }.getOrDefault(emptyList())

    /** 保存値そのもの（"collections" の JSON 文字列）からコレクションの一覧を作る。collections の中身 */
    fun collectionsFromRaw(raw: String?): List<Collection> = runCatching {
        val r = raw ?: return@runCatching emptyList()
        val arr = org.json.JSONArray(r)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val name = o.optString("name")
            if (id.isEmpty() || name.isEmpty()) null else Collection(id, name)
        }
    }.getOrDefault(emptyList())

    private fun saveCollections(p: SharedPreferences, list: List<Collection>) {
        val arr = org.json.JSONArray()
        for (c in list) arr.put(org.json.JSONObject().put("id", c.id).put("name", c.name))
        // プロセスをまたぐ項目は commit() でファイルまで同期させる
        // （syncCrossKeysFromFile の説明を参照）
        p.edit().putString(KEY_COLLECTIONS, arr.toString()).commit()
    }

    fun collection(p: SharedPreferences, id: String): Collection? = collections(p).firstOrNull { it.id == id }

    /** コレクションを作る。id は時刻から作り、ぶつかったら末尾に番号を足して必ず一意にする */
    fun createCollection(p: SharedPreferences, name: String): Collection {
        val list = collections(p)
        var id = "c" + System.currentTimeMillis()
        var n = 1
        while (list.any { it.id == id }) id = "c" + System.currentTimeMillis() + "_" + (n++)
        val c = Collection(id, name)
        saveCollections(p, list + c)
        return c
    }

    fun renameCollection(p: SharedPreferences, id: String, name: String) {
        saveCollections(p, collections(p).map { if (it.id == id) it.copy(name = name) else it })
    }

    /**
     * コレクションを消す。消えるのは分類と所属の記録だけで、ゲーム本体・セーブなどのデータには触らない。
     * そのコレクションで絞り込んでいたら、絞り込みも外す
     */
    fun deleteCollection(p: SharedPreferences, id: String) {
        saveCollections(p, collections(p).filter { it.id != id })
        val e = p.edit().remove(membersKey(id)).remove(collectionOrderKey(id)).remove(collectionCoverKey(id))
        if (runCatching { p.getString(KEY_COLLECTION_FILTER, null) }.getOrNull() == id) e.remove(KEY_COLLECTION_FILTER)
        // 所属と表紙（プロセスをまたぐ項目）を消すので commit() で同期させる
        e.commit()
    }

    // ---- コレクションの表紙（そのコレクションの顔になるゲーム。所属と同じく別の記録に持つ） ----

    private fun collectionCoverKey(id: String) = "collectionCover:$id"

    /**
     * 表紙に選ばれているゲーム（ROM 名）。選ばれていない・もう所属していないときは null
     * （その場合は表示側が「所属の先頭」を既定の表紙として使う）
     */
    fun collectionCover(p: SharedPreferences, id: String): String? {
        val name = runCatching { p.getString(collectionCoverKey(id), null) }.getOrNull() ?: return null
        return if (name in collectionMembers(p, id)) name else null
    }

    /** 表紙を選ぶ。null は「既定に戻す」（記録を消す） */
    fun setCollectionCover(p: SharedPreferences, id: String, romName: String?) {
        val e = p.edit()
        if (romName == null) e.remove(collectionCoverKey(id)) else e.putString(collectionCoverKey(id), romName)
        e.commit()
    }

    /**
     * 表紙として出すゲームを決める（表示側は全部ここを通す）。
     * 選ばれた表紙が今も所属していればそれ、無ければ並びの先頭の所属ゲーム
     */
    fun collectionCoverGame(p: SharedPreferences, id: String, orderedMembers: List<RomStore.RomEntry>): RomStore.RomEntry? {
        val cover = collectionCover(p, id)
        if (cover != null) orderedMembers.firstOrNull { it.name == cover }?.let { return it }
        return orderedMembers.firstOrNull()
    }

    /** そのコレクションに入っているゲーム（ROM 名の集合。お気に入りと同じ読み方で、壊れていても落ちない） */
    fun collectionMembers(p: SharedPreferences, id: String): Set<String> =
        runCatching { p.getStringSet(membersKey(id), emptySet()) }.getOrNull()
            ?.filterIsInstance<String>()?.toSet() ?: emptySet()

    fun setCollectionMember(p: SharedPreferences, id: String, romName: String, on: Boolean) {
        val set = HashSet(collectionMembers(p, id))
        if (on) set += romName else set -= romName
        p.edit().putStringSet(membersKey(id), set).commit()
    }

    /** そのゲームが入っているコレクションの id の集合 */
    fun collectionsOf(p: SharedPreferences, romName: String): Set<String> =
        collections(p).filter { romName in collectionMembers(p, it.id) }.mapTo(HashSet()) { it.id }

    /** 今効いているコレクションの絞り込み（id）。コレクションが消えていたら「なし」として扱う */
    fun collectionFilter(p: SharedPreferences): String? = collectionFilterFromRaw(
        runCatching { p.getString(KEY_COLLECTION_FILTER, null) }.getOrNull(),
        runCatching { p.getString(KEY_COLLECTIONS, null) }.getOrNull(),
    )

    /**
     * 保存値そのもの（"collectionFilter" の値と "collections" の JSON 文字列）から、
     * 今効いているコレクションの絞り込みを決める。collectionFilter の中身。
     * 棚（別プロセス）が保存ファイルから読み直した値で同じ判定をするために使う
     */
    fun collectionFilterFromRaw(filterRaw: String?, collectionsRaw: String?): String? {
        val id = filterRaw ?: return null
        return if (collectionsFromRaw(collectionsRaw).any { it.id == id }) id else null
    }

    fun setCollectionFilter(p: SharedPreferences, id: String?) {
        val e = p.edit()
        if (id == null) e.remove(KEY_COLLECTION_FILTER) else e.putString(KEY_COLLECTION_FILTER, id)
        e.apply()
    }

    /**
     * タブがコレクション名だけになる「コレクションモード」が効いているか（全メニュー共通の正）。
     * コレクションが 1 つ以上あり、かつ歯車の「コレクションで絞り込む」で特定の
     * コレクションが選ばれているときだけ。「絞り込まない」が選ばれているときは、
     * コレクションがあってもコレクションをタブに出さず、標準のタブを出す
     * （2026-12-15 の利用者指示）
     */
    fun collectionsTabMode(p: SharedPreferences): Boolean =
        collections(p).isNotEmpty() && collectionFilter(p) != null

    /** 一覧にもう無いゲームを、全部のコレクションの所属から掃除する（お気に入りの pruneFavorites と同じ役目） */
    fun pruneCollections(p: SharedPreferences, validNames: Set<String>) {
        for (c in collections(p)) {
            val cur = collectionMembers(p, c.id)
            if (cur.isNotEmpty()) {
                val kept = cur.filterTo(HashSet()) { it in validNames }
                if (kept.size != cur.size) p.edit().putStringSet(membersKey(c.id), kept).commit()
            }
            // コレクションの中の順序からも、消えたゲームを落とす（全体の pruneManualOrder と同じ役目）
            val order = collectionManualOrder(p, c.id)
            if (order.isNotEmpty()) {
                val keptOrder = order.filter { it in validNames }
                if (keptOrder.size != order.size) setCollectionManualOrder(p, c.id, keptOrder)
            }
        }
    }

    // ---- 新しく入ったゲームの印（前回のライブラリ開始より後に初めて現れたゲームへ、このセッションだけ付ける） ----

    private const val KEY_FIRST_SEEN_PREFIX = "firstSeen:"
    private const val KEY_LAST_SESSION_START = "lastSessionStart"
    private fun firstSeenKey(name: String) = KEY_FIRST_SEEN_PREFIX + name

    // セッションの状態はプロセスの中だけに持つ（アプリのプロセスが生きている間が「このセッション」。
    // MainActivity の作り直し（向きの変化など）では回らない）
    private var sessionBegun = false
    private var sessionHadPrev = false
    private var sessionStartMs = 0L
    private var sessionStartNames: Set<String> = emptySet()
    private val newThisSession = LinkedHashSet<String>()

    /** そのゲームをライブラリで初めて見た時刻（記録が無ければ -1。型が壊れていても落ちない） */
    fun firstSeen(p: SharedPreferences, name: String): Long =
        runCatching { p.getLong(firstSeenKey(name), -1L) }.getOrDefault(-1L)

    /**
     * ライブラリ開始（プロセスで最初の MainActivity.onCreate から1回だけ呼ぶ）。
     * 開始時点で一覧にあったゲームの firstSeen をこの開始時刻で確定させてから、
     * 前回の開始時刻より後に初めて現れたゲームを、このセッションの印の対象として取り置く。
     * 判定が「前回開始より後（>）」なのは、開始時点で既にあったゲームの firstSeen が
     * ちょうど開始時刻そのものになるため（「以降（>=）」だと前からあった全件に印が付く）。
     * 初回（前回の記録が無い）ときは印を付けず、開始時刻だけを記録する
     */
    fun beginSession(p: SharedPreferences, names: Set<String>, now: Long = System.currentTimeMillis()) {
        if (sessionBegun) return
        sessionBegun = true
        sessionStartMs = now
        sessionStartNames = HashSet(names)
        val prev = runCatching { p.getLong(KEY_LAST_SESSION_START, -1L) }.getOrDefault(-1L)
        sessionHadPrev = prev >= 0
        val e = p.edit()
        for (n in names) if (firstSeen(p, n) < 0) e.putLong(firstSeenKey(n), now)
        e.putLong(KEY_LAST_SESSION_START, now)
        e.apply()
        newThisSession.clear()
        if (sessionHadPrev) {
            for (n in names) if (firstSeen(p, n) > prev) newThisSession += n
        }
    }

    /**
     * 一覧の更新のたびに、今あるゲームの firstSeen を補う（refresh から呼ぶ）。
     * セッション開始後に初めて現れたゲーム（遊んでいる間の取り込み・フォルダの調べ直しで
     * 見つかったもの）は、開始時刻で記録し、このセッションの印にもその場で加える。
     * 開始時点の一覧にあったものは、記録が消えていたときの補い直しだけ（印には加えない）。
     * 初回起動のセッションでは印に加えない（beginSession と同じく、初回は何も付けない）
     */
    fun noteSeen(p: SharedPreferences, names: Set<String>, now: Long = System.currentTimeMillis()) {
        val stamp = if (sessionBegun) sessionStartMs else now
        var e: SharedPreferences.Editor? = null
        for (n in names) {
            if (firstSeen(p, n) >= 0) continue
            val ed = e ?: p.edit().also { e = it }
            ed.putLong(firstSeenKey(n), stamp)
            if (sessionBegun && sessionHadPrev && n !in sessionStartNames) newThisSession += n
        }
        e?.apply()
    }

    /** このセッションで「新しく入った」印が付くゲームか（一覧・ボックスの表示が見る） */
    fun isNew(name: String): Boolean = name in newThisSession

    /** 一覧にもう無いゲームの firstSeen を掃除する（お気に入りの pruneFavorites と同じ役目。
     *  消えて戻ってきたゲームは、戻ったときに新しい firstSeen で記録し直される） */
    fun pruneFirstSeen(p: SharedPreferences, validNames: Set<String>) {
        val stale = p.all.keys.filter {
            it.startsWith(KEY_FIRST_SEEN_PREFIX) && it.substring(KEY_FIRST_SEEN_PREFIX.length) !in validNames
        }
        if (stale.isEmpty()) return
        val e = p.edit()
        for (k in stale) e.remove(k)
        e.apply()
    }

}

/**
 * 名前検索の読み替え（Library.arrange と、カートリッジの棚の検索で共用する）。
 * 探す言葉とゲームの名前の「表記のゆれ」をそろえて比べる：
 *   ひらがな⇔カタカナ、小さいかな、長音（ー）の書き方、空白・記号、大文字小文字、
 *   ローマ字⇔かな（よくある綴りの範囲）。
 * 合う強さは段（tier）で返し、強い段が必ず前に並ぶようにする
 * （ぴったり合うものが、弱い一致に埋もれて後ろへ行くことはない）
 */
object NameSearch {

    /** 探す言葉を、あらかじめ比べやすい形にそろえたもの（検索のたびに 1 つ作る） */
    class Query(rawInput: String) {
        /** 従来の探し方（前後の空白を除いて小文字にしたもの） */
        val raw: String = rawInput.trim().lowercase()

        /** そろえた形（かな・記号などをそろえたもの） */
        val normalized: String = normalize(rawInput)

        /** ローマ字の探し言葉をかなに直して、そろえた形にしたもの（英字だけの探し言葉のときだけ。直せなければ null） */
        val kanaForm: String?

        /** かなの探し言葉をローマ字に直した形（かなを含む探し言葉のときだけ。母音を伸ばす形・縮める形の両方） */
        val romajiForms: List<String>

        init {
            val letters = raw.filter { it.isLetter() }
            kanaForm = if (letters.isNotEmpty() && letters.all { it in 'a'..'z' }) {
                romajiToKana(letters)?.let { normalize(it) }
            } else null
            romajiForms = if (raw.any { it in 'ぁ'..'ん' || it in 'ァ'..'ヶ' }) kanaToRomaji(raw) else emptyList()
        }
    }

    /**
     * 合う強さを返す（0 が一番強い。合わなければ null）。
     * [name] はファイル名、[displayTitle] は画面に出ている名前。
     * [headerTitle] は段 2 の候補になったときだけ呼ばれる（ヘッダーを読むのはそのときだけにするため）
     */
    fun tier(q: Query, name: String, displayTitle: String, headerTitle: () -> String?): Int? {
        // 段0：そのまま含まれる（従来の探し方。ファイル名と表示名の両方を見る）
        if (name.lowercase().contains(q.raw) || displayTitle.lowercase().contains(q.raw)) return 0
        // 段1：そろえた形で含まれる（かなの大小・長音・記号のゆれ）
        if (q.normalized.isNotEmpty()) {
            if (normalize(name).contains(q.normalized) || normalize(displayTitle).contains(q.normalized)) return 1
        }
        // 段2：ヘッダーの名前（ファイル名が日本語でも、ヘッダーの英字で見つかる）
        val head = headerTitle()
        if (head != null) {
            if (head.lowercase().contains(q.raw)) return 2
            if (q.normalized.isNotEmpty() && normalize(head).contains(q.normalized)) return 2
        }
        // 段2：ローマ字⇔かなの読み替え
        if (q.kanaForm != null) {
            if (normalize(name).contains(q.kanaForm) || normalize(displayTitle).contains(q.kanaForm)) return 2
            if (head != null && normalize(head).contains(q.kanaForm)) return 2
        }
        if (q.romajiForms.isNotEmpty()) {
            for (cand in listOf(name, displayTitle)) {
                if (latinForms(cand).any { f -> q.romajiForms.any { f.contains(it) } }) return 2
            }
            if (head != null && latinForms(head).any { f -> q.romajiForms.any { f.contains(it) } }) return 2
        }
        return null
    }

    /** そろえた形：小文字化し、ひらがなをカタカナにし、長音を前の母音に開き、小さいかなを大きくし、空白と記号を落とす */
    fun normalize(s: String): String {
        val sb = StringBuilder(s.length)
        var vowel: Char? = null // 直前のかなの母音（長音を開くため）
        for (c0 in s.lowercase()) {
            var c = c0
            if (c in 'ぁ'..'ん') c += 0x60 // ひらがな → カタカナ
            when {
                c == 'ー' || c == 'ｰ' -> vowel?.let { sb.append(it) }
                c in 'ァ'..'ヶ' -> { val b = bigKana(c); sb.append(b); vowel = vowelOf(b) }
                c.isLetterOrDigit() -> { sb.append(c); vowel = null }
                else -> Unit // 空白・記号は落とす（区切りとは扱わない）
            }
        }
        return sb.toString()
    }

    private fun bigKana(c: Char): Char = when (c) {
        'ァ' -> 'ア'; 'ィ' -> 'イ'; 'ゥ' -> 'ウ'; 'ェ' -> 'エ'; 'ォ' -> 'オ'
        'ャ' -> 'ヤ'; 'ュ' -> 'ユ'; 'ョ' -> 'ヨ'; 'ッ' -> 'ツ'; 'ヮ' -> 'ワ'
        'ヵ' -> 'カ'; 'ヶ' -> 'ケ'
        else -> c
    }

    private fun vowelOf(c: Char): Char? = when (c) {
        'ア', 'カ', 'ガ', 'サ', 'ザ', 'タ', 'ダ', 'ナ', 'ハ', 'バ', 'パ', 'マ', 'ヤ', 'ラ', 'ワ' -> 'ア'
        'イ', 'キ', 'ギ', 'シ', 'ジ', 'チ', 'ヂ', 'ニ', 'ヒ', 'ビ', 'ピ', 'ミ', 'リ' -> 'イ'
        'ウ', 'ク', 'グ', 'ス', 'ズ', 'ツ', 'ヅ', 'ヌ', 'フ', 'ブ', 'プ', 'ム', 'ユ', 'ル' -> 'ウ'
        'エ', 'ケ', 'ゲ', 'セ', 'ゼ', 'テ', 'デ', 'ネ', 'ヘ', 'ベ', 'ペ', 'メ', 'レ' -> 'エ'
        'オ', 'コ', 'ゴ', 'ソ', 'ゾ', 'ト', 'ド', 'ノ', 'ホ', 'ボ', 'ポ', 'モ', 'ヨ', 'ロ', 'ヲ' -> 'オ'
        else -> null
    }

    /** 候補の英字の形（かなの候補はローマ字に直した形、英字の候補はそろえた形） */
    private fun latinForms(s: String): List<String> =
        if (s.any { it in 'ぁ'..'ん' || it in 'ァ'..'ヶ' }) kanaToRomaji(s) else listOf(normalize(s))

    // ---- かな → ローマ字 ----

    private val KANA_ROMAJI: Map<Char, String> = mapOf(
        'ア' to "a", 'イ' to "i", 'ウ' to "u", 'エ' to "e", 'オ' to "o",
        'カ' to "ka", 'キ' to "ki", 'ク' to "ku", 'ケ' to "ke", 'コ' to "ko",
        'ガ' to "ga", 'ギ' to "gi", 'グ' to "gu", 'ゲ' to "ge", 'ゴ' to "go",
        'サ' to "sa", 'シ' to "shi", 'ス' to "su", 'セ' to "se", 'ソ' to "so",
        'ザ' to "za", 'ジ' to "ji", 'ズ' to "zu", 'ゼ' to "ze", 'ゾ' to "zo",
        'タ' to "ta", 'チ' to "chi", 'ツ' to "tsu", 'テ' to "te", 'ト' to "to",
        'ダ' to "da", 'ヂ' to "ji", 'ヅ' to "zu", 'デ' to "de", 'ド' to "do",
        'ナ' to "na", 'ニ' to "ni", 'ヌ' to "nu", 'ネ' to "ne", 'ノ' to "no",
        'ハ' to "ha", 'ヒ' to "hi", 'フ' to "fu", 'ヘ' to "he", 'ホ' to "ho",
        'バ' to "ba", 'ビ' to "bi", 'ブ' to "bu", 'ベ' to "be", 'ボ' to "bo",
        'パ' to "pa", 'ピ' to "pi", 'プ' to "pu", 'ペ' to "pe", 'ポ' to "po",
        'マ' to "ma", 'ミ' to "mi", 'ム' to "mu", 'メ' to "me", 'モ' to "mo",
        'ヤ' to "ya", 'ユ' to "yu", 'ヨ' to "yo",
        'ラ' to "ra", 'リ' to "ri", 'ル' to "ru", 'レ' to "re", 'ロ' to "ro",
        'ワ' to "wa", 'ヲ' to "wo", 'ン' to "n", 'ヰ' to "wi", 'ヱ' to "we"
    )

    private val DIGRAPH_ROMAJI: Map<String, String> = mapOf(
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ティ" to "ti", "ディ" to "di", "トゥ" to "tu", "ドゥ" to "du",
        "ファ" to "fa", "フィ" to "fi", "フェ" to "fe", "フォ" to "fo"
    )

    /**
     * かなをローマ字に直す（母音を伸ばす形と、縮める形の両方を返す）。
     * 直す前の下ごしらえは、長音を開くところまで（小さいかなは拗音のため残す）
     */
    fun kanaToRomaji(s: String): List<String> {
        // 下ごしらえ：ひらがな→カタカナ、長音を前の母音のかなに開く
        val sb = StringBuilder()
        var vowel: Char? = null
        for (c0 in s) {
            var c = c0
            if (c in 'ぁ'..'ん') c += 0x60
            when {
                c == 'ー' || c == 'ｰ' -> vowel?.let { sb.append(it) }
                c in 'ァ'..'ヶ' -> { sb.append(c); vowel = vowelOf(bigKana(c)) }
                else -> { sb.append(c); vowel = null }
            }
        }
        val kana = sb.toString()
        val out = StringBuilder()
        var i = 0
        var geminate = false // ッ（次の子音を重ねる）
        while (i < kana.length) {
            val c = kana[i]
            if (c == 'ッ') { geminate = true; i++; continue }
            val two = if (i + 1 < kana.length) kana.substring(i, i + 2) else null
            val roma = two?.let { DIGRAPH_ROMAJI[it] } ?: KANA_ROMAJI[c]
            if (roma == null) { i++; continue } // かな以外（英字・漢字など）は読み替えの対象外として飛ばす
            if (geminate && roma.isNotEmpty() && roma[0] in "bcdfghjklmpqrstvwz") out.append(roma[0])
            geminate = false
            out.append(roma)
            i += if (two != null && DIGRAPH_ROMAJI.containsKey(two)) 2 else 1
        }
        val full = out.toString()
        // 縮める形：母音の重なりを 1 つにし、ou は o にする（kaabii → kabi、kou → ko）
        val collapsed = full.replace(Regex("([aiueo])\\1+"), "$1").replace("ou", "o")
        return if (collapsed == full) listOf(full) else listOf(full, collapsed)
    }

    // ---- ローマ字 → かな ----

    private val ROMAJI_SYLLABLES: Map<String, String> = mapOf(
        "kya" to "キャ", "kyu" to "キュ", "kyo" to "キョ",
        "gya" to "ギャ", "gyu" to "ギュ", "gyo" to "ギョ",
        "sha" to "シャ", "shu" to "シュ", "sho" to "ショ", "sya" to "シャ", "syu" to "シュ", "syo" to "ショ",
        "ja" to "ジャ", "ju" to "ジュ", "jo" to "ジョ", "jya" to "ジャ", "jyu" to "ジュ", "jyo" to "ジョ",
        "cha" to "チャ", "chu" to "チュ", "cho" to "チョ", "tya" to "チャ", "tyu" to "チュ", "tyo" to "チョ",
        "nya" to "ニャ", "nyu" to "ニュ", "nyo" to "ニョ",
        "hya" to "ヒャ", "hyu" to "ヒュ", "hyo" to "ヒョ",
        "bya" to "ビャ", "byu" to "ビュ", "byo" to "ビョ",
        "pya" to "ピャ", "pyu" to "ピュ", "pyo" to "ピョ",
        "mya" to "ミャ", "myu" to "ミュ", "myo" to "ミョ",
        "rya" to "リャ", "ryu" to "リュ", "ryo" to "リョ",
        "shi" to "シ", "chi" to "チ", "tsu" to "ツ",
        "ka" to "カ", "ki" to "キ", "ku" to "ク", "ke" to "ケ", "ko" to "コ",
        "ga" to "ガ", "gi" to "ギ", "gu" to "グ", "ge" to "ゲ", "go" to "ゴ",
        "sa" to "サ", "si" to "シ", "su" to "ス", "se" to "セ", "so" to "ソ",
        "za" to "ザ", "zi" to "ジ", "ji" to "ジ", "zu" to "ズ", "ze" to "ゼ", "zo" to "ゾ",
        "ta" to "タ", "ti" to "チ", "tu" to "ツ", "te" to "テ", "to" to "ト",
        "da" to "ダ", "di" to "ヂ", "du" to "ヅ", "de" to "デ", "do" to "ド",
        "na" to "ナ", "ni" to "ニ", "nu" to "ヌ", "ne" to "ネ", "no" to "ノ",
        "ha" to "ハ", "hi" to "ヒ", "fu" to "フ", "hu" to "フ", "he" to "ヘ", "ho" to "ホ",
        "ba" to "バ", "bi" to "ビ", "bu" to "ブ", "be" to "ベ", "bo" to "ボ",
        "pa" to "パ", "pi" to "ピ", "pu" to "プ", "pe" to "ペ", "po" to "ポ",
        "ma" to "マ", "mi" to "ミ", "mu" to "ム", "me" to "メ", "mo" to "モ",
        "ya" to "ヤ", "yu" to "ユ", "yo" to "ヨ",
        "ra" to "ラ", "ri" to "リ", "ru" to "ル", "re" to "レ", "ro" to "ロ",
        "wa" to "ワ", "wo" to "ヲ",
        "a" to "ア", "i" to "イ", "u" to "ウ", "e" to "エ", "o" to "オ"
    )

    private val VOWEL_KANA: Map<Char, String> = mapOf('a' to "ア", 'i' to "イ", 'u' to "ウ", 'e' to "エ", 'o' to "オ")

    /**
     * ローマ字をかなに直す。音節として読めない文字が残ったら null（読み替えはしない）。
     * 長い母音（aa・ou など）は長音にする。促音（子音の重なり）は ッ にする
     */
    fun romajiToKana(s: String): String? {
        val out = StringBuilder()
        var i = 0
        var lastVowel: Char? = null // 直前の音節の母音（長い母音の判定用）
        while (i < s.length) {
            val c = s[i]
            // 長い母音：同じ母音が続く、または o のあとの u は、長音にする
            if (lastVowel != null && (c == lastVowel || (lastVowel == 'o' && c == 'u'))) {
                out.append('ー')
                i++
                lastVowel = null
                continue
            }
            // ん：n のあとが母音・y でないとき（または末尾・重なったとき）は ン
            if (c == 'n' && (i + 1 >= s.length || (s[i + 1] !in "aiueoy" ))) {
                out.append('ン')
                i++
                lastVowel = null
                continue
            }
            // 促音：同じ子音が重なったら ッ（n と母音は除く）
            if (c in "bcdfghjklmpqrstvwxz" && i + 1 < s.length && s[i + 1] == c) {
                out.append('ッ')
                i++
                continue
            }
            val three = if (i + 3 <= s.length) s.substring(i, i + 3) else null
            val two = if (i + 2 <= s.length) s.substring(i, i + 2) else null
            val syl = three?.let { ROMAJI_SYLLABLES[it] } ?: two?.let { ROMAJI_SYLLABLES[it] }
                ?: VOWEL_KANA[c]
            if (syl == null) return null
            out.append(syl)
            val consumed = three?.takeIf { ROMAJI_SYLLABLES.containsKey(it) }?.length
                ?: two?.takeIf { ROMAJI_SYLLABLES.containsKey(it) }?.length ?: 1
            lastVowel = s[i + consumed - 1].takeIf { it in "aiueo" }
            i += consumed
        }
        return out.toString()
    }
}

/** ホーム画面のショートカット（押すとそのゲームがすぐ始まる） */
object GameShortcuts {
    const val ACTION_PLAY = "com.mgba.emulator.PLAY"
    const val EXTRA_ROM_NAME = "romName"

    /** 起動の Intent（ホーム画面ウィジェットも、押したときの動きを同一にするため同じものを使う） */
    fun intent(context: Context, name: String) = Intent(ACTION_PLAY).apply {
        setClass(context, MainActivity::class.java)
        putExtra(EXTRA_ROM_NAME, name)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private fun icon(context: Context, store: RomStore, name: String): IconCompat {
        val f = BoxArt.file(store, name).takeIf { it.exists() } ?: store.thumbFile(name).takeIf { it.exists() }
        val bmp = f?.let { BitmapFactory.decodeFile(it.absolutePath) }
        if (bmp != null) {
            // 正方形に切り抜く
            val s = minOf(bmp.width, bmp.height)
            val sq = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s)
            return IconCompat.createWithBitmap(Bitmap.createScaledBitmap(sq, 192, 192, true))
        }
        return IconCompat.createWithResource(context, R.mipmap.ic_launcher)
    }

    // 印は名前の SHA-256 の先頭 16 桁（前は hashCode で、違うゲームと偶然ぶつかると片方のショートカットが化けた。
    // 印の付け方が変わったため、前に出したショートカットは次にそのゲームで遊んだとき新しい印で出し直される）
    private fun shortcutId(name: String): String {
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        return "rom:" + d.joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun info(context: Context, store: RomStore, name: String) =
        ShortcutInfoCompat.Builder(context, shortcutId(name))
            .setShortLabel(store.displayTitleNoExt(name).take(24))
            .setLongLabel(store.displayTitleNoExt(name))
            .setIcon(icon(context, store, name))
            .setIntent(intent(context, name))
            .build()

    /** ホーム画面に置く（ランチャーが確認を出す） */
    fun pin(context: Context, store: RomStore, name: String): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context) &&
            ShortcutManagerCompat.requestPinShortcut(context, info(context, store, name), null)

    /** アイコンを長押ししたときのメニューに、最近遊んだゲームを出す */
    fun pushRecent(context: Context, store: RomStore, name: String) {
        runCatching {
            // 印の付け方を変えた（hashCode → SHA-256）ので、古い印の動的ショートカットが残っていたら消す
            // （残ると、同じゲームが長押しメニューに 2 つ並ぶ。ホーム画面に置いたものはアプリからは消せないが、
            //   印ではなく行き先（ROM 名）で動くので、そのまま使える）
            val stale = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { isOldId(it) }
            if (stale.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, stale)
            ShortcutManagerCompat.pushDynamicShortcut(context, info(context, store, name))
        }
    }

    /**
     * ファイル名の変更（RomRename）で、旧名の動的ショートカットを取り下げる。
     * 残すと、アイコンの長押しメニューに、もう無い名前を指す項目が残ってしまう。
     * ホーム画面に置いたもの（ピン留め）はアプリからは変えられないので触らない（従来どおり）
     */
    fun removeDynamic(context: Context, name: String) {
        runCatching {
            val id = shortcutId(name)
            if (ShortcutManagerCompat.getDynamicShortcuts(context).any { it.id == id }) {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(id))
            }
        }
    }

    /** 旧方式の印か（旧：rom: の後に符号付き10進で最大11文字。新：16桁の16進なので形で見分けられる） */
    private fun isOldId(id: String): Boolean {
        if (!id.startsWith("rom:")) return false
        return id.removePrefix("rom:").matches(Regex("-?\\d{1,10}"))
    }
}

/** ボックスアート（パッケージの画像）を libretro の画像集から取ってくる */
object BoxArt {
    private const val BASE = "https://thumbnails.libretro.com/"
    private const val GH_RAW = "https://raw.githubusercontent.com/libretro-thumbnails/"

    /** 通信そのものができなかった（見つからなかったのではない）。そのときは「見つからなかった印」を付けない */
    private val netFailed = ThreadLocal<Boolean>()

    fun file(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.png")

    /** カートリッジのラベル（CartLabels が取ってくる。カートリッジ表示に使う） */
    fun labelFile(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".label.png")

    /** 自分で選んだカートリッジのラベル（あれば、自動で取ってきたものより先に使う） */
    fun labelUserFile(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".labeluser.png")

    /** No-Intro の DAT を取り込んでいれば、その正しい名前 */
    fun datName(context: Context, e: RomStore.RomEntry): String? =
        (if (RomCheck.datCount(context) > 0) e.file?.let { f -> runCatching { RomCheck.check(context, f, e.name).datName }.getOrNull() } else null)
            ?: runCatching { RomIdent.identify(context, e) }.getOrNull() // アプリに入っている索引で見分ける（ファイル名が何でも）

    /** 探したのに見つからなかった印（何度も探しに行かないように） */
    private fun missFile(store: RomStore, romName: String) = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.none")

    /** 自動で探しに行くか：まだ無くて、最近（7日以内）探して見つからなかったのでもない */
    fun shouldTry(store: RomStore, romName: String): Boolean {
        if (file(store, romName).exists()) return false
        val m = missFile(store, romName)
        return !m.exists() || System.currentTimeMillis() - m.lastModified() > 7L * 24 * 3600 * 1000
    }

    /**
     * slot. の箱の絵を自動取得から外したので（fetchNow のコメント参照）、slot. で保存された
     * 可能性のある自動分の箱を 1 回だけ消して、名前で照合する取得元から取り直させる。
     * 消すのは出所の記録が無い自動分（libretro か slot. で取ったもの）だけ。
     * 自分で選んだ箱と置き場から取った・選んだ箱（出所か選択の記録がある）は消さない。
     * libretro で取った正しい分も一緒に消えるが、同じ画像が取り直される。
     * 印が 2 なのは、初回の印（slotBoxRemoved1）が、出所の判定が空文字列の記録まで
     * 「記録あり」と数える誤りで消費されてしまったため。判定を直したうえで、
     * 新しい印でもう一度だけ走らせる
     */
    fun resetSlotBoxOnce(context: Context, store: RomStore) {
        val p = context.getSharedPreferences("boxart", Context.MODE_PRIVATE)
        if (runCatching { p.getBoolean("slotBoxRemoved2", false) }.getOrDefault(false)) return
        val dir = store.thumbFile("x").parentFile
        dir?.listFiles { f -> f.name.endsWith(".box.png") || f.name.endsWith(".box.none") }?.forEach { f ->
            val key = f.name.removeSuffix(".box.png").removeSuffix(".box.none")
            if (!runCatching { RepoArt.hasBoxProvenance(context, key) }.getOrDefault(false)) runCatching { f.delete() }
        }
        p.edit().putBoolean("slotBoxRemoved2", true).apply()
    }

    /** 自分で選んだ画像をボックスアートにする（縦横の比はそのまま。大きすぎる画像は 1024 に縮める） */
    fun setFromImage(context: Context, store: RomStore, romName: String, uri: android.net.Uri): Boolean {
        val bmp = pickedBitmap(context, uri) ?: return false
        if (!writePicked(bmp, file(store, romName))) return false
        missFile(store, romName).delete()
        // 自分で選んだ画像だという印（ロムハック優先の自動取得で上書きしないため）
        runCatching { RepoArt.markUserBox(context, store, romName) }
        return true
    }

    /** 自分で選んだ画像をカートリッジのラベルにする（ボックスアートと同じ形。自動で取ってきたものより先に使う） */
    fun setLabelFromImage(context: Context, store: RomStore, romName: String, uri: android.net.Uri): Boolean {
        val bmp = pickedBitmap(context, uri) ?: return false
        if (!writePicked(bmp, labelUserFile(store, romName))) return false
        // 意図した選択だという出所の記録（候補1つの自動保存と区別するため）
        runCatching { RepoArt.markLabelOrigin(context, store, romName, auto = false) }
        return true
    }

    /** 選んだ画像の読み込み上限（他の取り込みと同じ 16MB） */
    private const val MAX_PICKED_BYTES = 16 * 1024 * 1024

    /** 選ばれたファイルを上限つきで読む（巨大なファイルや読めないファイルで落ちないように。上限を超えたら null） */
    private fun readPickedCapped(context: Context, uri: android.net.Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            var bytes: ByteArray? = null
            while (true) {
                val n = input.read(buf)
                if (n < 0) { bytes = out.toByteArray(); break }
                total += n
                if (total > MAX_PICKED_BYTES) break
                out.write(buf, 0, n)
            }
            bytes
        }
    }.getOrNull()

    /** 選んだ画像を読む（縦横の比はそのまま。大きすぎる画像は 1024 に縮める） */
    private fun pickedBitmap(context: Context, uri: android.net.Uri): android.graphics.Bitmap? = runCatching {
        val bytes = readPickedCapped(context, uri) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1024) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: runCatching { AvifDecode.decodeBounded(bytes, 1024) }.getOrNull() // AVIF・HEIC を読めない端末（本体と同じ 1024 まで縮める）
    }.getOrNull()

    /** 読んだ画像を PNG で保存する（一時ファイルに書いてから入れ替える） */
    private fun writePicked(bmp: android.graphics.Bitmap, out: File): Boolean = runCatching {
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".boxart.tmp")
        // バッファを挟む（共有ストレージ（FUSE 経由）では、バッファ無しの
        // 書き込みは回数分だけ経由の費用が乗る。書かれる中身は同じ）
        java.io.BufferedOutputStream(tmp.outputStream()).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
        out.exists()
    }.getOrDefault(false)

    /** 一覧に出す小さい画像（縦横の比はそのまま）。読み込んだものは覚えておく */
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    /** 読み込み済みなら、その絵（画面の流れを止めないように、まだなら null） */
    fun thumbCached(f: File, maxPx: Int): android.graphics.Bitmap? =
        if (!f.exists()) null else cache.get(f.absolutePath + "@" + f.lastModified() + "@" + maxPx)

    fun thumb(f: File, maxPx: Int): android.graphics.Bitmap? {
        if (!f.exists()) return null
        val key = f.absolutePath + "@" + f.lastModified() + "@" + maxPx
        cache.get(key)?.let { return it }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) {
            // この端末では読めない形式（AVIF など）のまま保存されていたら、アプリの中で読んで PNG に直す（v1.11.12）
            // 大きさの上限（他の取り込みと同じ 16MB）。超えるものは読まない
            if (f.length() > MAX_PICKED_BYTES) return null
            // 全解像度では読まず、要る大きさ（maxPx）まで縮小して読む
            val bmp = runCatching { AvifDecode.decodeBounded(f.readBytes(), maxPx) }.getOrNull() ?: return null
            // 一時ファイルに書いてから入れ替える（書き込みの途中で失敗しても元のファイルを壊さない）
            runCatching {
                val tmp = File(f.path + ".thumb.tmp")
                val written = runCatching {
                    java.io.BufferedOutputStream(tmp.outputStream()).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }.getOrDefault(false)
                if (written) { if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) } } else tmp.delete()
            }
            cache.put(key, bmp)
            return bmp
        }
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        cache.put(key, bmp)
        return bmp
    }

    private fun system(store: RomStore, e: RomStore.RomEntry) = when (Library.platformOf(store, e)) {
        0 -> "Nintendo - Game Boy Advance"
        1 -> "Nintendo - Game Boy Color"
        else -> "Nintendo - Game Boy"
    }

    /** libretro の画像の名前：No-Intro の名前で、使えない文字は _ にする */
    fun libretroName(name: String) = name.replace(Regex("[&*/:`<>?\\\\|\"]"), "_")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** 取ってこられたら true（裏のスレッドで呼ぶ） */
    fun fetch(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        // 取得中の印（自動と手動で同じゲームを二重に取りに行かないため。ArtInFlight）
        val key = ArtInFlight.key(store, e.name, "box")
        if (!ArtInFlight.begin(key)) return file(store, e.name).exists() // ほかが取得中
        try {
            return fetchGuarded(context, store, e)
        } finally {
            ArtInFlight.end(key)
        }
    }

    /** fetch の中身（取得中の印は fetch 側で取る） */
    private fun fetchGuarded(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = file(store, e.name)
        // ロムハックの項目が名前で当たる ROM は、元のゲームの箱より先に置き場の箱を使う。
        // GBA のハックロムは RomIdent がヘッダーのゲームコードで元のゲームと見分けるため、
        // この先の libretro が元のゲームのボックスアートを返してしまい、置き場のロムハックの
        // 箱が永遠に付かなかった（ポケットモンスター ソウルフレイム）。CRC で正規のダンプと
        // ぴったり合う ROM は従来通り元のゲームとして扱う。自分で選んだ画像があるときも
        // 従来通り（自動では上書きしない）。当たった項目の取得に失敗したときは、見つからなかった
        // 印を残して次回取り直す（元のゲームの箱で代用はしない）
        if (runCatching { RomIdent.exactName(context, e) }.getOrNull() == null &&
            runCatching { RepoArt.autoBoxRecord(context, store, e) }.getOrNull() != "user") {
            val rhImage = runCatching { RepoArt.romhackBoxImage(context, e) }.getOrNull()
            if (rhImage != null) {
                // 既にその箱が付いているなら取り直さない
                if (out.exists() && runCatching { RepoArt.autoBoxRecord(context, store, e) }.getOrNull() == rhImage) return true
                val okRh = runCatching { RepoArt.fetchRomhackBox(context, store, e) }.getOrDefault(false)
                val missRh = missFile(store, e.name)
                if (okRh) missRh.delete() else runCatching { missRh.parentFile?.mkdirs(); missRh.writeText(""); missRh.setLastModified(System.currentTimeMillis()) }
                // 発火の記録（ロムハック優先の分岐が実機で動いたか・取れたかをログで確かめられるように）
                runCatching { CrashLog.write(context, "romhack", "box branch: game=${e.name} image=$rhImage ok=$okRh") }
                return okRh
            }
        }
        if (out.exists()) return true
        netFailed.set(false)
        val ok = fetchNow(context, store, e, out)
        val miss = missFile(store, e.name)
        if (ok) miss.delete() else if (netFailed.get() == true) return false // 通信できなかっただけ：次にまた探す
        else runCatching { miss.parentFile?.mkdirs(); miss.writeText(""); miss.setLastModified(System.currentTimeMillis()) }
        return ok
    }

    private fun fetchNow(context: Context, store: RomStore, e: RomStore.RomEntry, out: File): Boolean {
        // 見分けた正しい名前を先に、次にファイル名、最後に同じソフトのほかの地域の名前で探す
        val names = linkedSetOf<String>()
        val dn = datName(context, e)
        dn?.let { names += it }
        names += e.nameWithoutExtension
        dn?.let { names += RomIdent.otherRegions(context, it) }
        for (kind in listOf("Named_Boxarts", "Named_Titles")) {
            // 1. 名前がぴったり合うもの
            for (n in names) {
                if (tryGet(context, store, e, out, system(store, e), kind, libretroName(n))) {
                    runCatching { RepoArt.clearAutoBox(context, store, e) }
                    return true
                }
            }
            // 2. libretro の画像の一覧から、いちばん近い名前を探す（v1.11.11）。
            //    画像の名前は古い No-Intro の名前のままのことがあり（例：「Fushigi na」と「Fushigina」、「(SGB Enhanced)」の有無）、
            //    ぴったりでは見つからないものが多かった。GB と GBC の両方の一覧から探す
            val systems = if (Library.platformOf(store, e) == 0) listOf(system(store, e)) else listOf(system(store, e), if (system(store, e).endsWith("Color")) "Nintendo - Game Boy" else "Nintendo - Game Boy Color")
            for (sys in systems) {
                val list = runCatching { listing(context, sys, kind) }.getOrNull() ?: continue
                val best = bestMatch(list, names.toList()) ?: continue
                if (tryGet(context, store, e, out, sys, kind, best)) {
                    runCatching { RepoArt.clearAutoBox(context, store, e) }
                    return true
                }
            }
            // slot. の素材サーバーの箱の絵（CRC で引く）は、自動取得から外した。
            // CRC で引くため名前の照合が一切なく、サーバー側のデータがその CRC に別の
            // ゲームの画像を結び付けていると、そのまま保存されて二度と取り直されなかった
            // （ドラゴンクエストモンスターズ2 ルカにダックテイルズ2 の箱が付いた件。
            // slot. のデータが別のゲームの画像を返すことは、ラベル側で実物確認が済んでいる）。
            // 名前で照合できる取得元（libretro と下の置き場）だけを使う。
            // 外す前に slot. で保存された可能性のある分は resetSlotBoxOnce で 1 回だけ消す
        }
        // libretro に無いときは、自前の画像置き場（mgba-art-labels）から取る
        if (runCatching { RepoArt.fetchBox(context, store, e) }.getOrDefault(false)) return true
        return false
    }

    /** 画像のバイト列を取る（GitHub の鏡を先に、libretro のサーバーは予備） */
    private fun downloadImage(sys: String, kind: String, name: String): ByteArray? {
        // 以前は libretro のサーバー（本家）を先に試していた（v1.11.12 で鏡を予備に追加）。
        // その後、本家は中身が配信されていない状態になり、実在するファイルでも全て 404 で、
        // 失敗の応答にも約 1.1 秒かかるため、試行ごとにその分が無駄になっていた
        // （鏡では同じファイルが取れる）。鏡を先にし、本家は予備にする。
        // 本家が復旧した場合は、鏡で取れない分は従来どおり本家で取れる
        return runCatching { download(GH_RAW + sys.replace(' ', '_') + "/master/" + kind + "/" + enc(name) + ".png") }.getOrNull()
            ?: runCatching { download(BASE + enc(sys) + "/" + kind + "/" + enc(name) + ".png") }.getOrNull()
    }

    private fun tryGet(context: Context, store: RomStore, e: RomStore.RomEntry, out: File, sys: String, kind: String, name: String): Boolean {
        val bytes = downloadImage(sys, kind, name) ?: return false
        // PNG はそのまま。AVIF を読めない端末では、アプリの中で PNG に変換して元の AVIF とキャッシュを消す
        return runCatching { AvifDecode.saveImage(context, bytes, out, store.saveKey(e.name) + ".box") }.getOrDefault(false)
    }

    /** 候補の画像（libretro の画像集の、機種・種類・名前） */
    class Candidate(val system: String, val kind: String, val name: String) {
        /** 候補の判別（キャッシュのファイル名などに使う） */
        val key: String get() = "$system/$kind/$name"
        /** 画面に出す名前（画像の名前そのまま） */
        val caption: String get() = name
    }

    /** 候補は最大でこの数まで（選ぶ画面に並べられる数） */
    private const val MAX_CANDIDATES = 12

    /**
     * 選べる候補を、fetchNow が探す順番と同じ並びで返す（裏のスレッドで呼ぶ）。
     * 実在するかは candidateBytes で確かめる（名前だけの候補も含む）。
     * 自動の取得（fetch）は今までどおり最良の1つを選ぶ。こちらは個別メニューの「取ってくる」で、
     * 候補が複数あるときに選んでもらうためのもの
     */
    fun candidates(context: Context, store: RomStore, e: RomStore.RomEntry): List<Candidate> {
        val names = linkedSetOf<String>()
        val dn = datName(context, e)
        dn?.let { names += it }
        names += e.nameWithoutExtension
        dn?.let { names += RomIdent.otherRegions(context, it) }
        val own = system(store, e)
        val systems = if (Library.platformOf(store, e) == 0) listOf(own)
            else listOf(own, if (own.endsWith("Color")) "Nintendo - Game Boy" else "Nintendo - Game Boy Color")
        val out = ArrayList<Candidate>()
        val seen = HashSet<String>()
        fun add(sys: String, kind: String, name: String) {
            if (out.size >= MAX_CANDIDATES) return
            if (seen.add(kind + "\n" + name)) out += Candidate(sys, kind, name)
        }
        for (kind in listOf("Named_Boxarts", "Named_Titles")) {
            for (n in names) add(own, kind, libretroName(n))
            for (sys in systems) {
                val list = runCatching { listing(context, sys, kind) }.getOrNull() ?: continue
                for (n in rankedMatches(list, names.toList())) add(sys, kind, n)
            }
        }
        return out
    }

    /** 候補の画像を取る（裏のスレッドで呼ぶ） */
    fun candidateBytes(c: Candidate): ByteArray? = downloadImage(c.system, c.kind, c.name)

    /**
     * 指定された URL の画像を取る（「URLで指定」用。裏のスレッドで呼ぶ）。
     * 候補の取得と同じ取り方（32MB 上限・同じタイムアウト）で、取れた画像は saveFetched で付ける
     */
    fun downloadUrl(url: String): ByteArray? = runCatching { download(url) }.getOrNull()

    /** 取ってきた画像をボックスアートとして保存する（自動の取得が保存するのと同じ場所・同じ形）。
     * 保存できたら出所の記録も「置き場以外で取れた」に合わせる（fetchNow の保存と同じ）。
     * 記録を合わせないと、前に画像から選んで付いた「自分で選んだ」印や、置き場の
     * 画像の道の記録が中身とずれたまま残り、ロムハックの専用ボックスの分岐の門番が
     * 閉じたままになる・専用ボックスが付いている扱いになる（report-remaining-risks 1-B） */
    fun saveFetched(context: Context, store: RomStore, e: RomStore.RomEntry, bytes: ByteArray): Boolean {
        val ok = runCatching { AvifDecode.saveImage(context, bytes, file(store, e.name), store.saveKey(e.name) + ".box") }.getOrDefault(false)
        if (ok) {
            missFile(store, e.name).delete()
            runCatching { RepoArt.clearAutoBox(context, store, e) }
        }
        return ok
    }

    /** 一覧の取得に失敗した時刻（機種と種類ごと。プロセス内だけの控え） */
    private val listingFailedAt = HashMap<String, Long>()

    /** 一覧の取得失敗の控えの有効期間（1 日）。この間は同じ一覧を取り直さない */
    private const val LISTING_FAIL_MS = 24L * 3600 * 1000

    /** libretro の画像の一覧（名前。.png を除く）。1 週間ごとに取り直す */
    @Synchronized
    private fun listing(context: Context, sys: String, kind: String): List<String> {
        val f = File(context.cacheDir, "thumbs_" + (sys + "_" + kind).replace(Regex("[^A-Za-z0-9]"), "_") + ".txt")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 7L * 24 * 3600 * 1000) return f.readLines().filter { it.isNotEmpty() }
        // 取得に失敗した直後は取り直さない。従来は取れたときだけ控え（ファイル）に書いていたため、
        // 一覧が取れない状態（本家の一覧が 404、予備の api.github が回数制限で 403）では、
        // 名前で当たらなかったゲームのたびに同じ失敗が繰り返されていた
        val failKey = sys + "\n" + kind
        val failedAt = listingFailedAt[failKey]
        if (failedAt != null && System.currentTimeMillis() - failedAt < LISTING_FAIL_MS) return emptyList()
        val html = runCatching { download(BASE + enc(sys) + "/" + kind + "/") }.getOrNull()?.let { String(it, Charsets.UTF_8) }
        var names = html?.let { h ->
            Regex("href=\"([^\"]+)\\.png\"").findAll(h)
                .map { java.net.URLDecoder.decode(it.groupValues[1].replace("+", "%2B"), "UTF-8") }
                .filter { !it.contains("/") }.toList()
        } ?: emptyList()
        if (names.isEmpty()) {
            // v1.11.12：libretro のサーバーの一覧が取れないときは、GitHub の一覧（libretro-thumbnails）から
            val json = runCatching { download("https://api.github.com/repos/libretro-thumbnails/" + sys.replace(' ', '_') + "/git/trees/master?recursive=1") }
                .getOrNull()?.let { String(it, Charsets.UTF_8) }
            if (json != null) {
                val prefix = "$kind/"
                names = runCatching {
                    val tree = org.json.JSONObject(json).getJSONArray("tree")
                    (0 until tree.length()).map { tree.getJSONObject(it).optString("path") }
                        .filter { it.startsWith(prefix) && it.endsWith(".png") && it.indexOf('/', prefix.length) < 0 }
                        .map { it.removePrefix(prefix).removeSuffix(".png") }
                }.getOrDefault(emptyList())
            }
        }
        if (names.isNotEmpty()) {
            f.writeText(names.joinToString("\n"))
            listingFailedAt.remove(failKey)
        } else {
            // 失敗（空で終わった）も控える。次に取り直すのは 1 日後
            listingFailedAt[failKey] = System.currentTimeMillis()
        }
        return names
    }

    private fun normTitle(n: String) = n.substringBefore(" (").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
    // 言葉に分ける。数字だけの言葉（「2」「3」など）は長さが 1 でも数える：
    // 数えないと、番号だけが違う別のゲーム（Wario Land と Wario Land 3、
    // DuckTales と DuckTales 2）が「言葉が完全に同じ」になり、緩い照合で取り違える
    private fun words(n: String) = n.replace(Regex("\\([^)]*\\)"), " ").lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length > 1 || (it.isNotEmpty() && it.all { c -> c.isDigit() }) }.toSet()
    /** 数字だけの言葉の組（ゲームの番号の取り違えを防ぐための照合に使う） */
    private fun digitTokens(w: Set<String>) = w.filter { it.all { c -> c.isDigit() } }.toSet()
    private fun regions(n: String) = Regex("\\(([^)]*)\\)").findAll(n).map { it.groupValues[1] }.firstOrNull() ?: ""

    /**
     * 近い名前を良い順に並べたもの（点の付け方は bestMatch と同じ）。
     * 同じ名前が複数の探し方で当たったときは、いちばん良い点を残す。
     * 同点のときは、先に当たったほうを前にする（bestMatch が先勝ちだったのと同じ）
     */
    private fun rankedMatches(list: List<String>, wants: List<String>): List<String> {
        val scores = HashMap<String, Double>()
        val order = HashMap<String, Int>()
        var seq = 0
        for (want in wants) {
            val wt = normTitle(want)
            val ww = words(want)
            val wr = regions(want)
            if (wt.isEmpty()) continue
            val wd = digitTokens(ww)
            for (n in list) {
                val nw = words(n)
                // 番号（数字の言葉の組）が違う候補は、別のゲームとして外す。
                // 言葉の重なりが高くても、番号が違えば続編・前作の取り違えになるため
                if (digitTokens(nw) != wd) continue
                // 当てるかどうかの判定は、言葉の重なりそのもの（raw）で行う。地域の加点は候補の中での
                // 順位付けだけに使う（加点でしきい値を超えさせると、言葉の重なりが弱い別々のゲーム
                // ―― 例：ドラゴンクエストモンスターズ2 のルカとイル ―― を取り違えるため）
                val raw = if (normTitle(n) == wt) 2.0 else {
                    val inter = ww.count { it in nw }
                    if (inter == 0) continue
                    inter.toDouble() / (ww.size + nw.size - inter)
                }
                if (raw < 0.75) continue
                var score = raw
                val nr = regions(n)
                if (wr.isNotEmpty() && nr == wr) score += 0.3
                else if (wr.contains("Japan") && nr.contains("Japan")) score += 0.2
                if (n.contains("(Beta") || n.contains("(Proto") || n.contains("(Demo")) score -= 0.2
                val cur = scores[n]
                if (cur == null || score > cur) { scores[n] = score; order[n] = seq }
                seq++
            }
        }
        return scores.keys.sortedWith(compareByDescending<String> { scores[it]!! }.thenBy { order[it]!! })
    }

    /** いちばん近い名前（題名が同じなら地域・版で選ぶ。無ければ言葉の重なり。弱ければ null） */
    private fun bestMatch(list: List<String>, wants: List<String>): String? = rankedMatches(list, wants).firstOrNull()

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            // 画像でも一覧でも 32MB を超えることはない。際限なく読み続けて落ちないよう上限を付ける
            if (c.responseCode != 200) { drainBody(c); null } else c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 32 * 1024 * 1024) return null
                }
                out.toByteArray()
            }
        } catch (t: java.io.IOException) {
            netFailed.set(true)
            null
        } finally {
            c.disconnect()
        }
    }

    /** drainBody で読み切る量の上限（1MB）。エラー本文は通常は数百バイトしかない */
    private const val DRAIN_MAX_BYTES = 1024 * 1024

    /**
     * 失敗の応答の本文を読み切って捨てる。本文を読み切っていない接続はプールへ
     * 戻らずソケットごと閉じられるため、404 が続く経路では次の要求のたびに
     * 接続の確立からやり直しになっていた。読み切れば接続を使い回せる。
     * 読み切る量には上限を付ける：本文を細切れに送り続ける相手では、読み取りの
     * 制限時間（1 回の読み取りごと）だけでは際限なく待ちが伸びるため。
     * 上限を超えた分は読み切らずに切る（その接続は使い回せないが、上限に当たる
     * 時点で既に異常な応答なので実害は無い）
     */
    private fun drainBody(c: HttpURLConnection) {
        runCatching {
            val s = c.errorStream ?: return
            val buf = ByteArray(16 * 1024)
            var left = DRAIN_MAX_BYTES
            while (left > 0) {
                val n = s.read(buf, 0, minOf(buf.size, left))
                if (n < 0) break
                left -= n
            }
            s.close()
        }
    }
}

/**
 * セーブのまとめて書き出し・読み込み（zip）。
 * 書き出し先に Google ドライブなどを選べば、そのままクラウドに置ける。
 * Android の自動バックアップ（Google ドライブ）にも電池セーブ・チート・設定が入る（backup_rules.xml）。
 */
object SaveBackup {
    private val DIRS = listOf("saves", "states", "cheats", "patches", "scripts")

    fun export(context: Context, uri: Uri, withStates: Boolean): Int {
        var n = 0
        context.contentResolver.openOutputStream(uri)?.use { os ->
            ZipOutputStream(os).use { zip ->
                for (d in DIRS) {
                    if (d == "states" && !withStates) continue
                    val dir = UserData.dir(context, d)
                    dir.walkTopDown().filter { it.isFile }.forEach { f ->
                        zip.putNextEntry(ZipEntry(d + "/" + f.relativeTo(dir).path))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        ++n
                    }
                }
            }
        }
        return n
    }

    /** 戻すときに書き出す合計の上限（細工した zip で内部の領域を埋め尽くさないように） */
    private const val MAX_IMPORT_BYTES = 512L * 1024 * 1024

    /**
     * 戻した結果。途中までしか戻らなかった場合を、呼び出し側が成功と
     * 取り違えないための内訳（restored は実際に入れ替えた件数）。
     * complete が false のときは、stoppedByLimit（合計上限で止まった）か
     * failed（途中で例外が起きた）のどちらかで、restored 件は既に戻っている。
     * 戻す前のファイルは backups/before_import_* に退避してある
     */
    data class ImportResult(val restored: Int, val complete: Boolean, val stoppedByLimit: Boolean, val failed: Boolean)

    /** zip から戻す（今のファイルは backups に退避してから上書き）。
     *  例外は外へ投げず、途中までの件数と一緒に ImportResult で返す */
    fun import(context: Context, uri: Uri): ImportResult {
        var n = 0
        var total = 0L
        var stoppedByLimit = false
        try {
            val stash = File(UserData.dir(context, "backups"), "before_import_" + System.currentTimeMillis()).apply { mkdirs() }
            val input = context.contentResolver.openInputStream(uri)
                ?: return ImportResult(0, complete = false, stoppedByLimit = false, failed = true)
            input.use {
                ZipInputStream(it).use { zip ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val e = zip.nextEntry ?: break
                        val top = e.name.substringBefore('/')
                        if (e.isDirectory || top !in DIRS || e.name.contains("..")) continue
                        val out = File(UserData.root(context), e.name)
                        if (out.isDirectory) continue // フォルダそのものの項目（末尾に / が付いていない形）で落ちないように
                        out.parentFile?.mkdirs()
                        // まず別のファイルに書き出し、最後まで書けたときだけ今のファイルと入れ替える
                        // （途中で例外・上限超過があっても、今のセーブなどが書きかけで残らない）
                        val tmp = File(out.parentFile, out.name + ".mgbaimport")
                        var exceeded = false
                        try {
                            tmp.outputStream().use { os ->
                                while (true) {
                                    val r = zip.read(buf)
                                    if (r < 0) break
                                    total += r
                                    if (total > MAX_IMPORT_BYTES) { exceeded = true; break }
                                    os.write(buf, 0, r)
                                }
                            }
                        } catch (t: Throwable) {
                            tmp.delete()
                            throw t
                        }
                        if (exceeded) {
                            // 合計上限で止める。この項目は戻さない（仮ファイルは捨てる）。
                            // ここまでに戻した分は戻したままなので、呼び出し側は
                            // 「途中まで」と伝えること（成功表示にしてはいけない）
                            tmp.delete()
                            stoppedByLimit = true
                            break
                        }
                        if (out.exists()) {
                            val keep = File(stash, e.name)
                            keep.parentFile?.mkdirs()
                            out.copyTo(keep, overwrite = true)
                        }
                        if (!tmp.renameTo(out)) {
                            tmp.copyTo(out, overwrite = true)
                            tmp.delete()
                        }
                        ++n
                    }
                }
            }
        } catch (t: Throwable) {
            // 途中まで戻した状態を呼び出し側へ伝える（「失敗」の一言で終わらせない）
            return ImportResult(n, complete = false, stoppedByLimit = false, failed = true)
        }
        return ImportResult(n, complete = !stoppedByLimit, stoppedByLimit = stoppedByLimit, failed = false)
    }

    /** 戻した結果の表示文（最後まで戻ったときだけ成功の文にする。画面側はこれを使う） */
    fun importMessage(context: Context, r: ImportResult): String = when {
        r.complete -> context.getString(R.string.backup_imported, r.restored)
        r.stoppedByLimit -> context.getString(R.string.backup_import_partial_limit, r.restored)
        r.restored > 0 -> context.getString(R.string.backup_import_partial_error, r.restored)
        else -> context.getString(R.string.backup_failed)
    }
}
