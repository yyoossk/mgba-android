package com.mgba.emulator

import android.app.Activity

/**
 * 同期中の起動の門番：同期（クラウド・NAS・フォルダのいずれか）が走っている間は
 * ゲームを始めず、同期中であることを知らせる（同期の実行と起動が重なると、
 * 起動側が同期の鍵待ちで止まり応答なしになるため。ユーザー指示 2026-12-28）。
 *
 * 判定は SyncProgress の状態と控えファイルだけで行い、鍵は一切待たない
 * （一覧・棚の主スレッドから呼ぶため。SyncProgress.anyRunning の説明参照）。
 * 一覧側は MainActivity.startEmulator、棚側は CartMenuActivity の結果を返す
 * 経路（finishWith 等）が、実際に起動へ進む前にここを通す。
 */
object SyncGate {

    /**
     * 同期中なら知らせを出して true を返す（呼び出し側は起動を進めないこと）。
     * 同期が走っていなければ何もせず false を返す。
     */
    fun blockIfSyncing(activity: Activity): Boolean {
        if (!SyncProgress.anyRunning()) return false
        PadDialog(activity)
            .setTitle(R.string.sync_gate_title)
            .setMessage(R.string.sync_gate_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        return true
    }
}
