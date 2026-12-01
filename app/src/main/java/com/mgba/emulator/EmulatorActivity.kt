package com.mgba.emulator

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

/** ゲームを遊ぶ画面 */
class EmulatorActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var store: RomStore
    private lateinit var rom: File
    private lateinit var surface: SurfaceView
    private lateinit var pad: GamepadView
    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    private var loaded = false
    private var menuOpen = false
    private var fastForward = false
    private var touchKeys = 0
    private var hwKeys = 0
    private var axisKeys = 0
    private var videoW = 240
    private var videoH = 160
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        store = RomStore(this)
        rom = File(intent.getStringExtra(EXTRA_ROM) ?: run { finish(); return })

        val root = FrameLayout(this)
        root.setBackgroundColor(0xFF000000.toInt())
        surface = SurfaceView(this)
        surface.holder.addCallback(this)
        pad = GamepadView(this)
        root.addView(surface, FrameLayout.LayoutParams(1, 1))
        root.addView(pad, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> relayout() }

        pad.onKeysChanged = { touchKeys = it; pushKeys() }
        pad.onFastForward = { down -> if (down) toggleFastForward() }
        pad.onMenu = { showMenu() }
        applyPadSettings()

        val patch = store.patchFor(rom)
        val bios = if (prefs.getBoolean("useBios", true) && store.hasBios()) store.biosFile().absolutePath else null
        loaded = NativeLib.loadGame(rom.absolutePath, store.saveFile(rom).absolutePath, bios, patch?.absolutePath)
        if (!loaded) {
            Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        store.markPlayed(rom)
        NativeLib.setAudioEnabled(prefs.getBoolean("audio", true))
        NativeLib.setFilterMode(prefs.getInt("filter", 1))
        NativeLib.setPowerSave(prefs.getBoolean("powerSave", false))
        pad.isGba = NativeLib.getPlatform() == 0
        updateVideoSize()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = showMenu()
        })
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (loaded && !menuOpen) NativeLib.setPaused(false)
        handler.post(sizeWatcher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(sizeWatcher)
        pad.releaseAll()
        if (loaded) NativeLib.setPaused(true)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (loaded && isFinishing) {
            NativeLib.setSurface(null)
            NativeLib.unloadGame() // ここで電池セーブが書き出される
            loaded = false
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ---------- 画面 ----------

    override fun surfaceCreated(holder: SurfaceHolder) = NativeLib.setSurface(holder.surface)
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = NativeLib.setSurface(holder.surface)
    override fun surfaceDestroyed(holder: SurfaceHolder) = NativeLib.setSurface(null)

    /** スーパーゲームボーイの枠などで画面サイズが変わったら並べ直す */
    private val sizeWatcher = object : Runnable {
        override fun run() {
            if (loaded) updateVideoSize()
            handler.postDelayed(this, 500)
        }
    }

    private fun updateVideoSize() {
        val w = NativeLib.getVideoWidth()
        val h = NativeLib.getVideoHeight()
        if (w > 0 && h > 0 && (w != videoW || h != videoH)) {
            videoW = w
            videoH = h
            relayout()
        } else if (surface.layoutParams.width <= 1) {
            relayout()
        }
    }

    private fun relayout() {
        val root = surface.parent as? View ?: return
        val aw = root.width
        val ah = root.height
        if (aw == 0 || ah == 0) return
        val portrait = ah > aw
        val integer = prefs.getBoolean("integerScale", false)
        var scale = if (portrait) aw.toFloat() / videoW else min(aw.toFloat() / videoW, ah.toFloat() / videoH)
        if (portrait) scale = min(scale, ah * 0.55f / videoH)
        if (integer && scale >= 1f) scale = kotlin.math.floor(scale)
        val sw = (videoW * scale).toInt()
        val sh = (videoH * scale).toInt()
        val left = (aw - sw) / 2
        val top = if (portrait) 0 else (ah - sh) / 2
        val lp = surface.layoutParams as FrameLayout.LayoutParams
        if (lp.width != sw || lp.height != sh || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = sw
            lp.height = sh
            lp.leftMargin = left
            lp.topMargin = top
            surface.layoutParams = lp
        }
        pad.screenRect = RectF(left.toFloat(), top.toFloat(), (left + sw).toFloat(), (top + sh).toFloat())
    }

    private fun applyPadSettings() {
        pad.visibility = if (prefs.getBoolean("showPad", true)) View.VISIBLE else View.INVISIBLE
        pad.opacity = prefs.getInt("padOpacity", 140)
    }

    // ---------- 入力 ----------

    private fun pushKeys() = NativeLib.setKeys(touchKeys or hwKeys or axisKeys)

    private fun mapKey(code: Int): Int = when (code) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_ENTER -> NativeLib.KEY_A
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_Z -> NativeLib.KEY_B
        KeyEvent.KEYCODE_BUTTON_X -> NativeLib.KEY_B
        KeyEvent.KEYCODE_BUTTON_Y -> NativeLib.KEY_A
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_A -> NativeLib.KEY_L
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_S -> NativeLib.KEY_R
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_SPACE -> NativeLib.KEY_START
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_DEL -> NativeLib.KEY_SELECT
        KeyEvent.KEYCODE_DPAD_UP -> NativeLib.KEY_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> NativeLib.KEY_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> NativeLib.KEY_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> NativeLib.KEY_RIGHT
        else -> 0
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (menuOpen) return super.dispatchKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE || event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_UP) showMenu()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_R2 || event.keyCode == KeyEvent.KEYCODE_TAB) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggleFastForward()
            return true
        }
        val k = mapKey(event.keyCode)
        if (k == 0) return super.dispatchKeyEvent(event)
        hwKeys = if (event.action == KeyEvent.ACTION_DOWN) hwKeys or k else hwKeys and k.inv()
        pushKeys()
        return true
    }

    /** ゲームパッドのスティック・ハットスイッチ */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) {
            val x = event.getAxisValue(MotionEvent.AXIS_X) + event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val y = event.getAxisValue(MotionEvent.AXIS_Y) + event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            var k = 0
            if (x < -0.5f) k = k or NativeLib.KEY_LEFT
            if (x > 0.5f) k = k or NativeLib.KEY_RIGHT
            if (y < -0.5f) k = k or NativeLib.KEY_UP
            if (y > 0.5f) k = k or NativeLib.KEY_DOWN
            if (k != axisKeys) {
                axisKeys = k
                pushKeys()
            }
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun toggleFastForward() {
        fastForward = !fastForward
        NativeLib.setFastForward(if (fastForward) prefs.getInt("ffSpeed", 3) else 0)
        Toast.makeText(this, if (fastForward) getString(R.string.ff_on, prefs.getInt("ffSpeed", 3)) else getString(R.string.ff_off), Toast.LENGTH_SHORT).show()
    }

    // ---------- メニュー ----------

    private var activeDialog: AlertDialog? = null

    /** ダイアログを出す。最後に出したダイアログが閉じたらゲームを再開する */
    private fun showDialog(builder: AlertDialog.Builder): AlertDialog {
        val d = builder.create()
        activeDialog = d
        d.setOnDismissListener {
            if (activeDialog === d) {
                activeDialog = null
                closeMenu()
            }
        }
        d.show()
        return d
    }

    private fun showMenu() {
        if (menuOpen) return
        menuOpen = true
        pad.releaseAll()
        NativeLib.setPaused(true)
        val items = arrayOf(
            getString(R.string.menu_save_state),
            getString(R.string.menu_load_state),
            getString(if (fastForward) R.string.menu_ff_stop else R.string.menu_ff_start),
            getString(R.string.menu_settings),
            getString(R.string.menu_reset),
            getString(R.string.menu_quit),
        )
        showDialog(AlertDialog.Builder(this)
            .setTitle(NativeLib.getGameTitle().trim().ifEmpty { rom.nameWithoutExtension })
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showStateSlots(save = true)
                    1 -> showStateSlots(save = false)
                    2 -> toggleFastForward()
                    3 -> showSettings()
                    4 -> NativeLib.reset()
                    5 -> finish()
                }
            })
    }

    private fun closeMenu() {
        menuOpen = false
        if (isFinishing) return
        hideSystemBars()
        if (loaded) NativeLib.setPaused(false)
    }

    private fun showStateSlots(save: Boolean) {
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        val d = resources.displayMetrics.density
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), 0)
        }
        lateinit var dialog: AlertDialog
        for (slot in 1..SLOTS) {
            val file = store.stateFile(rom, slot)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                isClickable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
            }
            val thumb = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((96 * d).toInt(), (64 * d).toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(0xFF222222.toInt())
                val t = store.stateThumb(rom, slot)
                if (file.exists() && t.exists()) setImageBitmap(BitmapFactory.decodeFile(t.absolutePath))
            }
            val label = TextView(this).apply {
                setPadding((12 * d).toInt(), 0, 0, 0)
                textSize = 16f
                text = getString(R.string.slot_label, slot) + "\n" +
                    if (file.exists()) fmt.format(Date(file.lastModified())) else getString(R.string.slot_empty)
            }
            row.addView(thumb)
            row.addView(label)
            row.setOnClickListener {
                if (save) {
                    val ok = NativeLib.saveState(file.absolutePath)
                    if (ok) NativeLib.getScreenshot()?.let { store.writeThumb(rom, slot, it, NativeLib.getVideoWidth(), NativeLib.getVideoHeight()) }
                    Toast.makeText(this, if (ok) getString(R.string.state_saved, slot) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
                } else {
                    if (!file.exists()) {
                        Toast.makeText(this, R.string.slot_empty, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val ok = NativeLib.loadState(file.absolutePath)
                    Toast.makeText(this, if (ok) getString(R.string.state_loaded, slot) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
            }
            list.addView(row)
        }
        dialog = showDialog(AlertDialog.Builder(this)
            .setTitle(if (save) R.string.menu_save_state else R.string.menu_load_state)
            .setView(android.widget.ScrollView(this).apply { addView(list) })
            .setNegativeButton(android.R.string.cancel, null))
    }

    private fun showSettings() {
        val labels = arrayOf(
            getString(R.string.set_audio),
            getString(R.string.set_show_pad),
            getString(R.string.set_integer_scale),
            getString(R.string.set_power_save),
        )
        val keys = arrayOf("audio", "showPad", "integerScale", "powerSave")
        val defaults = booleanArrayOf(true, true, false, false)
        val checked = BooleanArray(keys.size) { prefs.getBoolean(keys[it], defaults[it]) }
        showDialog(AlertDialog.Builder(this)
            .setTitle(R.string.menu_settings)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val e = prefs.edit()
                keys.forEachIndexed { i, k -> e.putBoolean(k, checked[i]) }
                e.apply()
                NativeLib.setAudioEnabled(checked[0])
                NativeLib.setPowerSave(checked[3])
                applyPadSettings()
                relayout()
            }
            .setNeutralButton(R.string.set_more) { _, _ -> showMoreSettings() })
    }

    private fun showMoreSettings() {
        val speeds = arrayOf(2, 3, 4, 6, 8)
        val opac = arrayOf(60, 100, 140, 200)
        val filters = resources.getStringArray(R.array.filter_names)
        val items = arrayOf(
            getString(R.string.set_ff_speed, prefs.getInt("ffSpeed", 3)),
            getString(R.string.set_pad_opacity, prefs.getInt("padOpacity", 140) * 100 / 255),
            getString(R.string.set_filter, filters[prefs.getInt("filter", 1).coerceIn(0, 2)]),
        )
        showDialog(AlertDialog.Builder(this)
            .setTitle(R.string.set_more)
            .setItems(items) { _, which ->
                if (which == 0) {
                    val cur = speeds.indexOf(prefs.getInt("ffSpeed", 3)).coerceAtLeast(0)
                    val next = speeds[(cur + 1) % speeds.size]
                    prefs.edit().putInt("ffSpeed", next).apply()
                    if (fastForward) NativeLib.setFastForward(next)
                    Toast.makeText(this, getString(R.string.set_ff_speed, next), Toast.LENGTH_SHORT).show()
                } else if (which == 2) {
                    val next = (prefs.getInt("filter", 1) + 1) % 3
                    prefs.edit().putInt("filter", next).apply()
                    NativeLib.setFilterMode(next)
                    Toast.makeText(this, getString(R.string.set_filter, filters[next]), Toast.LENGTH_SHORT).show()
                } else {
                    val cur = opac.indexOf(prefs.getInt("padOpacity", 140)).coerceAtLeast(0)
                    val next = opac[(cur + 1) % opac.size]
                    prefs.edit().putInt("padOpacity", next).apply()
                    applyPadSettings()
                    Toast.makeText(this, getString(R.string.set_pad_opacity, next * 100 / 255), Toast.LENGTH_SHORT).show()
                }
            })
    }

    companion object {
        const val EXTRA_ROM = "rom"
        const val SLOTS = 6
    }
}
