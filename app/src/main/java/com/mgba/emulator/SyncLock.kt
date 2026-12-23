package com.mgba.emulator

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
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
