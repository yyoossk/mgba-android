package com.mgba.emulator

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * クイック設定タイル：最後に遊んだゲームを、そのまま起動する。
 *   表示名と起動先はホーム画面ウィジェット・ショートカットと同じ：
 *     名前は RomStore と同じ保存先（prefs "roms" の "played:<名前>" と "title:<名前>"）から読み、
 *     起動は GameShortcuts.intent をそのまま使う（押したあとの動きもショートカットと同一）。
 *   読むのは SharedPreferences だけで、ファイルの一覧取得などはしない
 *   （RomStore を作ると置き場所のフォルダ作成が走るため、タイルでは prefs を直接読む）。
 *   更新のきっかけは、タイルが見えるとき（onStartListening）と、
 *   ゲームが始まったとき（EmulatorActivity が markPlayed した直後の requestRefresh）。
 */
class LastGameTileService : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val name = mostRecentPlayed()
        val intent = if (name != null) {
            // ショートカット・ウィジェットと全く同じ起動 Intent
            GameShortcuts.intent(this, name)
        } else {
            // まだ遊んだゲームが無いときはライブラリを開く（ウィジェットの見出しと同じ行き先）
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        launch(intent)
    }

    /** パネルを閉じて Activity を開く（API 34 以降は PendingIntent 版が正規の形） */
    @Suppress("DEPRECATION")
    private fun launch(intent: Intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val name = mostRecentPlayed()
        if (name != null) {
            tile.label = displayTitle(name)
            tile.state = Tile.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = getString(R.string.app_name)
        } else {
            tile.label = getString(R.string.app_name)
            tile.state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = getString(R.string.qs_tile_no_game)
        }
        tile.updateTile()
    }

    /** RomStore の prefs（"roms"）を読む。遊んだ記録が無ければ null */
    private fun romPrefs() = getSharedPreferences("roms", Context.MODE_PRIVATE)

    /** 最後に遊んだゲームの ROM 名（"played:<名前>" の時刻が一番新しいもの） */
    private fun mostRecentPlayed(): String? {
        var best: String? = null
        var bestTime = 0L
        for ((key, value) in romPrefs().all) {
            if (!key.startsWith("played:")) continue
            val t = (value as? Long) ?: continue
            if (t > bestTime) {
                bestTime = t
                best = key.removePrefix("played:")
            }
        }
        return best
    }

    /** 画面に出す名前（RomStore.displayTitleNoExt と同じ：表示名があればそれ、無ければ拡張子を落としたファイル名） */
    private fun displayTitle(name: String): String {
        val t = runCatching { romPrefs().getString("title:$name", "") }.getOrNull() ?: ""
        return t.ifEmpty { name.substringBeforeLast('.') }
    }

    companion object {
        /** ゲームが始まったときに呼ぶ（タイルが張り付いていれば表示を読み直させる） */
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, LastGameTileService::class.java))
            }
        }
    }
}
