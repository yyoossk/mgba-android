package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * フレームタイマー（ポケモンの乱数調整用）。
 *
 * 目標フレームを入れると GBA のフレームレート（[FrameTimerMath.FPS] fps）で数え、
 * 0 になったら音と振動で知らせる。終わったあと実際に当たったフレームを入れると、
 * ズレ（フレーム数とミリ秒）を計算して補正として保存し、次回のカウントダウンに適用する。
 * FRLG 向けの 2 段階モード（1 段階目＝シード合わせ、2 段階目＝本命）もあり、
 * 段階ごとに目標と補正を別々に持つ。
 *
 * 時刻は単調時計（System.nanoTime）の締切方式で数える：開始時に締切を決め、
 * 表示のたびに「締切 − 現在時刻」から残りを求めるので、コールバックの遅延が積み上がらない。
 * ゲームのデータは一切使わない独立した道具画面で、どのゲームが動いていても使える。
 *
 * 入口は [start] のみ。ゲーム中メニューへの組み込みは「ポケモン」ハブ側が行う
 * （この画面自体はメニューに項目を持たない）。
 */
class PokeTimerActivity : AppCompatActivity() {

    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする（他の画面と同じ） */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    private var running = false
    private var stage = 0
    private var deadlineNanos = 0L
    private var lastPreCueFrame = Long.MAX_VALUE
    /** 最後に終わった段階と、そのときの目標（ズレ計算の基準）。未実行なら -1 */
    private var finishedStage = -1
    private var finishedNominalTarget = 0L

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private fun correction(stageIdx: Int): Long =
        runCatching { prefs.getLong(if (stageIdx == 0) KEY_CORR1 else KEY_CORR2, 0L) }.getOrDefault(0L)

    private fun signed(v: Long): String = if (v > 0) "+$v" else v.toString()
    private fun signedMs(ms: Double): String {
        val r = Math.round(ms)
        return if (r > 0) "+$r" else r.toString()
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        runCatching { tone?.release() }
        tone = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（他の画面と同じ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.poke_timer_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }

        val twoStageCheck = CheckBox(ctx).apply {
            setText(R.string.poke_timer_two_stage)
            isChecked = runCatching { prefs.getBoolean(KEY_TWO_STAGE, false) }.getOrDefault(false)
        }
        val preCueCheck = CheckBox(ctx).apply {
            setText(R.string.poke_timer_pre_cue)
            isChecked = runCatching { prefs.getBoolean(KEY_PRE_CUE, true) }.getOrDefault(true)
        }

        fun targetInput(key: String): EditText = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setHint(R.string.poke_timer_target_hint)
            val saved = runCatching { prefs.getLong(key, 0L) }.getOrDefault(0L)
            if (saved > 0L) setText(saved.toString())
        }
        val target1 = targetInput(KEY_TARGET1)
        val target2 = targetInput(KEY_TARGET2)

        val stage1Label = TextView(ctx).apply { setText(R.string.poke_timer_stage1) }
        val stage2Label = TextView(ctx).apply { setText(R.string.poke_timer_stage2) }

        val corrLabel1 = TextView(ctx)
        val corrLabel2 = TextView(ctx)
        fun refreshCorrection(label: TextView, stageIdx: Int) {
            val c = correction(stageIdx)
            label.text = getString(
                R.string.poke_timer_correction, signed(c), signedMs(FrameTimerMath.framesToMs(c.toDouble()))
            )
        }
        fun refreshCorrections() {
            refreshCorrection(corrLabel1, 0)
            refreshCorrection(corrLabel2, 1)
        }

        fun clearButton(stageIdx: Int) = Button(ctx).apply {
            setText(R.string.poke_timer_clear_correction)
            setOnClickListener {
                prefs.edit().putLong(if (stageIdx == 0) KEY_CORR1 else KEY_CORR2, 0L).apply()
                refreshCorrections()
                Toast.makeText(ctx, R.string.poke_timer_correction_cleared, Toast.LENGTH_SHORT).show()
            }
        }
        val clearBtn1 = clearButton(0)
        val clearBtn2 = clearButton(1)

        val remainingView = TextView(ctx).apply {
            textSize = 34f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(8), 0, dp(4))
            text = getString(R.string.poke_timer_remaining, 0L, "0.000")
        }
        val stageView = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 15f
        }
        val startStopButton = Button(ctx).apply { setText(R.string.poke_timer_start) }

        val actualLabel = TextView(ctx).apply {
            setText(R.string.poke_timer_actual)
            setPadding(0, dp(10), 0, 0)
        }
        val actualInput = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setHint(R.string.poke_timer_actual_hint)
        }
        val recordButton = Button(ctx).apply { setText(R.string.poke_timer_record) }
        val resultView = TextView(ctx).apply { setPadding(0, dp(4), 0, dp(8)) }

        fun refreshStage2Visibility() {
            val vis = if (twoStageCheck.isChecked) View.VISIBLE else View.GONE
            stage2Label.visibility = vis
            target2.visibility = vis
            corrLabel2.visibility = vis
            clearBtn2.visibility = vis
        }
        twoStageCheck.setOnCheckedChangeListener { _, _ -> refreshStage2Visibility() }

        // ---- カウントダウン本体（締切方式） ----
        fun beep(final: Boolean) {
            val tg = tone ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()?.also { tone = it } ?: return
            runCatching {
                if (final) tg.startTone(ToneGenerator.TONE_PROP_ACK, 450)
                else tg.startTone(ToneGenerator.TONE_PROP_BEEP, 70)
            }
        }
        fun vibrateFinal() {
            val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
            }
            val vib = v?.takeIf { it.hasVibrator() } ?: return
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createOneShot(350, VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") vib.vibrate(350)
            }
        }

        lateinit var tick: Runnable
        lateinit var finishStage: () -> Unit
        tick = Runnable {
            if (!running) return@Runnable
            val now = System.nanoTime()
            val remaining = FrameTimerMath.remainingFrames(deadlineNanos, now)
            remainingView.text = getString(
                R.string.poke_timer_remaining, remaining,
                String.format(Locale.US, "%.3f", FrameTimerMath.remainingSeconds(deadlineNanos, now))
            )
            if (preCueCheck.isChecked && FrameTimerMath.isPreCueFrame(remaining) && remaining < lastPreCueFrame) {
                lastPreCueFrame = remaining
                beep(final = false)
            }
            if (FrameTimerMath.isFinished(deadlineNanos, now)) {
                finishStage()
            } else {
                handler.postDelayed(tick, TICK_MS)
            }
        }

        fun startStage(stageIdx: Int, fromNanos: Long, nominal1: Long, nominal2: Long) {
            stage = stageIdx
            val nominal = if (stageIdx == 0) nominal1 else nominal2
            val effective = FrameTimerMath.effectiveTargetFrames(nominal, correction(stageIdx))
            deadlineNanos = FrameTimerMath.deadlineNanos(fromNanos, effective)
            lastPreCueFrame = Long.MAX_VALUE
            stageView.text = if (FrameTimerMath.stageCount(twoStageCheck.isChecked) > 1) {
                getString(R.string.poke_timer_stage_running, stageIdx + 1) + "  " +
                    getString(R.string.poke_timer_effective, effective)
            } else {
                getString(R.string.poke_timer_effective, effective)
            }
            handler.removeCallbacks(tick)
            handler.post(tick)
        }

        finishStage = {
            val doneStage = stage
            val nominal = if (doneStage == 0) {
                target1.text.toString().toLongOrNull() ?: 0L
            } else {
                target2.text.toString().toLongOrNull() ?: 0L
            }
            beep(final = true)
            vibrateFinal()
            val next = FrameTimerMath.nextStageIndex(doneStage, twoStageCheck.isChecked)
            if (next != null) {
                // 次の段階は前の段階の締切から数える（ここで now を取り直すと、その間の遅れが毎回積み上がる）
                val n1 = target1.text.toString().toLongOrNull() ?: 0L
                val n2 = target2.text.toString().toLongOrNull() ?: 0L
                startStage(next, deadlineNanos, n1, n2)
            } else {
                running = false
                finishedStage = doneStage
                finishedNominalTarget = nominal
                startStopButton.setText(R.string.poke_timer_start)
                remainingView.text = getString(R.string.poke_timer_remaining, 0L, "0.000")
                stageView.text = getString(R.string.poke_timer_done)
            }
        }

        fun stopRun() {
            running = false
            handler.removeCallbacks(tick)
            startStopButton.setText(R.string.poke_timer_start)
            stageView.text = ""
        }

        startStopButton.setOnClickListener {
            if (running) {
                stopRun()
                return@setOnClickListener
            }
            val n1 = target1.text.toString().toLongOrNull()
            if (n1 == null || n1 <= 0L) {
                target1.error = getString(R.string.poke_timer_need_target)
                return@setOnClickListener
            }
            val n2 = target2.text.toString().toLongOrNull() ?: 0L
            if (twoStageCheck.isChecked && n2 <= 0L) {
                target2.error = getString(R.string.poke_timer_need_target)
                return@setOnClickListener
            }
            prefs.edit()
                .putLong(KEY_TARGET1, n1)
                .putLong(KEY_TARGET2, n2)
                .putBoolean(KEY_TWO_STAGE, twoStageCheck.isChecked)
                .putBoolean(KEY_PRE_CUE, preCueCheck.isChecked)
                .apply()
            finishedStage = -1
            resultView.text = ""
            running = true
            startStopButton.setText(R.string.poke_timer_stop)
            startStage(0, System.nanoTime(), n1, n2)
        }

        recordButton.setOnClickListener {
            val actual = actualInput.text.toString().toLongOrNull()
            if (actual == null) {
                actualInput.error = getString(R.string.poke_timer_need_actual)
                return@setOnClickListener
            }
            // 基準の段階：直前に終わった段階。まだ何も終わっていなければ、単段は段階 1、2 段階は本命（段階 2）の目標を使う
            val stageIdx: Int
            val nominal: Long
            if (finishedStage >= 0) {
                stageIdx = finishedStage
                nominal = finishedNominalTarget
            } else if (twoStageCheck.isChecked) {
                stageIdx = 1
                nominal = target2.text.toString().toLongOrNull() ?: 0L
            } else {
                stageIdx = 0
                nominal = target1.text.toString().toLongOrNull() ?: 0L
            }
            if (nominal <= 0L) {
                Toast.makeText(ctx, R.string.poke_timer_need_target, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val offset = FrameTimerMath.offsetFrames(nominal, actual)
            prefs.edit().putLong(if (stageIdx == 0) KEY_CORR1 else KEY_CORR2, offset).apply()
            refreshCorrections()
            resultView.text = getString(
                R.string.poke_timer_offset_result, signed(offset),
                signedMs(FrameTimerMath.offsetMs(nominal, actual))
            )
        }

        root.addView(twoStageCheck)
        root.addView(stage1Label)
        root.addView(target1)
        root.addView(corrLabel1)
        root.addView(clearBtn1)
        root.addView(stage2Label)
        root.addView(target2)
        root.addView(corrLabel2)
        root.addView(clearBtn2)
        root.addView(preCueCheck)
        root.addView(remainingView)
        root.addView(stageView)
        root.addView(startStopButton)
        root.addView(actualLabel)
        root.addView(actualInput)
        root.addView(recordButton)
        root.addView(resultView)
        refreshCorrections()
        refreshStage2Visibility()

        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    companion object {
        private const val PREFS = "poke_frame_timer"
        private const val KEY_TARGET1 = "target1"
        private const val KEY_TARGET2 = "target2"
        private const val KEY_CORR1 = "corr1"
        private const val KEY_CORR2 = "corr2"
        private const val KEY_TWO_STAGE = "two_stage"
        private const val KEY_PRE_CUE = "pre_cue"
        private const val TICK_MS = 16L

        /** フレームタイマー画面を開く（「ポケモン」ハブからの入口） */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeTimerActivity::class.java))
        }
    }
}
