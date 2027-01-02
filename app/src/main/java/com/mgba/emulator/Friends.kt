package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * フレンド（通信プレイ）。
 *   中継サーバーの部屋番号の上に作る。自分のフレンドコード＝自分の固定の部屋番号で、
 *   相手のコードを登録しておくと、番号を打ち合わせなくても相手の部屋に入れる。
 *   専用のサーバーは無いので、相手がオンラインかどうかは分からず、呼び出しもできない。
 *   接続できるのは、相手が自分の部屋を開いている間だけ。
 */
object Friends {
    private const val PREFS = "friends"
    private const val KEY_MY_CODE = "my_code"
    private const val KEY_MY_NAME = "my_name"
    private const val KEY_LIST = "list"
    private const val KEY_SORT = "sort"

    // フレンド一覧の並び（表示だけの並び。保存順は一切変えない）
    const val SORT_REGISTERED = 0
    const val SORT_NAME = 1
    const val SORT_LAST_PLAYED = 2

    /**
     * lastPlayed は最後に対戦した日（yyyy-MM-dd、この端末の日付）。空 = まだ対戦していない。
     * nickname はあだ名（空 = 名前で表示）。memo は自分用のメモ（空 = 無し）。
     * どちらも後から足した項目で、古い保存には無い（読むときは空として扱う）
     */
    data class Friend(
        val name: String, val code: Long, val relay: String, val port: Int, val method: Int,
        val lastPlayed: String = "", val nickname: String = "", val memo: String = "",
    ) {
        /** 画面に出す名前（あだ名があればあだ名、無ければ名前） */
        fun displayName(): String = nickname.ifEmpty { name }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 新しいフレンドコード（9 桁）を 1 つ作る */
    private fun newCode(): Long =
        100_000_000L + java.security.SecureRandom().nextInt(900_000_000).toLong()

    /**
     * 自分のフレンドコード（9 桁）。まだ無ければ作って保存する。
     * 最初の生成はここだけ。作り直しは reissueCode() だけ（誤って作り直さないための形）。
     */
    @Synchronized
    fun myCode(context: Context): Long {
        val p = prefs(context)
        val saved = runCatching { p.getLong(KEY_MY_CODE, 0) }.getOrDefault(0)
        if (saved > 0) return saved
        val code = newCode()
        p.edit().putLong(KEY_MY_CODE, code).apply()
        return code
    }

    /**
     * フレンドコードの再発行。新しいコードに置き換えて返す。
     * 今までのコード（＝今までの部屋番号）は使えなくなる。登録済みのフレンド一覧には触らない。
     * コードは共有の中継サーバーの部屋番号なので、今までのコードと同じにはならないよう引き直す。
     * my_code へ書くのは、最初の生成（myCode）とこの関数だけ。
     */
    @Synchronized
    fun reissueCode(context: Context): Long {
        val p = prefs(context)
        val old = runCatching { p.getLong(KEY_MY_CODE, 0) }.getOrDefault(0)
        var code = newCode()
        while (code == old) code = newCode()
        p.edit().putLong(KEY_MY_CODE, code).apply()
        return code
    }

    /** 自分の名前（フレンド画面で設定する。自分の QR に入れて相手へ渡す）。未設定なら空 */
    fun myName(context: Context): String = runCatching { prefs(context).getString(KEY_MY_NAME, "") }.getOrNull() ?: ""

    /** 自分の名前を保存する。空で保存すると消える（未設定に戻る） */
    fun setMyName(context: Context, name: String) {
        val v = name.trim()
        val e = prefs(context).edit()
        if (v.isEmpty()) e.remove(KEY_MY_NAME) else e.putString(KEY_MY_NAME, v)
        e.apply()
    }

    // ---- QR に名前を入れる／取り出す ----
    // 既存の部屋 QR（mgbanet://join?...）に fn= という追加パラメータで名前を足す。
    // 既存の parseQr は Uri.getQueryParameter で知っているパラメータだけを読む作りで、
    // 知らないパラメータは無視されるため、古い版で読み取っても部屋への入室はそのまま動く。
    // 値の中の & ・ = ・ % ・空白・非 ASCII は全て %XX にするので、クエリの構造は壊れない。

    private const val QR_NAME_PARAM = "fn"

    /** 部屋 QR の文字列に自分の名前を足す。名前が空なら元のまま */
    fun qrWithName(baseQr: String, name: String): String {
        val v = name.trim()
        if (v.isEmpty()) return baseQr
        return baseQr + "&" + QR_NAME_PARAM + "=" + encodeQrValue(v)
    }

    /** QR の文字列から名前を取り出す。入っていなければ null */
    fun nameFromQr(text: String): String? {
        val q = text.substringAfter('?', "")
        if (q.isEmpty()) return null
        for (part in q.split('&')) {
            if (part.startsWith("$QR_NAME_PARAM=")) {
                return decodeQrValue(part.substring(QR_NAME_PARAM.length + 1)).trim().ifEmpty { null }
            }
        }
        return null
    }

    /**
     * QR の値用のパーセントエンコード（UTF-8）。
     * 英数字と -_.~ 以外は全て %XX にする。Uri.decode がそのまま復号できる形。
     */
    fun encodeQrValue(s: String): String {
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%')
                sb.append(hex[c shr 4])
                sb.append(hex[c and 0xF])
            }
        }
        return sb.toString()
    }

    /** encodeQrValue の逆。%XX を UTF-8 として復号する。不正な % はそのまま残す */
    fun decodeQrValue(s: String): String {
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '%' && i + 2 < s.length) {
                val hi = Character.digit(s[i + 1], 16)
                val lo = Character.digit(s[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    bytes.write(hi shl 4 or lo)
                    i += 3
                    continue
                }
            }
            bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    fun list(context: Context): List<Friend> {
        val raw = runCatching { prefs(context).getString(KEY_LIST, null) }.getOrNull() ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Friend(
                    o.optString("n"), o.optLong("c"), o.optString("h"),
                    o.optInt("p", NetPlan.DEFAULT_PORT), o.optInt("m", NetMethod.RELAY),
                    o.optString("lp", ""), o.optString("nn", ""), o.optString("mm", ""),
                )
            }.filter { it.code > 0 }
        }.getOrNull() ?: emptyList()
    }

    /** フレンド一覧の並び（"friends" の sort に保存。既定は登録順） */
    fun sortMode(context: Context): Int {
        val v = runCatching { prefs(context).getInt(KEY_SORT, SORT_REGISTERED) }.getOrDefault(SORT_REGISTERED)
        return if (v in SORT_REGISTERED..SORT_LAST_PLAYED) v else SORT_REGISTERED
    }

    fun setSortMode(context: Context, mode: Int) {
        prefs(context).edit().putInt(KEY_SORT, mode).apply()
    }

    /**
     * 表示順を、保存順の番号（index）の並びで返す。並び替えは表示だけに効き、保存は変えない。
     * 行からフレンドを触るときは、必ずこの番号で引く（表示位置のまま保存を触らない）。
     * 名前順は端末ロケールの Collator で比べる（日本語環境では五十音順）。
     * 同じ名前のときは保存順のまま（安定ソート）。
     * 最後に対戦した順は lp（yyyy-MM-dd）の新しい順で、空（まだ対戦していない）は
     * 文字列の比較で必ず最後になり、その中では保存順を保つ。
     */
    fun displayOrder(friends: List<Friend>, mode: Int): List<Int> {
        val idx = friends.indices.toList()
        return when (mode) {
            SORT_NAME -> {
                val collator = java.text.Collator.getInstance()
                idx.sortedWith { a, b -> collator.compare(friends[a].displayName(), friends[b].displayName()) }
            }
            SORT_LAST_PLAYED -> idx.sortedByDescending { friends[it].lastPlayed }
            else -> idx
        }
    }

    private fun save(context: Context, friends: List<Friend>) {
        val arr = JSONArray()
        friends.forEach { f ->
            arr.put(JSONObject().apply {
                put("n", f.name)
                put("c", f.code)
                put("h", f.relay)
                put("p", f.port)
                put("m", f.method)
                if (f.lastPlayed.isNotEmpty()) put("lp", f.lastPlayed)
                if (f.nickname.isNotEmpty()) put("nn", f.nickname)
                if (f.memo.isNotEmpty()) put("mm", f.memo)
            })
        }
        prefs(context).edit().putString(KEY_LIST, arr.toString()).apply()
    }

    fun add(context: Context, friend: Friend) = save(context, list(context) + friend)

    fun rename(context: Context, index: Int, name: String) {
        val friends = list(context).toMutableList()
        if (index !in friends.indices) return
        friends[index] = friends[index].copy(name = name)
        save(context, friends)
    }

    /** あだ名を付ける（空にすると名前の表示に戻る）。触るのはフレンド一覧の保存だけ */
    fun setNickname(context: Context, index: Int, nickname: String) {
        val friends = list(context).toMutableList()
        if (index !in friends.indices) return
        friends[index] = friends[index].copy(nickname = nickname.trim())
        save(context, friends)
    }

    /** メモを書き換える（空にすると消える）。触るのはフレンド一覧の保存だけ */
    fun setMemo(context: Context, index: Int, memo: String) {
        val friends = list(context).toMutableList()
        if (index !in friends.indices) return
        friends[index] = friends[index].copy(memo = memo.trim())
        save(context, friends)
    }

    /** 今日の日付（この端末のタイムゾーンで yyyy-MM-dd） */
    fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /** 保存形式（yyyy-MM-dd）を表示用（yyyy/M/d）にする。違う形ならそのまま返す */
    fun displayDate(iso: String): String {
        val p = iso.split('-')
        if (p.size != 3) return iso
        val y = p[0].toIntOrNull() ?: return iso
        val m = p[1].toIntOrNull() ?: return iso
        val d = p[2].toIntOrNull() ?: return iso
        return "$y/$m/$d"
    }

    /**
     * そのフレンドと「今日対戦した」と記録する。呼ぶのは、フレンド経由で部屋に入って
     * 実際に接続できたとき（EmulatorActivity）だけ。コードに合うフレンドが無ければ何もしない
     * （セッションの途中で削除されていた場合など）。すでに今日なら書き直さない。
     */
    fun markPlayed(context: Context, code: Long) {
        val friends = list(context)
        val i = friends.indexOfFirst { it.code == code }
        if (i < 0) return
        val today = today()
        if (friends[i].lastPlayed == today) return
        val next = friends.toMutableList()
        next[i] = next[i].copy(lastPlayed = today)
        save(context, next)
    }

    /** フレンドを消す。触るのはフレンド一覧の保存だけで、ほかの設定には触らない */
    fun remove(context: Context, index: Int) {
        val friends = list(context).toMutableList()
        if (index !in friends.indices) return
        friends.removeAt(index)
        save(context, friends)
    }
}

/** フレンドの画面（自分のコード・自分の部屋を開く・フレンド一覧・追加） */
object FriendsDialog {

    /** 通信プレイの画面（NetDialog）と同じ初期値で NetPlan を作る */
    private fun basePlan(activity: AppCompatActivity, method: Int, role: Int, host: String, port: Int, room: Long): NetPlan {
        val p = activity.getSharedPreferences("net", Context.MODE_PRIVATE)
        return NetPlan(
            method, role, host, port, room,
            runCatching { p.getBoolean("speculate", true) }.getOrDefault(true), null,
            runCatching { p.getBoolean("multiSpec", false) }.getOrDefault(false), runCatching { p.getInt("rbDelay", 1) }.getOrDefault(1), runCatching { p.getInt("rbShare", 0) }.getOrDefault(0),
            runCatching { p.getInt("rbPlayers", 2) }.getOrDefault(2).coerceIn(2, 4), runCatching { p.getBoolean("rbSpectate", false) }.getOrDefault(false), runCatching { p.getBoolean("ipv6", false) }.getOrDefault(false),
            runCatching { p.getBoolean("rbLink", false) }.getOrDefault(false), "", runCatching { p.getBoolean("rbDelayAuto", true) }.getOrDefault(true),
        )
    }

    /**
     * 中継サーバーを決めてから onPlan を呼ぶ。通信プレイの画面の中継の分岐と同じ動き
     * （候補が 1 つなら速さを測って知らせてからそれ、複数なら一番速いもの、無ければ知らせる）。
     * includeHistory のときは、履歴にある中継サーバーも候補に足す（自分の部屋を開くときだけ）。
     */
    private fun startViaRelay(activity: AppCompatActivity, method: Int, role: Int, hostText: String, defPort: Int, room: Long, includeHistory: Boolean = false, onPlan: (NetPlan) -> Unit) {
        // 自分の部屋を開くときだけ、履歴にある中継サーバーも候補に足す。
        // フレンドの部屋に入るときは、そのフレンドの中継サーバーが決まっているので足さない
        val field = RelayPicker.candidates(hostText, defPort)
        val list = if (includeHistory) {
            val history = RecentRooms.list(activity).map { RelayPicker.Candidate(it.host, it.port) }
            RelayPicker.withHistory(field, history)
        } else field
        if (list.isEmpty()) {
            Toast.makeText(activity, R.string.net_relay_missing, Toast.LENGTH_LONG).show()
            return
        }
        if (list.size == 1) {
            // 1 つだけ：速さを測って知らせてから始める（測れなくても、そのまま始める）
            val only = list[0]
            RelayPicker.pick(list) { ranked ->
                Handler(Looper.getMainLooper()).post {
                    val ms = ranked.firstOrNull()?.ms
                    if (ms != null) {
                        Toast.makeText(activity, activity.getString(R.string.net_relay_picked, only.host, ms), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(activity, activity.getString(R.string.relay_unmeasured, only.host), Toast.LENGTH_LONG).show()
                    }
                    onPlan(basePlan(activity, method, role, only.host, only.port, room))
                }
            }
            return
        }
        Toast.makeText(activity, activity.getString(R.string.net_relay_picking, list.size), Toast.LENGTH_SHORT).show()
        RelayPicker.pick(list) { ranked ->
            Handler(Looper.getMainLooper()).post {
                val best = ranked.firstOrNull { it.ms != null }
                if (best == null) {
                    Toast.makeText(activity, R.string.net_relay_none, Toast.LENGTH_LONG).show()
                    return@post
                }
                val c = best.candidate
                Toast.makeText(activity, activity.getString(R.string.net_relay_picked, c.host, best.ms), Toast.LENGTH_LONG).show()
                onPlan(basePlan(activity, method, role, c.host, c.port, room))
            }
        }
    }

    /** 自分の部屋用の中継サーバー（通信プレイの画面に書いてあるもの）。未設定なら null */
    private fun myRelay(activity: AppCompatActivity): RelayPicker.Candidate? {
        val p = activity.getSharedPreferences("net", Context.MODE_PRIVATE)
        return RelayPicker.candidates(runCatching { p.getString("relayHost", "") }.getOrNull() ?: "", runCatching { p.getInt("port", NetPlan.DEFAULT_PORT) }.getOrDefault(NetPlan.DEFAULT_PORT)).firstOrNull()
    }

    /**
     * 自分の QR の文字列。画面に出すときも画像で共有するときも、この同じ文字列を使う。
     * 既存の部屋 QR と同じ形（NetPlan.qrText）に、自分の名前を fn= で足す。
     * 既存の読み取りは fn を無視するので、古い版でも部屋への入室はそのままできる。
     * 中継サーバーが未設定なら null。
     */
    private fun myQrText(activity: AppCompatActivity, code: Long): String? {
        val relay = myRelay(activity) ?: return null
        val plan = basePlan(activity, NetMethod.RELAY, 0, relay.host, relay.port, code)
        return Friends.qrWithName(plan.qrText(null), Friends.myName(activity))
    }

    /**
     * 自分の QR を画像（PNG）にして、ほかのアプリへ送る。
     * 画像の中身は QR と、その下に書くフレンドコードの数字だけ（数字は人が手で打つとき用）。
     * QR の絵は QrCode.bitmap のものをそのまま 1 倍で貼るので、画面の QR と中身は全く同じ。
     * 共有用ファイルは cache の share/ に固定名で置き、共有のたびに上書きする（溜まらない）。
     */
    private fun shareQrImage(activity: AppCompatActivity, qrText: String, code: Long) {
        val ok = runCatching {
            val qrSize = 720
            val captionH = 120
            val qr = QrCode.bitmap(qrText, qrSize)
            val image = Bitmap.createBitmap(qrSize, qrSize + captionH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(qr, 0f, 0f, null)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 64f
                typeface = Typeface.MONOSPACE
                textAlign = Paint.Align.CENTER
            }
            // 数字は QR の下の帯の中央に置く（QR の絵そのものには一切触らない）
            canvas.drawText(code.toString(), qrSize / 2f, qrSize + captionH * 0.68f, paint)
            val dir = File(activity.cacheDir, "share").apply { mkdirs() }
            val file = File(dir, "friend_qr.png")
            FileOutputStream(file).use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out) }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, activity.getString(R.string.friend_qr_share)))
        }.isSuccess
        if (!ok) Toast.makeText(activity, R.string.friend_qr_share_failed, Toast.LENGTH_LONG).show()
    }

    /** 並びの選択肢の名前。並びの位置が Friends.SORT_* の値と一致するように並べる */
    private fun sortLabels(activity: AppCompatActivity): Array<String> = arrayOf(
        activity.getString(R.string.friend_sort_registered),
        activity.getString(R.string.friend_sort_name),
        activity.getString(R.string.friend_sort_last_played),
    )

    fun show(activity: AppCompatActivity, onPlan: (NetPlan) -> Unit) {
        val d = activity.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        var code = Friends.myCode(activity)
        val codeView = TextView(activity)
        fun updateCodeView() {
            codeView.text = activity.getString(R.string.friend_my_code, code)
        }
        updateCodeView()
        root.addView(codeView)
        val nameBtn = Button(activity)
        fun updateNameBtn() {
            val n = Friends.myName(activity)
            nameBtn.text = if (n.isEmpty()) activity.getString(R.string.friend_my_name_set)
            else activity.getString(R.string.friend_my_name, n)
        }
        updateNameBtn()
        nameBtn.setOnClickListener { editMyName(activity) { updateNameBtn() } }
        root.addView(nameBtn)
        val reissueBtn = Button(activity).apply { setText(R.string.friend_reissue) }
        reissueBtn.setOnClickListener {
            PadDialog(activity)
                .setTitle(R.string.friend_reissue_confirm)
                .setPositiveButton(R.string.friend_reissue) { _, _ ->
                    // 確定した時点でこのダイアログは閉じるので、続けて押しても再発行は 1 回だけ
                    code = Friends.reissueCode(activity)
                    updateCodeView()
                    Toast.makeText(activity, activity.getString(R.string.friend_reissued, code), Toast.LENGTH_LONG).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        root.addView(reissueBtn)
        val qrBtn = Button(activity).apply { setText(R.string.net_qr_show) }
        val qrShareBtn = Button(activity).apply { setText(R.string.friend_qr_share) }
        val openBtn = Button(activity).apply { setText(R.string.friend_open_room) }
        root.addView(qrBtn)
        root.addView(qrShareBtn)
        root.addView(openBtn)
        root.addView(TextView(activity).apply {
            setText(R.string.friend_note)
            setPadding(0, pad / 2, 0, pad / 2)
        })
        val sortBtn = Button(activity)
        fun updateSortBtn() {
            sortBtn.text = activity.getString(R.string.friend_sort) + ": " + sortLabels(activity)[Friends.sortMode(activity)]
        }
        updateSortBtn()
        root.addView(sortBtn)
        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        root.addView(rows)
        val addBtn = Button(activity).apply { setText(R.string.friend_add) }
        root.addView(addBtn)

        val dialog = PadDialog(activity)
            .setTitle(R.string.friend_title)
            .setView(ScrollView(activity).apply { addView(root) })
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun start(plan: NetPlan) {
            dialog.dismiss()
            onPlan(plan)
        }

        qrBtn.setOnClickListener {
            val text = myQrText(activity, code)
            if (text == null) {
                Toast.makeText(activity, R.string.friend_need_relay, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            QrCode.show(activity, text)
        }
        qrShareBtn.setOnClickListener {
            val text = myQrText(activity, code)
            if (text == null) {
                Toast.makeText(activity, R.string.friend_need_relay, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            shareQrImage(activity, text, code)
        }
        openBtn.setOnClickListener {
            val p = activity.getSharedPreferences("net", Context.MODE_PRIVATE)
            val relayText = runCatching { p.getString("relayHost", "") }.getOrNull() ?: ""
            if (relayText.isBlank()) {
                Toast.makeText(activity, R.string.friend_need_relay, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            startViaRelay(activity, NetMethod.RELAY, 0, relayText, runCatching { p.getInt("port", NetPlan.DEFAULT_PORT) }.getOrDefault(NetPlan.DEFAULT_PORT), code, includeHistory = true) { plan -> start(plan) }
        }

        fun refresh() {
            rows.removeAllViews()
            val friends = Friends.list(activity)
            if (friends.isEmpty()) {
                rows.addView(TextView(activity).apply { setText(R.string.friend_empty) })
                return
            }
            // 表示順は保存順と別。行を押したときの名前変更・削除は、表示位置ではなく
            // 保存順の番号（index）で触る（並び替えた表示で別の人を消さないため）
            Friends.displayOrder(friends, Friends.sortMode(activity)).forEach { index ->
                val f = friends[index]
                rows.addView(Button(activity).apply {
                    val last = if (f.lastPlayed.isEmpty()) activity.getString(R.string.friend_last_never)
                        else activity.getString(R.string.friend_last_played, Friends.displayDate(f.lastPlayed))
                    // 出す名前はあだ名優先。メモがあれば、その下に続けて出す
                    text = "${f.displayName()}（${f.code}）\n$last" + if (f.memo.isNotEmpty()) "\n${f.memo}" else ""
                    setOnClickListener { actions(activity, index, f, onPlan = { plan -> start(plan) }, refresh = { refresh() }) }
                })
            }
        }
        sortBtn.setOnClickListener {
            PadDialog(activity)
                .setTitle(R.string.friend_sort)
                .setSingleChoiceItems(sortLabels(activity), Friends.sortMode(activity)) { d, which ->
                    // 選択肢の位置は Friends.SORT_* の値と一致させてある
                    Friends.setSortMode(activity, which)
                    updateSortBtn()
                    refresh()
                    d.dismiss()
                }
                .show()
        }
        addBtn.setOnClickListener { add(activity, refresh = { refresh() }) }
        refresh()
        dialog.show()
    }

    /** 自分の名前の設定（自分の QR に入って相手へ渡る。空で保存すると未設定に戻る） */
    private fun editMyName(activity: AppCompatActivity, refresh: () -> Unit) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(Friends.myName(activity))
        }
        PadDialog(activity)
            .setTitle(R.string.friend_my_name_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                Friends.setMyName(activity, input.text.toString())
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** フレンドを押したときの選択（部屋に入る／名前を変える／あだ名／メモ／削除） */
    private fun actions(activity: AppCompatActivity, index: Int, friend: Friends.Friend, onPlan: (NetPlan) -> Unit, refresh: () -> Unit) {
        val items = arrayOf(
            activity.getString(R.string.friend_join),
            activity.getString(R.string.friend_rename),
            activity.getString(R.string.friend_nickname),
            activity.getString(R.string.friend_memo),
            activity.getString(R.string.rom_delete),
        )
        PadDialog(activity)
            .setTitle(friend.displayName())
            .setItems(items) { _, which ->
                when (which) {
                    // 入る部屋がこのフレンドのものだと分かるよう、計画にフレンドコードを付けて渡す。
                    // EmulatorActivity は実際につながったときに、このコードのフレンドへ対戦日を記録する。
                    0 -> startViaRelay(activity, friend.method, 1, friend.relay, friend.port, friend.code) { plan ->
                        onPlan(plan.copy(friendCode = friend.code))
                    }
                    1 -> {
                        val input = EditText(activity).apply { setText(friend.name) }
                        PadDialog(activity)
                            .setTitle(R.string.friend_rename)
                            .setView(input)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                val name = input.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    Friends.rename(activity, index, name)
                                    refresh()
                                }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                    // あだ名（空で保存すると消えて、名前の表示に戻る）
                    2 -> {
                        val input = EditText(activity).apply {
                            inputType = InputType.TYPE_CLASS_TEXT
                            setText(friend.nickname)
                        }
                        PadDialog(activity)
                            .setTitle(R.string.friend_nickname)
                            .setView(input)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                Friends.setNickname(activity, index, input.text.toString())
                                refresh()
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                    // メモ（空で保存すると消える）
                    3 -> {
                        val input = EditText(activity).apply {
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            minLines = 3
                            setText(friend.memo)
                        }
                        PadDialog(activity)
                            .setTitle(R.string.friend_memo)
                            .setView(input)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                Friends.setMemo(activity, index, input.text.toString())
                                refresh()
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                    4 -> PadDialog(activity)
                        .setTitle(activity.getString(R.string.friend_delete_confirm, friend.displayName()))
                        .setPositiveButton(R.string.rom_delete) { _, _ ->
                            Friends.remove(activity, index)
                            refresh()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** フレンドの追加（コードを入力／QR コードを読み取る） */
    private fun add(activity: AppCompatActivity, refresh: () -> Unit) {
        val items = arrayOf(
            activity.getString(R.string.friend_add_manual),
            activity.getString(R.string.net_qr_scan),
        )
        PadDialog(activity)
            .setTitle(R.string.friend_add)
            .setItems(items) { _, which ->
                if (which == 0) addByCode(activity, refresh) else addByQr(activity, refresh)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addByCode(activity: AppCompatActivity, refresh: () -> Unit) {
        val d = activity.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val netPrefs = activity.getSharedPreferences("net", Context.MODE_PRIVATE)
        fun label(res: Int) = TextView(activity).apply { setText(res); setPadding(0, pad / 2, 0, 0) }
        val name = EditText(activity).apply { inputType = InputType.TYPE_CLASS_TEXT }
        val codeInput = EditText(activity).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val relay = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(runCatching { netPrefs.getString("relayHost", "") }.getOrNull() ?: "")
            hint = activity.getString(R.string.net_relay_hint)
        }
        // QR で読み取ったときのポート（手入力の保存値より優先。読み取らなければ null）
        var scannedPort: Int? = null
        val scanBtn = Button(activity).apply {
            setText(R.string.net_qr_scan)
            setOnClickListener {
                // 打ち込む代わりに、相手のフレンド QR を読み取って各欄へ入れる。
                // 受け付けるのは自分が出すのと同じ形の QR だけ（addByQr と同じ判定）
                val handle: (String) -> Unit = { text ->
                    val info = NetPlan.parseQr(text)
                    if (info == null || !NetMethod.needsRelay(info.method) || info.room <= 0) {
                        Toast.makeText(activity, R.string.net_qr_bad, Toast.LENGTH_LONG).show()
                    } else {
                        codeInput.setText(info.room.toString())
                        relay.setText(info.host)
                        scannedPort = info.port
                        val scannedName = Friends.nameFromQr(text)
                        if (scannedName != null && name.text.isEmpty()) name.setText(scannedName)
                    }
                }
                QrScanCamera.start(activity, onText = handle, onUnavailable = { QrCode.scan(activity, handle) })
            }
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(label(R.string.friend_name)); addView(name)
            addView(label(R.string.friend_code)); addView(codeInput)
            addView(scanBtn)
            addView(label(R.string.net_relay_label)); addView(relay)
        }
        PadDialog(activity)
            .setTitle(R.string.friend_add)
            .setView(root)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val code = codeInput.text.toString().toLongOrNull()?.takeIf { it in 1..0xFFFFFFFFL }
                val relayText = relay.text.toString().trim()
                if (code == null || relayText.isEmpty()) {
                    Toast.makeText(activity, R.string.friend_bad_code, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val friendName = name.text.toString().trim().ifEmpty { code.toString() }
                Friends.add(activity, Friends.Friend(friendName, code, relayText, scannedPort ?: runCatching { netPrefs.getInt("port", NetPlan.DEFAULT_PORT) }.getOrDefault(NetPlan.DEFAULT_PORT), NetMethod.RELAY))
                Toast.makeText(activity, activity.getString(R.string.friend_added, friendName), Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addByQr(activity: AppCompatActivity, refresh: () -> Unit) {
        // 内蔵カメラで読む。カメラが使えない端末では、今までの GMS 読み取りへ切り替える
        val handle: (String) -> Unit = { text ->
            val info = NetPlan.parseQr(text)
            if (info == null || !NetMethod.needsRelay(info.method) || info.room <= 0) {
                Toast.makeText(activity, R.string.net_qr_bad, Toast.LENGTH_LONG).show()
            } else {
                // QR に名前が入っていれば、最初から入れておく（保存前に直せる）
                val scannedName = Friends.nameFromQr(text)
                val input = EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    if (scannedName != null) setText(scannedName)
                }
                PadDialog(activity)
                    .setTitle(R.string.friend_name)
                    .setView(input)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val friendName = input.text.toString().trim().ifEmpty { info.room.toString() }
                        Friends.add(activity, Friends.Friend(friendName, info.room, info.host, info.port, info.method))
                        Toast.makeText(activity, activity.getString(R.string.friend_added, friendName), Toast.LENGTH_SHORT).show()
                        refresh()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        QrScanCamera.start(activity, onText = handle, onUnavailable = { QrCode.scan(activity, handle) })
    }
}
