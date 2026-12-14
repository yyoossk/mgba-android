package com.mgba.emulator

import java.util.concurrent.locks.ReentrantLock

/**
 * 同期どうしの直列化のための共有の鍵。
 *
 * クラウド同期（CloudSync）と NAS 同期（NasSync）は、同じローカルファイル
 * （files/saves の .sav、files/states の .ss*、shared_prefs の game_*.xml）を
 * 読み書きし、一時ファイル名（.mgbatmp）と上書き前の予備名（.beforesync）も
 * 同じものを使う。きっかけも同じ（起動時・ゲームを離れたとき）で、両方が
 * 別々の裏の糸で同時に走ると、同じファイルを奪い合って壊すおそれがある。
 * どちらの同期本体も、この鍵を取ってから走ることで、同時に走らないようにする。
 */
object SyncLock {
    val lock = ReentrantLock()
}
