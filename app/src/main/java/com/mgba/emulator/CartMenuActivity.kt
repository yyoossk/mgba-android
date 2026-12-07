package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import org.godotengine.godot.Godot
import org.godotengine.godot.GodotHost
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 3D カートリッジメニュー（Godot で作った棚）を出す画面。
 *
 *   Godot は 1 つのプロセスに 1 つしか動かせず、終わるときにプロセスごと終わることがあるので、
 *   この画面だけ別のプロセス（:cart3d）で動かす。一覧のアプリ本体とは結果（Intent）でやり取りする。
 *     渡すもの：ゲームの一覧（JSON のファイル。名前・機種・色・ラベルの画像・ROM のファイル名）
 *     返すもの：遊ぶ（play）・長押しのメニュー（menu）・歯車（settings）・戻る（back）
 *   Godot の画面を使えるのは arm64-v8a の端末だけ（ほかの端末はアプリが大きくならないように Godot を入れていない）。
 */
class CartMenuActivity : AppCompatActivity(), CartMenuListener, GodotHost {
    private var fragment: CartMenuFragment? = null
    private var done = false
    private var pool: SoundPool? = null
    private var launchSound = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = FrameLayout(this).apply { id = R.id.cart3d_container }
        setContentView(box)
        pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        ).build().also { launchSound = it.load(CartSound.file(this, 1).path, 1) }

        val f = (supportFragmentManager.findFragmentById(R.id.cart3d_container) as? CartMenuFragment)
            ?: CartMenuFragment().also {
                supportFragmentManager.beginTransaction().replace(R.id.cart3d_container, it).commitNowAllowingStateLoss()
            }
        f.listener = this
        f.setGames(readGames())
        fragment = f
    }

    private var games: List<CartMenuGame> = emptyList()

    private fun readGames(): List<CartMenuGame> {
        val path = intent.getStringExtra(EXTRA_GAMES) ?: return emptyList()
        games = runCatching {
            val arr = JSONArray(File(path).readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                CartMenuGame(o.getString("name"), o.getString("platform"), o.getString("color_id"),
                    o.optString("label_path").ifEmpty { null }, o.getString("id"))
            }
        }.getOrDefault(emptyList())
        return games
    }

    private fun finishWith(action: String, game: CartMenuGame? = null, delayMs: Long = 0) {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, action)
        if (game != null) data.putExtra(RESULT_ROM, game.id)
        setResult(Activity.RESULT_OK, data)
        if (delayMs > 0) Handler(Looper.getMainLooper()).postDelayed({ finish() }, delayMs) else finish()
    }

    // ---- 棚から ----
    override fun onCartChosen(game: CartMenuGame) {
        runOnUiThread {
            // 差し込んだ「ガチャン」と振動（今までのカートリッジ表示と同じ）
            val on = runCatching { Settings.System.getInt(contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0 }.getOrDefault(true)
            if (on && GameConfig.globalPrefs(this).getBoolean("cartSound", true)) pool?.play(launchSound, 0.8f, 0.8f, 1, 0, 1f)
            window.decorView.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
            finishWith(ACTION_PLAY, game, 300)
        }
    }

    override fun onCartLongPressed(game: CartMenuGame) {
        runOnUiThread {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            finishWith(ACTION_MENU, game)
        }
    }

    override fun onFilterChanged(filterId: String) {
        runOnUiThread { window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    override fun onSettingsRequested() {
        runOnUiThread { finishWith(ACTION_SETTINGS) }
    }

    // ---- Godot から（GodotFragment がこの画面に知らせる） ----
    override fun getActivity(): Activity = this
    override fun getGodot(): Godot? = fragment?.godot

    /** Godot が終わろうとした（戻るボタンなど）：一覧に戻る */
    override fun onGodotForceQuit(instance: Godot) {
        runOnUiThread { finishWith(ACTION_BACK) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finishWith(ACTION_BACK)
    }

    override fun onDestroy() {
        pool?.release(); pool = null
        super.onDestroy()
        // Godot は 1 つのプロセスで 1 回しか動かせないので、閉じたらこのプロセスを終える（アプリ本体は別のプロセス）
        if (isFinishing) Handler(Looper.getMainLooper()).post { Process.killProcess(Process.myPid()) }
    }

    companion object {
        const val EXTRA_GAMES = "games"
        const val RESULT_ACTION = "action"
        const val RESULT_ROM = "rom"
        const val ACTION_PLAY = "play"
        const val ACTION_MENU = "menu"
        const val ACTION_SETTINGS = "settings"
        const val ACTION_BACK = "back"

        /** この端末で Godot の画面を使えるか（Godot は arm64-v8a だけ入れている） */
        fun supported(): Boolean = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"

        /** 一覧を JSON のファイルにして、画面を開く Intent を作る */
        fun intent(context: Context, store: RomStore, lib: android.content.SharedPreferences, roms: List<RomStore.RomEntry>): Intent {
            val arr = JSONArray()
            for (e in roms) {
                val platform = when (Library.platformOf(e)) { 0 -> "GBA"; 1 -> "GBC"; else -> "GB" }
                // ラベル：本物のラベル → ボックスアート → 画面写真（無ければ名前のラベル）
                val label = listOf(BoxArt.labelFile(store, e.name), BoxArt.file(store, e.name), store.thumbFile(e.name)).firstOrNull { it.exists() }
                arr.put(JSONObject()
                    .put("name", e.nameWithoutExtension)
                    .put("platform", platform)
                    .put("color_id", CartColors.colorFor(lib, e).id)
                    .put("label_path", label?.absolutePath ?: "")
                    .put("id", e.name))
            }
            val f = File(context.cacheDir, "cart3d_games.json")
            f.writeText(arr.toString())
            return Intent(context, CartMenuActivity::class.java).putExtra(EXTRA_GAMES, f.absolutePath)
        }
    }
}
