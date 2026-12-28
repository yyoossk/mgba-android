package com.mgba.emulator

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.locks.ReentrantLock

/**
 * 同期どうしの直列化のための共有の鍵。鍵は2つに分かれている。
 *
 * [lock]（実行の鍵）：クラウド同期（CloudSync）・NAS 同期（NasSync）・
 * フォルダ同期（FolderSync）は、同じローカルファイル
 * （files/saves の .sav、files/states の .ss*、shared_prefs の game_*.xml）
 * を読み書きし、一時ファイル名（.mgbatmp）と上書き前の予備名（.beforesync）も
 * 同じものを使う。きっかけも同じ（起動時・ゲームを離れたとき）で、両方が
 * 別々の裏の糸で同時に走ると、同じファイルを奪い合って壊すおそれがある。
 * どちらの同期本体も、この鍵を取ってから走ることで、同時に走らないようにする。
 * この鍵はネットワーク待ちを含む実行全体を包むため、保持時間は同期1回分と
 * ネットワークの応答時間で決まる。取るのは裏の糸の同期操作だけに限る。
 * **主スレッドと起動経路（FolderSave.syncAtLaunch、SaveSync.syncIn、
 * RomStore.autoImportSave）は、この鍵を取ってはならない**（2026-12-28 の
 * 応答なしの原因：起動時の主スレッドが、クラウド同期が Drive の応答待ちで
 * 握り続けるこの鍵を待ち、5秒を超えた）。
 *
 * [localLock]（端末側の鍵）：端末側のファイル操作と、それに付随する同期の
 * 記録の更新だけを包む短い鍵。ネットワーク転送や同期先（Drive / SMB /
 * SAF の相手側）の読み書きの間は取らない。起動経路と終了経路
 * （FolderSave.writeBack、SaveSync.syncOut）はこちらだけを使い、同期の
 * 実行側も、端末側ファイルの読み取り（送信の写し作り）と受け取りの反映
 * （書き込み）の区間だけこの鍵を取る。したがって起動経路が待つのは、
 * 長くても端末側のファイル操作1件分だけになる。
 * 鍵を両方取る場合は、必ず [lock] → [localLock] の順に取る（逆順は作らない）。
 */
object SyncLock {
    val lock = ReentrantLock()

    /** 端末側のファイル操作と記録更新だけを包む鍵（ネットワーク待ちでは取らない） */
    val localLock = ReentrantLock()

    /** [localLock] を取って [block] を実行する */
    fun <T> withLocalLock(block: () -> T): T {
        localLock.lock()
        try {
            return block()
        } finally {
            localLock.unlock()
        }
    }

    /**
     * プロセスをまたぐ直列化（開発コアの別プロセス :devcore からも同期が
     * 走るため、プロセス内の鍵だけでは足りない）。
     * filesDir の鍵ファイルを OS のファイルロックで取る。同じプロセスの
     * 別の糸が既に取っている場合は OverlappingFileLockException になるが、
     * その場合はプロセス内の [lock] で直列化済みなのでそのまま実行する。
     * 鍵が取れなければ（他プロセスが実行中）終わるまで待つ。
     */
    fun <T> withCrossProcessLock(context: Context, block: () -> T): T {
        val lockFile = lockFile(context)
        var raf: RandomAccessFile? = null
        var fileLock: FileLock? = null
        try {
            raf = RandomAccessFile(lockFile, "rw")
            fileLock = try {
                raf.channel.lock()
            } catch (e: OverlappingFileLockException) {
                null // 自プロセスが保持中＝プロセス内の鍵で直列化済み
            }
            return block()
        } finally {
            runCatching { fileLock?.release() }
            runCatching { raf?.close() }
        }
    }

    /**
     * 鍵ファイルの置き場所（F-496）。
     * 利用者データが外部の共有フォルダー（mGBA フォルダー）にあるときは、
     * 鍵ファイルもそちらへ置く。通常版と開発版は filesDir が別々のため、
     * 従来の置き場所では両版の間でプロセス間の鍵が効かず、同じ共有ファイルや
     * 一時ファイル名（.mgbatmp）を奪い合っていた。共有側へ置くことで、
     * 両版の間でも直列化が効く。外部に作れないときは従来どおり filesDir。
     */
    private fun lockFile(context: Context): File {
        if (UserData.isExternal(context)) {
            val ext = File(UserData.externalRoot(), ".sync_process.lock")
            val usable = runCatching {
                UserData.externalRoot().mkdirs()
                RandomAccessFile(ext, "rw").close()
                true
            }.getOrDefault(false)
            if (usable) return ext
        }
        return File(context.filesDir, "sync_process.lock")
    }
}
