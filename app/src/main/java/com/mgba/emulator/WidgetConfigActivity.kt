package com.mgba.emulator

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.appcompat.app.AppCompatActivity

/**
 * ウィジェットを置くときに最初に出る設定画面（プラットフォーム標準の ACTION_APPWIDGET_CONFIGURE）。
 *   選べるのは表示モード（最近遊んだ順／お気に入り）で、全ウィジェット共通の1つの値を書き換える
 *   （設定 → 画面・UI の「ホーム画面ウィジェットの表示」と同じ保存先・同じ鍵を読む RecentGamesWidget.setMode）。
 *   契約どおり、最初に RESULT_CANCELED を返しておき、OK のときだけ RESULT_OK にする
 *   （途中でやめた配置は、置きかけのウィジェットを残さない）。
 *   配置直後は onUpdate が呼ばれないため、OK のときに refresh で初回の表示も作る。
 */
class WidgetConfigActivity : AppCompatActivity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED) // まずキャンセルを返しておく（プラットフォームの契約）
        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        setContentView(R.layout.widget_config)
        title = getString(R.string.widget_mode_title)
        val group = findViewById<RadioGroup>(R.id.widget_config_group)
        val recent = findViewById<RadioButton>(R.id.widget_config_recent)
        val favorites = findViewById<RadioButton>(R.id.widget_config_favorites)
        // 選択肢の文言は、設定の ListPreference と同じ配列を使う（二重に持たない）
        val entries = resources.getStringArray(R.array.widgetmode_entries)
        if (entries.isNotEmpty()) recent.text = entries[0]
        if (entries.size > 1) favorites.text = entries[1]
        group.check(
            if (RecentGamesWidget.mode(this) == RecentGamesWidget.MODE_FAVORITES) {
                R.id.widget_config_favorites
            } else {
                R.id.widget_config_recent
            },
        )
        findViewById<Button>(R.id.widget_config_ok).setOnClickListener {
            val mode = if (group.checkedRadioButtonId == R.id.widget_config_favorites) {
                RecentGamesWidget.MODE_FAVORITES
            } else {
                RecentGamesWidget.MODE_RECENT
            }
            RecentGamesWidget.setMode(this, mode)
            RecentGamesWidget.refresh(this) // 配置直後の初回表示（全ウィジェット共通モードなので refresh で足りる）
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
            finish()
        }
        findViewById<Button>(R.id.widget_config_cancel).setOnClickListener { finish() }
    }
}
