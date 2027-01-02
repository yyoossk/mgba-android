package com.mgba.emulator

import android.content.ClipData
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * GBADuo 型パックの layout.json を Android の View で描く。
 * ウィジェット（column/row/box/text/image/bar/list/tabs/pages/button/spacer/input）、
 * バインディング（$path、{field}、{@index}、{ui.x}）、visibleIf / classIf / bindStyle、
 * onClick（set / navigate / back / call / zoom）、style.css の適用に対応する。
 * 描画は manifest.screen のデザイン座標で行い、全体を fit に合わせて拡大縮小する。
 */
class CompanionPackView(context: Context) : FrameLayout(context) {

    /** Lua の actions を呼ぶときに Activity へ渡す（書き込み可否や事前セーブは Activity 側） */
    var onCallAction: ((name: String, argsJson: String) -> String?)? = null

    /** 入力欄（input 部品）のキー受け取りが要る／要らなくなったときに付け先へ知らせる。
     * 下画面の窓は通常キー受け取り不可（FLAG_NOT_FOCUSABLE）で、そのままでは入力欄が
     * フォーカスを持てず文字入力できない。欄に触れたときだけ true、欄のフォーカスが
     * 外れたら false を知らせるので、付け先（パネル）はその間だけ窓のキー受け取りを
     * 戻すこと。フォーカス外しは、欄自身の喪失だけでなく、入力欄以外の部品のタップ
     * （releaseInputFocus）でも起きる */
    var onInputFocusChange: ((Boolean) -> Unit)? = null

    /** スクリプトへ渡す UI 状態（ページ選択・入力・ズーム等） */
    val ui = mutableMapOf<String, Any?>()

    private val stage = FrameLayout(context)
    private var css: CompanionCss? = null
    private var pack: CompanionPack? = null
    private var root: Node? = null
    private var designW = 538
    private var designH = 468
    private var fit = "contain"
    private val bitmapCache = HashMap<String, Bitmap?>()
    private var extraData = JSONObject()
    private var lastData = JSONObject()
    // actions の失敗の知らせの間引き用（同じ理由の連続表示は1回だけ出す）
    private var lastActionError: String? = null
    // update() の連続失敗の数。ネイティブ側の歯止め（COMP_PACK_ERR_LIMIT）と同じ上限で、
    // 止まった時点で知らせを1回だけ出す。成功したら戻す
    private var updateErrStreak = 0
    private var updateErrNotified = false
    private val pageHistory = mutableMapOf<String, MutableList<String>>()
    private var zoomView: ImageView? = null

    // レイアウト木の歯止め。実パックの実測は深さ最大18・静的ノード最大724件で、
    // この上限には一切触れない。取り込んだパックの細工した入れ子で Node 構築の
    // 再帰が StackOverflowError にならないためのもの（総数10000は list の上限と同じ桁）
    private val maxLayoutDepth = 64
    private val maxLayoutNodes = 10000
    // list 展開と empty 表示で動的に生成されたノードの、木全体での実在数。
    // 段ごとの上限ではなく、この総数が maxLayoutNodes を超えないことを
    // 全ての list が共有して守る（入れ子 list の掛け算を閉じるため）。
    // 生成時に加算し、部分木を取り除くときにその実在数ぶん減算する
    private var dynamicNodeCount = 0
    // 条件式の入れ子の歯止め（ネイティブ側の JSON 深さ上限と同じ桁）
    private val maxConditionDepth = 32

    init {
        addView(stage, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(p: CompanionPack) {
        // 中身を作り直すと入力欄も消えるため、キー受け取りを戻したままにしない
        onInputFocusChange?.invoke(false)
        pack = p
        lastActionError = null
        updateErrStreak = 0
        updateErrNotified = false
        designW = p.screenWidth
        designH = p.screenHeight
        fit = p.screenFit
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val cssText = p.styleFiles.joinToString("\n") { f -> runCatching { File(p.dir, f).readText() }.getOrDefault("") }
        css = CompanionCss(cssText, landscape, designW, designH)
        val layoutText = runCatching { File(p.dir, p.layoutFile).readText() }.getOrDefault("")
        val layoutJson = runCatching { JSONObject(layoutText) }.getOrNull()
        stage.removeAllViews()
        // 前の木の動的ノードは stage ごと破棄されるため、総数の数えも戻す
        dynamicNodeCount = 0
        bitmapCache.clear()
        extraData = JSONObject()
        pageHistory.clear()
        ui.clear()
        // 木を作る前に深さと静的総数を数え、上限を超えたら使えないパックとして
        // 倒す（layoutJson が読めなかった場合と同じく root は null のままにする）。
        // Node 構築自体も受け止め、構築の失敗で表示側へ例外を漏らさない
        root = layoutJson?.takeIf { layoutWithinLimits(it) }?.let {
            runCatching { Node(it, null).also { n -> stage.addView(n.view, LayoutParams(designW, designH)) } }.getOrNull()
        }
        requestLayout()
    }

    /** レイアウトの木の子の辿り方（layoutWithinLimits と list 展開時の
     * 部分木数えで共用する。Node 構築の computeKidSpecs と同じ辿り方：
     * pages／tabs の配列形式、children／child、list のテンプレートと empty） */
    private fun layoutKidSpecs(s: JSONObject): List<JSONObject> {
        val type = s.optString("type", "box")
        val kids = mutableListOf<JSONObject>()
        when {
            type == "list" -> {
                s.optJSONObject("template")?.let { kids += it }
                    ?: s.optJSONArray("children")?.let { a ->
                        for (i in 0 until a.length()) a.optJSONObject(i)?.let { kids += it }
                    }
                // empty も項目0件時にそのまま Node 化される部分木なので、他の
                // 部分木と同じく深さ・総数の数えに含める（文字列形式の empty は
                // オブジェクトではないため対象外で、Node 化も単体の text 止まり）
                s.optJSONObject("empty")?.let { kids += it }
            }
            type == "pages" -> s.optJSONArray("pages")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.optJSONObject("child")?.let { kids += it }
            }
            type == "tabs" -> s.optJSONArray("tabs")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.optJSONObject("child")?.let { kids += it }
            }
            else -> {
                val arr = s.optJSONArray("children")
                if (arr != null) {
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { kids += it }
                } else {
                    s.optJSONObject("child")?.let { kids += it }
                }
            }
        }
        return kids
    }

    /** 子を持つ button の text はラベル子としてノードが1つ増える（computeKidSpecs と同じ） */
    private fun layoutHasButtonLabel(s: JSONObject, kids: List<JSONObject>): Boolean =
        s.optString("type", "box") == "button" && kids.isNotEmpty() && s.has("text")

    /** レイアウトの木の深さと静的ノード総数が上限以内かを、Node 構築と同じ
     * 子の辿り方（pages／tabs の配列形式、children／child、list のテンプレートと
     * empty、子を持つ button のラベル子）で数えて確かめる */
    private fun layoutWithinLimits(spec: JSONObject): Boolean {
        var count = 0
        fun walk(s: JSONObject, depth: Int): Boolean {
            if (depth > maxLayoutDepth) return false
            count++
            if (count > maxLayoutNodes) return false
            val kids = layoutKidSpecs(s)
            if (layoutHasButtonLabel(s, kids)) {
                count++
                if (count > maxLayoutNodes) return false
            }
            return kids.all { walk(it, depth + 1) }
        }
        return walk(spec, 1)
    }

    /** 部分木の実ノード数を、layoutWithinLimits と同じ辿り方で数える。
     * 上限（maxLayoutNodes）を超えた時点で数えを止め、上限+1 を返す
     * （呼び出し側は上限との比だけを使うため、それ以上の正確な数は要らない。
     * 数え止めにより、細工した部分木でも数え自体が際限なく回ることはない）。
     * 深さも同じ上限で止める（bind 時に layoutWithinLimits を通過した木では
     * 深さ64以内が保証済みで、この止めには触れない） */
    private fun layoutSubtreeNodeCount(spec: JSONObject): Int {
        var count = 0
        fun walk(s: JSONObject, depth: Int): Boolean {
            if (depth > maxLayoutDepth) { count = maxLayoutNodes + 1; return false }
            count++
            if (count > maxLayoutNodes) return false
            val kids = layoutKidSpecs(s)
            if (layoutHasButtonLabel(s, kids)) {
                count++
                if (count > maxLayoutNodes) return false
            }
            return kids.all { walk(it, depth + 1) }
        }
        walk(spec, 1)
        return count
    }

    /** Node(spec) の構築で実際に生成されるノード数を数える。
     * layoutSubtreeNodeCount との違いは list の扱い: list の Node 構築は
     * テンプレートを子にしない（computeKidSpecs が空を返す）ため、list は
     * それ自身の1個止まりで、テンプレートと empty は数えない。それらが
     * 実際に生成されるのは内側の list 自身の applyList のときであり、
     * その時点で別途数える（だから入れ子でも二重数えにならない）。
     * 上限を超えた時点で数えを止め、上限+1 を返す（layoutSubtreeNodeCount と同じ作法） */
    private fun layoutCreateNodeCount(spec: JSONObject): Int {
        var count = 0
        fun walk(s: JSONObject, depth: Int): Boolean {
            if (depth > maxLayoutDepth) { count = maxLayoutNodes + 1; return false }
            count++
            if (count > maxLayoutNodes) return false
            // list の中身は Node 構築では作られないため、ここで止める
            if (s.optString("type", "box") == "list") return true
            val kids = layoutKidSpecs(s)
            if (layoutHasButtonLabel(s, kids)) {
                count++
                if (count > maxLayoutNodes) return false
            }
            return kids.all { walk(it, depth + 1) }
        }
        walk(spec, 1)
        return count
    }

    /** 入力欄のフォーカスを外し、窓のキー受け取りを付け先へ戻させる。
     * パックのボタン等の部品はフォーカスを持てない作りのため、タップしても入力欄から
     * フォーカスが移らず、喪失の知らせだけに頼ると受け取りが戻ったままになる。
     * フォーカスを明示的に外せば、入力欄側のフォーカス喪失の聞き手が既存の経路で
     * onInputFocusChange(false) を付け先へ届ける */
    private fun releaseInputFocus() {
        findFocus()?.clearFocus()
    }

    /** パックの tick（values 読み取り + update()）を実行して表示へ反映する */
    fun tick() {
        val p = pack ?: return
        val data = runCatching { p.tick(ui) }.getOrNull()
        if (data == null) {
            noteUpdateFailure(p)
            return
        }
        // extraData（call の戻り）を上に重ねる
        val keys = extraData.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            data.put(k, extraData.get(k))
        }
        lastData = data
        // applyData 内の Node 生成（list の empty／テンプレート等）で例外が出ても
        // 表示側へ漏らさない。失敗は tick の失敗と同じ作法で数える
        if (!runCatching { root?.applyData(data) }.isSuccess) {
            noteUpdateFailure(p)
            return
        }
        // tick と反映の両方が成功したら連続失敗の回数を戻す
        // （一過性のエラーでは自動で回復する）
        updateErrStreak = 0
        updateZoom()
    }

    /** update() の失敗を数える。ネイティブ側の歯止めと同じ上限（5回）まで続いたら、
     * 読み込み失敗（notePackFailure）と同じ作法で、理由つきの記録とトーストを1回だけ出す。
     * 止まった後はネイティブ側が update を呼ばないため、失敗の繰り返し自体も止まる */
    private fun noteUpdateFailure(p: CompanionPack) {
        if (updateErrNotified) return
        updateErrStreak++
        if (updateErrStreak < 5) return
        updateErrNotified = true
        val why = p.lastError()?.takeIf { it.isNotEmpty() } ?: "unknown"
        runCatching {
            CrashLog.write(context, "companion", "pack update stopped: pack=${p.id} reason=$why")
        }
        Toast.makeText(
            context,
            context.getString(R.string.panel_companion_unavailable) + ": " + why,
            Toast.LENGTH_LONG,
        ).show()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        val sx = w.toFloat() / designW
        val sy = h.toFloat() / designH
        val s = if (fit == "cover") maxOf(sx, sy) else minOf(sx, sy)
        stage.pivotX = 0f
        stage.pivotY = 0f
        stage.scaleX = s
        stage.scaleY = s
        val lp = stage.layoutParams as LayoutParams
        lp.width = designW
        lp.height = designH
        lp.leftMargin = ((w - designW * s) / 2).toInt()
        lp.topMargin = ((h - designH * s) / 2).toInt()
        stage.layoutParams = lp
    }

    private fun updateZoom() {
        val key = ui["__zoom"] as? String
        if (key.isNullOrEmpty()) {
            zoomView?.let { removeView(it) }
            zoomView = null
            return
        }
        val bmp = bitmapFor(key) ?: return
        if (zoomView == null) {
            zoomView = ImageView(context).apply {
                setBackgroundColor(0xE6000000.toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
                isClickable = true
                // 拡大表示を閉じるタップも入力欄以外の部品のタップなので、
                // 入力欄のフォーカスを外して窓のキー受け取りを戻す
                setOnClickListener { releaseInputFocus(); ui["__zoom"] = null; updateZoom() }
            }
            addView(zoomView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        zoomView?.setImageBitmap(bmp)
    }

    private fun bitmapFor(key: String): Bitmap? {
        if (bitmapCache.containsKey(key)) return bitmapCache[key]
        val arr = runCatching { NativeLib.companionPackImage(key) }.getOrNull()
        val bmp = if (arr != null && arr.size >= 2) {
            val w = arr[0]
            val h = arr[1]
            if (w > 0 && h > 0 && arr.size >= 2 + w * h) {
                Bitmap.createBitmap(arr, 2, w, w, h, Bitmap.Config.ARGB_8888)
            } else null
        } else null
        bitmapCache[key] = bmp
        return bmp
    }

    // ---------------- バインディング解決 ----------------

    private fun resolvePath(path: String, ctx: Any?, data: JSONObject): Any? {
        if (path.isEmpty()) return null
        if (path.startsWith("ui.")) return ui[path.substring(3)]
        if (path == "@index") return null
        var cur: Any? = ctx
        val parts = path.split('.')
        // ctx（リスト項目など）に無ければ data から引き直す
        fun walk(from: Any?): Any? {
            var c = from
            for (part in parts) {
                c = when (c) {
                    is JSONObject -> if (c.has(part)) c.get(part) else return null
                    is JSONArray -> part.toIntOrNull()?.let { if (it in 0 until c.length()) c.get(it) else return null } ?: return null
                    else -> return null
                }
            }
            return c
        }
        return walk(cur) ?: walk(data)
    }

    private fun template(text: String, ctx: Any?, index: Int, data: JSONObject): String {
        return Regex("\\{([^{}]+)\\}").replace(text) { m ->
            val key = m.groupValues[1].trim()
            when {
                key == "@index" -> index.toString()
                key.startsWith("ui.") -> ui[key.substring(3)]?.toString() ?: ""
                else -> resolvePath(key, ctx, data)?.let { stringify(it) } ?: ""
            }
        }
    }

    private fun stringify(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is Double -> if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Float -> if (v == Math.floor(v.toDouble())) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    /** "$path" なら解決した値、"{...}" を含めばテンプレート展開、それ以外はそのまま */
    private fun boundValue(raw: Any?, ctx: Any?, index: Int, data: JSONObject): Any? = when {
        raw is String && raw.startsWith("$") -> resolvePath(raw.substring(1), ctx, data)
        raw is String && raw.contains('{') -> template(raw, ctx, index, data)
        else -> raw
    }

    private fun truthy(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty() && v != "false"
        else -> true
    }

    private fun condition(cond: Any?, ctx: Any?, index: Int, data: JSONObject, depth: Int = 0): Boolean {
        // 入れ子が上限を超えたら条件は成り立たないものとして打ち切る
        // （細工した条件式で毎 tick の評価が StackOverflowError にならないため）
        if (depth > maxConditionDepth) return false
        return when (cond) {
        is String -> truthy(boundValue(cond, ctx, index, data))
        is Boolean -> cond
        is JSONObject -> {
            when {
                cond.has("all") -> {
                    val a = cond.optJSONArray("all")
                    a != null && (0 until a.length()).all { condition(a.get(it), ctx, index, data, depth + 1) }
                }
                cond.has("any") -> {
                    val a = cond.optJSONArray("any")
                    a != null && (0 until a.length()).any { condition(a.get(it), ctx, index, data, depth + 1) }
                }
                cond.has("not") -> !condition(cond.get("not"), ctx, index, data, depth + 1)
                cond.has("path") -> {
                    val v = resolvePath(cond.getString("path"), ctx, data)
                    val target = boundValue(cond.opt("value"), ctx, index, data)
                    when {
                        cond.has("equals") -> compareEq(v, boundValue(cond.get("equals"), ctx, index, data))
                        cond.has("notEquals") -> !compareEq(v, boundValue(cond.get("notEquals"), ctx, index, data))
                        cond.has("gt") -> numOf(v) > numOf(boundValue(cond.get("gt"), ctx, index, data))
                        cond.has("gte") -> numOf(v) >= numOf(boundValue(cond.get("gte"), ctx, index, data))
                        cond.has("lt") -> numOf(v) < numOf(boundValue(cond.get("lt"), ctx, index, data))
                        cond.has("lte") -> numOf(v) <= numOf(boundValue(cond.get("lte"), ctx, index, data))
                        else -> truthy(v)
                    }.let { if (target != null && !cond.has("equals") && !cond.has("notEquals") && !cond.has("gt") && !cond.has("gte") && !cond.has("lt") && !cond.has("lte")) compareEq(v, target) else it }
                }
                else -> true
            }
        }
        else -> true
        }
    }

    private fun compareEq(a: Any?, b: Any?): Boolean {
        if (a is Number && b is Number) return a.toDouble() == b.toDouble()
        if (a is Number && b is String) return a.toDouble() == (b.toDoubleOrNull() ?: Double.NaN)
        if (a is String && b is Number) return (a.toDoubleOrNull() ?: Double.NaN) == b.toDouble()
        return stringify(a) == stringify(b)
    }

    private fun numOf(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: 0.0
        is Boolean -> if (v) 1.0 else 0.0
        else -> 0.0
    }

    // ---------------- ノード ----------------

    inner class Node(val spec: JSONObject, val parent: Node?) {
        val type: String = spec.optString("type", "box")
        val id: String? = spec.optString("id").ifEmpty { null }
        val baseClasses: Set<String> = spec.optString("class").split(' ').filter { it.isNotEmpty() }.toSet()
        var activeClasses: Set<String> = baseClasses
        var view: View
        val children = mutableListOf<Node>()
        // 子ノードの材料。children 配列のほか、pages／tabs の配列形式（各要素の child）と
        // 単体の child 形式もここで同じ並びに直す（実配布パックの形式）
        private val kidSpecs: List<JSONObject> = computeKidSpecs()
        // tabs 配列形式の見出し（タブの並びと同順）。children 形式では空
        private val tabTitles: List<String> = if (type == "tabs") {
            spec.optJSONArray("tabs")?.let { a ->
                (0 until a.length()).map { a.optJSONObject(it)?.optString("title") ?: "" }
            } ?: emptyList()
        } else emptyList()
        private var selectedTab = 0
        private var tabBar: LinearLayout? = null
        private var tabContent: FrameLayout? = null
        private val tabLabels = mutableListOf<TextView>()
        // list の empty 表示専用のノード（children には入れない）
        private var emptyNode: Node? = null
        // list 展開／empty 表示で動的に生成されたノードかどうか。
        // 木全体の動的ノード総数（dynamicNodeCount）の数えに使う
        private var isDynamicNode = false
        var itemCtx: Any? = null
        var itemIndex: Int = -1
        private var lastStyle: Map<String, String> = emptyMap()
        private var lastVars: Map<String, String> = emptyMap()
        // CSS の display:none で隠した間の印（戻すときに VISIBLE へ戻すため）
        private var displayGone = false
        private var barFill: View? = null
        private var barSpacer: View? = null
        private var applying = false

        init {
            view = createView()
            // pages の初期ページは、ui にまだ値が無いときだけ initial（無ければ先頭）で種をまく。
            // 子を作る前に行うのは、本家の作り（ページ登録時に初期値を入れる）と揃えるため
            if (type == "pages") {
                val key = spec.optString("state", "page")
                if (ui[key] == null) {
                    val init = spec.optString("initial").ifEmpty { null }
                        ?: kidSpecs.firstOrNull()?.optString("id")?.ifEmpty { null }
                    if (!init.isNullOrEmpty()) ui[key] = init
                }
            }
            for (childSpec in kidSpecs) {
                val child = Node(childSpec, this)
                children += child
                addChildView(child)
            }
            if (type == "tabs" && tabTitles.isNotEmpty()) {
                tabTitles.forEachIndexed { i, title ->
                    val tv = TextView(context).apply {
                        text = title
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f)
                        setPadding(16, 8, 16, 8)
                        isClickable = true
                        setOnClickListener {
                            releaseInputFocus()
                            selectedTab = i
                            refreshTabSelection()
                            // tick／handleClick と同じく、反映中の例外を表示側へ漏らさない
                            runCatching { root?.applyData(lastData) }
                        }
                    }
                    tabLabels += tv
                    tabBar?.addView(tv, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                }
                refreshTabSelection()
            }
            if (type == "button" || spec.has("onClick")) {
                view.isClickable = true
                view.setOnClickListener {
                    // 入力欄以外の部品のタップでは、先に入力欄のフォーカスを外して
                    // 窓のキー受け取りを戻す（ボタンはフォーカスを持てないため、
                    // タップだけでは入力欄のフォーカスは外れない）。入力欄自身の
                    // タップは従来どおりフォーカス取得へ進ませる
                    if (type != "input") releaseInputFocus()
                    handleClick()
                }
                // :pressed の規則を押下・解除へ追随させる。View 自身が isPressed を
                // 更新した後の状態で計算し直すため、受け口では post へ委ねる。
                // 戻り値は false（タッチの通常処理・クリックは従来どおり進ませる）
                view.setOnTouchListener { _, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            view.post { applyOwnStyle(lastData, ctx(lastData)) }
                    }
                    false
                }
            }
            if (type == "input") setupInput()
            if (spec.has("drag")) setupDrag()
            if (spec.has("onDrop")) setupDropTarget()
        }

        private fun computeKidSpecs(): List<JSONObject> {
            if (type == "list") return emptyList()
            if (type == "pages") {
                spec.optJSONArray("pages")?.let { arr ->
                    return (0 until arr.length()).mapNotNull { i ->
                        val e = arr.optJSONObject(i) ?: return@mapNotNull null
                        val child = e.optJSONObject("child") ?: return@mapNotNull null
                        val name = e.optString("name")
                        if (name.isEmpty()) return@mapNotNull child
                        // ページの識別は name を id として扱う（navigate の文字列指定と揃える）。
                        // 元の spec は書き換えず複製へ入れる
                        JSONObject(child.toString()).put("id", name)
                    }
                }
            }
            if (type == "tabs") {
                spec.optJSONArray("tabs")?.let { arr ->
                    return (0 until arr.length()).mapNotNull { i ->
                        arr.optJSONObject(i)?.optJSONObject("child")
                    }
                }
            }
            val list = mutableListOf<JSONObject>()
            val kids = spec.optJSONArray("children")
            if (kids != null) {
                for (i in 0 until kids.length()) kids.optJSONObject(i)?.let { list += it }
            } else {
                spec.optJSONObject("child")?.let { list += it }
            }
            // 子を持つ button の text は、本家と同じく先頭のラベル子として表示する
            if (type == "button" && list.isNotEmpty() && spec.has("text")) {
                list.add(0, JSONObject().put("type", "text").put("text", spec.opt("text")))
            }
            return list
        }

        private fun refreshTabSelection() {
            tabLabels.forEachIndexed { i, tv ->
                tv.typeface = if (i == selectedTab) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                tv.alpha = if (i == selectedTab) 1f else 0.6f
            }
            children.forEachIndexed { i, child ->
                child.view.visibility = if (i == selectedTab) View.VISIBLE else View.GONE
            }
        }

        private fun createView(): View {
            val c = context
            return when (type) {
                "column" -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                "row" -> LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                "list" -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                "pages" -> FrameLayout(c)
                "tabs" -> if (tabTitles.isNotEmpty()) {
                    // 配列形式は見出しの段＋中身の段の縦並びにする（本家の tab-bar／tab-content と同じ分け方）
                    val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                    val bar = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                    val content = FrameLayout(c)
                    tabBar = bar
                    tabContent = content
                    col.addView(bar, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                    col.addView(content, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                    col
                } else FrameLayout(c)
                "text" -> TextView(c).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f) }
                "button" -> if (kidSpecs.isNotEmpty()) {
                    // 子を持つ button は TextView では子を表示できないため、横並びの入れ物にする
                    LinearLayout(c).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        isClickable = true
                    }
                } else TextView(c).apply {
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f)
                    gravity = Gravity.CENTER
                    isClickable = true
                }
                "image" -> ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                "bar" -> {
                    val track = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                    barFill = View(c)
                    barSpacer = View(c)
                    track.addView(barFill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0f))
                    track.addView(barSpacer, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
                    track
                }
                "input" -> EditText(c).apply {
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f)
                    setSingleLine(true)
                }
                "spacer" -> View(c)
                else -> FrameLayout(c) // box など
            }
        }

        private fun addChildView(child: Node) {
            tabContent?.let { content ->
                content.addView(child.view, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
                return
            }
            when (val v = view) {
                is LinearLayout -> v.addView(child.view, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                is FrameLayout -> v.addView(child.view, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
                else -> Unit
            }
        }

        fun ctx(data: JSONObject): Any? = itemCtx ?: parent?.ctx(data) ?: data

        private fun ancestors(): List<Triple<String, String?, Set<String>>> {
            val out = mutableListOf<Triple<String, String?, Set<String>>>()
            var p = parent
            while (p != null) {
                out += Triple(p.type, p.id, p.activeClasses)
                p = p.parent
            }
            return out
        }

        fun applyData(data: JSONObject) {
            if (applying) return
            applying = true
            try {
                val ctx = ctx(data)
                // visibleIf
                if (spec.has("visibleIf")) {
                    view.visibility = if (condition(spec.get("visibleIf"), ctx, itemIndex, data)) View.VISIBLE else View.GONE
                    if (view.visibility == View.GONE) return
                }
                // classIf
                spec.optJSONObject("classIf")?.let { ci ->
                    val now = baseClasses.toMutableSet()
                    val keys = ci.keys()
                    while (keys.hasNext()) {
                        val cls = keys.next()
                        if (condition(ci.get(cls), ctx, itemIndex, data)) now += cls
                    }
                    activeClasses = now
                }
                // スタイルの計算と display の判定（visibleIf と同じ土俵で効かせる）。
                // display:none の間は visibleIf で GONE のときと同じく子の更新を止める
                if (!applyOwnStyle(data, ctx)) return
                when (type) {
                    "text", "button" -> {
                        // 子を持つ button は入れ物（LinearLayout）で TextView ではない。
                        // その場合の文字は子ノード側が出すため、ここでは何もしない
                        (view as? TextView)?.let { tv ->
                            val raw = if (spec.has("text")) spec.get("text") else spec.opt("value")
                            tv.text = stringify(boundValue(raw, ctx, itemIndex, data))
                        }
                    }
                    "image" -> {
                        val raw = spec.opt("src") ?: spec.opt("value")
                        val key = stringify(boundValue(raw, ctx, itemIndex, data))
                        if (key.startsWith("gfx:")) (view as ImageView).setImageBitmap(bitmapFor(key))
                    }
                    "bar" -> {
                        val v = numOf(boundValue(spec.opt("value"), ctx, itemIndex, data))
                        val max = numOf(boundValue(spec.opt("max"), ctx, itemIndex, data)).takeIf { it > 0 } ?: 100.0
                        val frac = (v / max).coerceIn(0.0, 1.0).toFloat()
                        (barFill?.layoutParams as? LinearLayout.LayoutParams)?.weight = frac * 1000f
                        (barSpacer?.layoutParams as? LinearLayout.LayoutParams)?.weight = (1f - frac) * 1000f
                        barFill?.requestLayout()
                    }
                    "list" -> applyList(data)
                    "pages", "tabs" -> {
                        if (type == "tabs" && tabTitles.isNotEmpty()) {
                            // 配列形式のタブ選択は ui ではなくノード側で持つ（本家と同じ）
                            for ((i, child) in children.withIndex()) {
                                child.view.visibility = if (i == selectedTab) View.VISIBLE else View.GONE
                            }
                        } else {
                            val key = spec.optString("state", "page")
                            var current = ui[key] as? String ?: children.firstOrNull()?.id
                            // 配列形式で、指定された名前のページが無いときは initial へ倒す（本家の作り）
                            if (spec.has("pages") && current != null && children.none { it.id == current }) {
                                val init = spec.optString("initial")
                                current = if (children.any { it.id == init }) init else children.firstOrNull()?.id
                            }
                            for (child in children) {
                                child.view.visibility = if (child.id == current || (current == null)) View.VISIBLE else View.GONE
                            }
                        }
                    }
                    "input" -> {
                        val et = view as EditText
                        if (!et.hasFocus()) {
                            val key = inputKey()
                            val now = ui[key]?.toString() ?: ""
                            if (et.text.toString() != now) et.setText(now)
                        }
                    }
                }
                for (child in children) {
                    if (type == "pages" || type == "tabs") {
                        // 非表示ページも状態は更新する（入力値などが消えないように）
                        child.applyData(data)
                    } else {
                        child.applyData(data)
                    }
                }
            } finally {
                applying = false
            }
        }

        /** このノード以下を全て動的ノードとして印を付け、付けた数を返す。
         * list 項目や empty の Node を作った直後に、その部分木に対して呼ぶ。
         * 入れ子の list の項目など、まだ存在しない中身は含まれない
         * （それらは生成される時点で別途印が付く） */
        private fun markDynamicSubtree(): Int {
            var n = 1
            isDynamicNode = true
            for (c in children) n += c.markDynamicSubtree()
            emptyNode?.let { n += it.markDynamicSubtree() }
            return n
        }

        /** このノード以下にある動的ノードの実在数を数える。
         * 部分木を取り除くときの減算と、作り直しで解放される数の算出に使う */
        private fun countDynamicSubtree(): Int {
            var n = if (isDynamicNode) 1 else 0
            for (c in children) n += c.countDynamicSubtree()
            emptyNode?.let { n += it.countDynamicSubtree() }
            return n
        }

        private fun applyList(data: JSONObject) {
            val container = view as LinearLayout
            val items = boundValue(spec.opt("items"), ctx(data), itemIndex, data)
            val arr: List<Any?> = when (items) {
                is JSONArray -> (0 until items.length()).map { items.get(it) }
                else -> emptyList()
            }
            // テンプレート1項目あたりのノード数。作り直し判定は「項目数」と「子ノード総数」
            // という単位の違う数同士で比べない（項目数が前回の子ノード総数と偶然一致する値へ
            // 変わると作り直しが素通りし、ノードの組と項目の対応がずれるため）。
            // 項目数×この数が子ノード総数と合うかどうかで見る。
            // テンプレートの形は2通り: 実パックの template 形式（単体のノード）と、
            // children 配列形式（テンプレート・手製パック）
            val templateSpecs: List<JSONObject> = spec.optJSONObject("template")?.let { listOf(it) }
                ?: spec.optJSONArray("children")?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                } ?: emptyList()
            val perItem = templateSpecs.size
            // 項目1件あたりの実ノード数。perItem（最上位スペック数）ではなく、
            // テンプレート部分木の実ノード数（layoutWithinLimits と同じ辿り方で
            // 数えた、子孫と button ラベル子を含む総数）を使う。最上位スペック数
            // だけで割ると、子を大量に持つテンプレートで生成ノード数が
            // 項目数×部分木ノード数となり、静的総数上限を項目数倍に突破できる
            val perItemNodes = templateSpecs.sumOf { layoutSubtreeNodeCount(it) }
            // 項目数の上限。項目数は Lua の update() 戻りで決まり、そのまま View の生成数に
            // なるため、巨大な項目数で UI スレッドが塞がらないよう先頭から上限件だけを使う。
            // 上限は総ノード数（項目数×perItemNodes）に対して効かせ、テンプレート
            // 部分木が大きい場合も生成総数は maxLayoutNodes（静的総数上限と同じ
            // 10000）以下に収まる。正規パックの項目数（ゲームデータ由来で
            // 数百件程度）とその部分木の大きさでは、この上限には触れない
            val maxItems = if (perItemNodes > 0) maxLayoutNodes / perItemNodes else maxLayoutNodes
            // 木全体で共有する総数上限（入れ子 list の掛け算を閉じる）。
            // この list が作り直す場合、今ある項目部分木と empty は解放されるため、
            // その実在数ぶんは使える数に戻る。残りを使い切っている場合は項目を
            // 作らない。項目1件の生成数は layoutCreateNodeCount（Node 構築で
            // 実際にできる数）で数える: 入れ子の list の中身はこの時点では
            // まだできておらず、内側の list が自身の applyList で同じ総数から
            // 別途引くため、段が増えても合計は上限を超えない
            val perItemCreateNodes = templateSpecs.sumOf { layoutCreateNodeCount(it) }
            val freedNodes = children.sumOf { it.countDynamicSubtree() } +
                (emptyNode?.countDynamicSubtree() ?: 0)
            val sharedMaxItems = if (perItemCreateNodes > 0) {
                ((maxLayoutNodes - (dynamicNodeCount - freedNodes)).coerceAtLeast(0)) / perItemCreateNodes
            } else maxLayoutNodes
            val capped = if (arr.size > minOf(maxItems, sharedMaxItems)) {
                arr.subList(0, minOf(maxItems, sharedMaxItems))
            } else arr
            // 項目があるのに上限で0件になった場合は、項目が本当に空のときと
            // 違い、empty 表示は出さない（空と誤認させる上に、その生成でも
            // 総数を超え得るため）。今ある項目と empty は取り除いて終わる
            if (capped.isEmpty() && arr.isNotEmpty()) {
                if (children.isNotEmpty()) {
                    dynamicNodeCount -= children.sumOf { it.countDynamicSubtree() }
                    container.removeAllViews()
                    children.clear()
                }
                emptyNode?.let {
                    dynamicNodeCount -= it.countDynamicSubtree()
                    container.removeView(it.view)
                    emptyNode = null
                }
                return
            }
            // 項目が空のときは empty の表示だけを出す（実パックでは文字列。ノード形式も受ける）
            if (capped.isEmpty()) {
                if (children.isNotEmpty()) {
                    dynamicNodeCount -= children.sumOf { it.countDynamicSubtree() }
                    container.removeAllViews()
                    children.clear()
                }
                val emptyRaw = spec.opt("empty")
                if (emptyRaw != null) {
                    if (emptyNode == null) {
                        val es = when (emptyRaw) {
                            is JSONObject -> emptyRaw
                            else -> JSONObject().put("type", "text")
                                .put("text", stringify(boundValue(emptyRaw, ctx(data), itemIndex, data)))
                        }
                        // empty の生成も木全体の総数に数える。残りが無ければ作らない
                        if (layoutCreateNodeCount(es) <= maxLayoutNodes - dynamicNodeCount) {
                            emptyNode = Node(es, this)
                            dynamicNodeCount += emptyNode!!.markDynamicSubtree()
                            container.addView(emptyNode!!.view, LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                        }
                    }
                    emptyNode?.applyData(data)
                }
                return
            }
            emptyNode?.let {
                dynamicNodeCount -= it.countDynamicSubtree()
                container.removeView(it.view)
                emptyNode = null
            }
            if (children.size != capped.size * perItem) {
                dynamicNodeCount -= children.sumOf { it.countDynamicSubtree() }
                container.removeAllViews()
                children.clear()
                capped.forEachIndexed { index, item ->
                    for (childSpec in templateSpecs) {
                        val child = Node(childSpec, this)
                        dynamicNodeCount += child.markDynamicSubtree()
                        child.itemCtx = item
                        child.itemIndex = index
                        children += child
                        addChildView(child)
                    }
                }
            } else if (perItem > 0) {
                // 作り直さない場合は、ノードの組（perItem 個）ごとに同じ項目を割り当て直す
                var ci = 0
                capped.forEachIndexed { index, item ->
                    for (k in 0 until perItem) {
                        children[ci].itemCtx = item
                        children[ci].itemIndex = index
                        ci++
                    }
                }
            }
            for (child in children) child.applyData(data)
        }

        private fun inputKey(): String {
            // 実パックの input は state がキーの指定（本家の作り）
            spec.optString("state").takeIf { it.isNotEmpty() }?.let { return it }
            spec.optString("bind").takeIf { it.isNotEmpty() }?.let { return it }
            val v = spec.optString("value")
            if (v.startsWith("{ui.")) return v.removePrefix("{ui.").removeSuffix("}")
            return "input"
        }

        private fun setupInput() {
            val et = view as EditText
            spec.optString("placeholder").takeIf { it.isNotEmpty() }?.let {
                et.hint = it
                et.setHintTextColor(Color.GRAY)
            }
            spec.optInt("maxLength", 0).takeIf { it > 0 }?.let {
                et.filters = arrayOf(InputFilter.LengthFilter(it))
            }
            // 下画面の窓はキー受け取り不可が既定で、欄はフォーカスを持てない。
            // 欄に触れた時点で付け先へ知らせて受け取りを戻してもらい（タッチ自体は
            // 受け取りと無関係に届く）、既定のタッチ処理でフォーカス取得へ進ませる。
            // 離れたときは戻してもらうが、別の入力欄へ移っただけなら戻さない
            et.setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) onInputFocusChange?.invoke(true)
                false
            }
            et.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    // フォーカスの移り先が確定してから、この View 内にフォーカスが
                    // 残っているかで判断する（残っていれば受け取りは戻さない）
                    post { if (findFocus() == null) onInputFocusChange?.invoke(false) }
                }
            }
            et.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    if (!applying) ui[inputKey()] = s?.toString() ?: ""
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            })
        }

        // ---------------- ドラッグ＆ドロップ ----------------

        /** 長押しでドラッグを始める。積み荷は drag の値を開始時点の文脈で解決した文字列。
         * dragIf がある場合は、その束縛が真のときだけ始められる（本家の作り） */
        private fun setupDrag() {
            view.setOnLongClickListener {
                val data = lastData
                val ctx = ctx(data)
                spec.opt("dragIf")?.let {
                    if (!truthy(boundValue(it, ctx, itemIndex, data))) return@setOnLongClickListener false
                }
                val payload = stringify(boundValue(spec.opt("drag"), ctx, itemIndex, data))
                val clip = ClipData.newPlainText("pack-drag", payload)
                view.startDragAndDrop(clip, View.DragShadowBuilder(view), payload, 0)
                true
            }
        }

        /** 落とし先。落とされたら onDrop のアクションを、{drag} が積み荷へ解決される
         * 文脈で実行する（本家の作り）。データは lastData の複製に drag を重ねたものを使う */
        private fun setupDropTarget() {
            view.setOnDragListener { _, ev ->
                when (ev.action) {
                    DragEvent.ACTION_DROP -> {
                        val payload = (ev.localState as? String)
                            ?: ev.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                            ?: ""
                        val raw = spec.opt("onDrop")
                        val actions: List<JSONObject> = when (raw) {
                            is JSONObject -> listOf(raw)
                            is JSONArray -> (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
                            else -> emptyList()
                        }
                        if (actions.isNotEmpty()) {
                            val dropData = JSONObject(lastData.toString()).put("drag", payload)
                            val ctx = ctx(dropData)
                            for (action in actions) runAction(action, ctx, dropData)
                        }
                        true
                    }
                    else -> true
                }
            }
        }

        // ---------------- スタイル ----------------

        /** CSS の状態条件（:pressed / :active / :disabled）と突き合わせる、このノードの今の状態 */
        private fun ownStates(): Set<String> {
            val out = mutableSetOf<String>()
            if (view.isPressed) out += "pressed"
            if (view.isActivated) out += "active"
            if (!view.isEnabled) out += "disabled"
            return out
        }

        /** ancestors() と同じ並び（親→祖先）の、各祖先の今の状態 */
        private fun ancestorStates(): List<Set<String>> {
            val out = mutableListOf<Set<String>>()
            var p = parent
            while (p != null) {
                out += p.ownStates()
                p = p.parent
            }
            return out
        }

        /**
         * 自分のスタイルを計算して当てる。状態条件はこの時点の View の状態で判定する。
         * display:none で隠した場合は false を返す（呼び出し側は子の更新を止める）。
         * CSS が無い・計算できない場合は何もせず true を返す
         */
        private fun applyOwnStyle(data: JSONObject, ctx: Any?): Boolean {
            val engine = css ?: return true
            val style = computeStyle(data, ctx) ?: return true
            val localVars = engine.varsFor(type, id, activeClasses, ancestors(), ownStates(), ancestorStates())
            val disp = style["display"]?.let { engine.resolveVars(it, localVars).trim().lowercase() }
            if (disp == "none") {
                view.visibility = View.GONE
                displayGone = true
                return false
            }
            if (displayGone) {
                view.visibility = View.VISIBLE
                displayGone = false
            }
            applyStyle(style, localVars)
            return true
        }

        /** CSS・bindStyle・インライン style を重ねた、このノードの生のスタイルを計算する */
        private fun computeStyle(data: JSONObject, ctx: Any?): Map<String, String>? {
            val engine = css ?: return null
            var style = engine.styleFor(type, id, activeClasses, ancestors(), ownStates(), ancestorStates())
            // bindStyle（値で決まるスタイル）を重ねる
            spec.optJSONObject("bindStyle")?.let { bs ->
                val merged = style.toMutableMap()
                val keys = bs.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    merged[k] = stringify(boundValue(bs.get(k), ctx, itemIndex, data))
                }
                style = merged
            }
            // インライン style（文字列 "a: b; c: d" またはオブジェクト）
            when (val inline = spec.opt("style")) {
                is String -> {
                    val merged = style.toMutableMap()
                    for (part in inline.split(';')) {
                        val colon = part.indexOf(':')
                        if (colon > 0) merged[part.substring(0, colon).trim().lowercase()] = part.substring(colon + 1).trim()
                    }
                    style = merged
                }
                is JSONObject -> {
                    val merged = style.toMutableMap()
                    val keys = inline.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        merged[k] = stringify(boundValue(inline.get(k), ctx, itemIndex, data))
                    }
                    style = merged
                }
            }
            return style
        }

        private fun applyStyle(style: Map<String, String>, localVars: Map<String, String>) {
            val engine = css ?: return
            // 祖先のクラスのテーマ切り替え等で継承する変数だけが変わった場合も
            // 解決し直すため、変数の組も前回と比較する
            if (style == lastStyle && localVars == lastVars && type != "bar") return
            lastStyle = style
            lastVars = localVars
            val resolved = style.mapValues { (_, v) -> engine.resolveVars(v, localVars) }
            applyBoxStyle(resolved)
            applyTextStyle(resolved)
            applyLayoutParams(resolved)
        }

        private fun backgroundDrawable(style: Map<String, String>): GradientDrawable? {
            var color: Int? = null
            var gradient: Pair<Int, Int>? = null
            val bg = style["background"] ?: style["background-color"]
            if (bg != null) {
                val g = Regex("linear-gradient\\(([^)]*)\\)").find(bg)
                if (g != null) {
                    val colors = Regex("#[0-9a-fA-F]{3,8}|rgba?\\([^)]*\\)|[a-zA-Z]+")
                        .findAll(g.groupValues[1]).map { it.value }
                        .filter { !it.matches(Regex("(to|top|bottom|left|right|deg|[0-9.]+%)")) }
                        .mapNotNull { CompanionCss.parseColor(it) }.toList()
                    if (colors.size >= 2) gradient = colors.first() to colors.last()
                } else {
                    color = CompanionCss.parseColor(bg)
                }
            }
            var borderColor: Int? = null
            var borderWidth = 0f
            style["border"]?.let { b ->
                if (b.trim() != "none") {
                    val parts = b.trim().split(Regex("\\s+"))
                    for (p in parts) {
                        CompanionCss.parseLength(p)?.let { borderWidth = it.first }
                        CompanionCss.parseColor(p)?.let { borderColor = it }
                    }
                }
            }
            style["border-color"]?.let { CompanionCss.parseColor(it)?.let { c -> borderColor = c } }
            style["border-width"]?.let { CompanionCss.parseLength(it)?.let { w -> borderWidth = w.first } }
            val radius = style["border-radius"]?.let { CompanionCss.parseLength(it)?.first } ?: 0f
            if (color == null && gradient == null && borderColor == null && radius == 0f) return null
            val d = GradientDrawable()
            if (gradient != null) {
                d.orientation = GradientDrawable.Orientation.TOP_BOTTOM
                d.colors = intArrayOf(gradient.first, gradient.second)
            } else if (color != null) {
                d.setColor(color)
            }
            if (borderColor != null && borderWidth > 0f) d.setStroke(borderWidth.toInt().coerceAtLeast(1), borderColor!!)
            if (radius > 0f) d.cornerRadius = radius
            return d
        }

        private fun applyBoxStyle(style: Map<String, String>) {
            backgroundDrawable(style)?.let { view.background = it }
                ?: run { if (style.containsKey("background") || style.containsKey("background-color")) view.background = null }
            style["opacity"]?.toFloatOrNull()?.let { view.alpha = it }
            // padding
            val pad = parseBox(style["padding"])
            val pl = style["padding-left"]?.let { CompanionCss.parseLength(it)?.first } ?: pad?.get(3)
            val pt = style["padding-top"]?.let { CompanionCss.parseLength(it)?.first } ?: pad?.get(0)
            val pr = style["padding-right"]?.let { CompanionCss.parseLength(it)?.first } ?: pad?.get(1)
            val pb = style["padding-bottom"]?.let { CompanionCss.parseLength(it)?.first } ?: pad?.get(2)
            if (pl != null && pt != null && pr != null && pb != null) {
                view.setPadding(pl.toInt(), pt.toInt(), pr.toInt(), pb.toInt())
            }
            if (view is LinearLayout) {
                val lin = view as LinearLayout
                val dir = style["flex-direction"]
                if (dir != null) lin.orientation = if (dir == "row") LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                when (style["justify-content"]) {
                    "center" -> lin.gravity = if (lin.orientation == LinearLayout.VERTICAL) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
                    "end", "flex-end" -> lin.gravity = if (lin.orientation == LinearLayout.VERTICAL) Gravity.BOTTOM else Gravity.END
                    "start", "flex-start" -> lin.gravity = if (lin.orientation == LinearLayout.VERTICAL) Gravity.TOP else Gravity.START
                }
                // gap: 子の間隔（先頭以外の margin）
                style["gap"]?.let { CompanionCss.parseLength(it)?.first }?.let { gap ->
                    for (i in 1 until lin.childCount) {
                        val child = lin.getChildAt(i)
                        (child.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                            if (lin.orientation == LinearLayout.VERTICAL) lp.topMargin = gap.toInt() else lp.leftMargin = gap.toInt()
                            child.layoutParams = lp
                        }
                    }
                }
            }
            if (type == "bar") {
                style["background"]?.let { CompanionCss.parseColor(it)?.let { c -> view.setBackgroundColor(c) } }
                // フィルの色は .fill 向け規則か、bar 自身の color から取る
                val fillStyle = css?.styleFor("fill", null, setOf("fill"), ancestors() + Triple(type, id, activeClasses))
                val fillColor = fillStyle?.get("background")?.let { CompanionCss.parseColor(it) }
                    ?: fillStyle?.get("background-color")?.let { CompanionCss.parseColor(it) }
                    ?: style["color"]?.let { CompanionCss.parseColor(it) }
                fillColor?.let { barFill?.setBackgroundColor(it) }
                style["height"]?.let { CompanionCss.parseLength(it)?.first }?.let { h ->
                    (view.layoutParams as? ViewGroup.LayoutParams)?.let { it.height = h.toInt() }
                }
            }
        }

        private fun parseBox(raw: String?): List<Float>? {
            if (raw == null) return null
            val nums = raw.trim().split(Regex("\\s+")).mapNotNull { CompanionCss.parseLength(it)?.first }
            return when (nums.size) {
                1 -> listOf(nums[0], nums[0], nums[0], nums[0])
                2 -> listOf(nums[0], nums[1], nums[0], nums[1])
                3 -> listOf(nums[0], nums[1], nums[2], nums[1])
                4 -> nums
                else -> null
            }
        }

        private fun applyTextStyle(style: Map<String, String>) {
            val tv = view as? TextView ?: return
            style["color"]?.let { CompanionCss.parseColor(it)?.let { c -> tv.setTextColor(c) } }
            style["font-size"]?.let { CompanionCss.parseLength(it)?.first?.let { s -> tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, s) } }
            // letter-spacing（CSS は px 指定、TextView は文字サイズ比で受けるため割り直す）
            style["letter-spacing"]?.let { raw ->
                CompanionCss.parseLength(raw)?.first?.let { px ->
                    if (tv.textSize > 0f) tv.letterSpacing = px / tv.textSize
                }
            }
            // line-height（px 指定は行の高さそのもの、単位なしは文字サイズへの倍率）
            style["line-height"]?.let { raw ->
                val s = raw.trim().lowercase()
                if (s.endsWith("px")) {
                    CompanionCss.parseLength(s)?.first?.let { px ->
                        if (tv.textSize > 0f) tv.setLineSpacing(0f, px / tv.textSize)
                    }
                } else {
                    s.toFloatOrNull()?.let { mult -> tv.setLineSpacing(0f, mult) }
                }
            }
            style["font-weight"]?.let { w ->
                tv.typeface = if (w == "bold" || (w.toIntOrNull() ?: 0) >= 600) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            when (style["text-align"]) {
                "center" -> tv.gravity = Gravity.CENTER
                "right", "end" -> tv.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                "left", "start" -> tv.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
        }

        private fun applyLayoutParams(style: Map<String, String>) {
            val lp = view.layoutParams ?: return
            val parentView = parent?.view
            var changed = false
            fun setW(w: Int) { if (lp.width != w) { lp.width = w; changed = true } }
            fun setH(h: Int) { if (lp.height != h) { lp.height = h; changed = true } }
            style["width"]?.let { raw ->
                CompanionCss.parseLength(raw)?.let { (num, pct) ->
                    if (!pct) setW(num.toInt())
                }
            }
            style["height"]?.let { raw ->
                CompanionCss.parseLength(raw)?.let { (num, pct) ->
                    if (!pct) setH(num.toInt())
                }
            }
            spec.opt("width")?.let { if (it is Number) setW(it.toInt()) }
            spec.opt("height")?.let { if (it is Number) setH(it.toInt()) }
            if (type == "spacer") {
                spec.optInt("size", 0).takeIf { it > 0 }?.let { s ->
                    if (parentView is LinearLayout && parentView.orientation == LinearLayout.VERTICAL) setH(s) else setW(s)
                }
            }
            // flex（LinearLayout の主軸方向の weight）
            val flex = style["flex"]?.toFloatOrNull() ?: spec.optDouble("flex", Double.NaN).takeIf { !it.isNaN() }?.toFloat()
            if (lp is LinearLayout.LayoutParams && flex != null) {
                if (lp.weight != flex) { lp.weight = flex; changed = true }
                if (parentView is LinearLayout) {
                    if (parentView.orientation == LinearLayout.VERTICAL && lp.height != 0) { lp.height = 0; changed = true }
                    if (parentView.orientation == LinearLayout.HORIZONTAL && lp.width != 0) { lp.width = 0; changed = true }
                }
            }
            // margin（padding と同じ作法: 個別指定が一括指定の辺より優先）
            val mar = parseBox(style["margin"])
            val ml = style["margin-left"]?.let { CompanionCss.parseLength(it)?.first } ?: mar?.get(3)
            val mt = style["margin-top"]?.let { CompanionCss.parseLength(it)?.first } ?: mar?.get(0)
            val mr = style["margin-right"]?.let { CompanionCss.parseLength(it)?.first } ?: mar?.get(1)
            val mb = style["margin-bottom"]?.let { CompanionCss.parseLength(it)?.first } ?: mar?.get(2)
            if (ml != null && mt != null && mr != null && mb != null && lp is ViewGroup.MarginLayoutParams) {
                lp.setMargins(ml.toInt(), mt.toInt(), mr.toInt(), mb.toInt())
                changed = true
            }
            if (changed) view.layoutParams = lp
        }

        // ---------------- onClick ----------------

        private fun handleClick() {
            val raw = spec.opt("onClick") ?: return
            // 文字列形式は "back" の略記だけ（本家の作り）
            if (raw is String) {
                if (raw == "back") runAction(JSONObject().put("back", true), ctx(lastData))
                return
            }
            val actions: List<JSONObject> = when (raw) {
                is JSONObject -> listOf(raw)
                is JSONArray -> (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
                else -> emptyList()
            }
            val ctx = ctx(lastData)
            for (action in actions) runAction(action, ctx)
        }

        private fun runAction(action: JSONObject, ctx: Any?, data: JSONObject = lastData) {
            when {
                action.has("set") -> {
                    val set = action.optJSONObject("set")
                    if (set != null) {
                        val keys = set.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            ui[k] = boundValue(set.get(k), ctx, itemIndex, data)
                        }
                    }
                }
                action.has("navigate") -> {
                    val nav = action.get("navigate")
                    val (stateKey, to) = when (nav) {
                        is String -> (findPages()?.spec?.optString("state", "page") ?: "page") to nav
                        is JSONObject -> (nav.optString("state").ifEmpty { findPages()?.spec?.optString("state", "page") ?: "page" }) to
                            stringify(boundValue(nav.opt("to") ?: nav.opt("page"), ctx, itemIndex, data))
                        else -> "page" to ""
                    }
                    if (to.isNotEmpty()) {
                        val cur = ui[stateKey] as? String
                        if (cur != null && cur != to) {
                            pageHistory.getOrPut(stateKey) { mutableListOf() }.add(cur)
                        }
                        ui[stateKey] = to
                    }
                }
                action.has("back") -> {
                    val pages = findPages()
                    val stateKey = pages?.spec?.optString("state", "page") ?: "page"
                    val hist = pageHistory[stateKey]
                    if (!hist.isNullOrEmpty()) ui[stateKey] = hist.removeAt(hist.size - 1)
                    else pages?.children?.firstOrNull()?.id?.let { ui[stateKey] = it }
                }
                action.has("call") -> {
                    val name = action.getString("call")
                    val args = JSONArray()
                    action.optJSONArray("args")?.let { a ->
                        for (i in 0 until a.length()) args.put(boundValue(a.get(i), ctx, itemIndex, data))
                    }
                    val cb = onCallAction
                    val result = cb?.invoke(name, args.toString())
                    if (result != null) {
                        lastActionError = null
                        runCatching { JSONObject(result) }.getOrNull()?.let { r ->
                            val keys = r.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                extraData.put(k, r.get(k))
                            }
                        }
                    } else if (cb != null) {
                        // 失敗時はネイティブ側が呼び出しの入口で理由を消してから失敗時に
                        // 入れ直すため、戻り値が null で理由が残っていれば今回の失敗。
                        // 結果なしの成功（理由が空）とは区別できる。無言で捨てず、
                        // 読み込み失敗と同じ文言で知らせる（同じ理由の連続表示は間引く）
                        val reason = pack?.lastError()?.takeIf { it.isNotEmpty() }
                        if (reason == null) {
                            lastActionError = null
                        } else if (reason != lastActionError) {
                            lastActionError = reason
                            runCatching {
                                CrashLog.write(context, "companion", "pack action failed: pack=${pack?.id} action=$name reason=$reason")
                            }
                            Toast.makeText(
                                context,
                                context.getString(R.string.panel_companion_unavailable) + ": " + reason,
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }
                action.has("zoom") -> {
                    val key = stringify(boundValue(action.get("zoom"), ctx, itemIndex, data))
                    ui["__zoom"] = if (ui["__zoom"] == key) null else key
                    updateZoom()
                }
            }
            // クリック後は即座に再描画（ページ切替など）。
            // tick と同じく、反映中の Node 生成の例外を表示側へ漏らさない
            runCatching { root?.applyData(lastData) }
        }

        private fun findPages(): Node? {
            var n: Node? = this
            while (n != null) {
                if (n.type == "pages" || n.type == "tabs") return n
                n = n.parent
            }
            return null
        }
    }
}
