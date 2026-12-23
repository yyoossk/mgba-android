package com.mgba.emulator

/**
 * アート（ボックスアート・ラベル）取得の「取得中」の印（ゲームと種類ごと、プロセス内で共有）。
 *
 * 自動取得（MainActivity の net の糸）と手動取得（io の糸）は別々の実行部品で、
 * 従来はゲーム単位の取得中管理が無かったため、同じゲームの同じ画像を二重に
 * 取りに行くことがあった。取得の入口で印を取り、取れなければ取得しない。
 * 終わったら外す。印はメモリ上だけにあり、プロセスが終われば消える。
 * 万一外し損ねた場合に備え、有効期限を過ぎた印は取得中とはみなさない
 * （取得 1 回がこの時間を超えることは、取得元の制限時間を全て積み重ねてもまず無い）
 */
object ArtInFlight {
    /** 印の有効期限（30 分） */
    private const val STALE_MS = 30L * 60 * 1000

    /** 印（鍵 → 取り始めた時刻） */
    private val marks = HashMap<String, Long>()

    /** 印の鍵（種類は "box" か "label"） */
    fun key(store: RomStore, romName: String, kind: String) = kind + ":" + store.saveKey(romName)

    /**
     * 取得を始める。既に同じゲーム・同じ種類が取得中なら false を返し、
     * 呼び出し側は取得しない（二重取りの防止）
     */
    @Synchronized
    fun begin(key: String): Boolean {
        val now = System.currentTimeMillis()
        val at = marks[key]
        if (at != null && now - at < STALE_MS) return false
        marks[key] = now
        return true
    }

    /** 取得が終わった（印を外す） */
    @Synchronized
    fun end(key: String) {
        marks.remove(key)
    }
}

/**
 * アート取得で「通信そのものができなかった」ことの記録（糸ごと）。
 *
 * ボックス側（BoxArt）には従来から同じ役割の記録があり、通信失敗のときは
 * 「見つからなかった印」を付けない区別をしていた。ラベル側にはその区別が
 * 無く、一時的な通信失敗でも 7 日間の印が付いていた。ラベル側の取得部品
 * （CartLabels・RepoArt・SlotArt）は経路をまたいで使われるため、記録は
 * この共通の置き場に置き、各ダウンロード実装が IOException のときに印を
 * 付け、CartLabels.fetch が取得の開始で消し、終わりに見る
 */
object ArtNet {
    private val failed = ThreadLocal<Boolean>()

    /** 取得の開始で消す */
    fun reset() {
        failed.set(false)
    }

    /** 通信そのものができなかった（IOException）ときに、ダウンロード側が呼ぶ */
    fun noteFailure() {
        failed.set(true)
    }

    /** この取得の中で通信失敗があったか */
    fun wasFailed(): Boolean = failed.get() == true
}
