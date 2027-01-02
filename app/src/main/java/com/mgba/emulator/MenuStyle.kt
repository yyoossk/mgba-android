package com.mgba.emulator

import android.app.Activity

/**
 * メニューの見た目（シンプル・3D カートリッジ・ボックスアート）の切り替え（v1.16.7）。
 * 設定の一番上の「メニューの見た目」と同じ選択肢を、どのメニューからも同じ 1 つの項目・同じ画面で出す。
 */
object MenuStyle {
    /** 選べる見た目（3D を使えない端末では 3D を出さない）：値 to 名前 */
    fun choices(activity: Activity): List<Pair<String, String>> {
        val names = activity.resources.getStringArray(R.array.librarystyle_entries)
        val values = activity.resources.getStringArray(R.array.librarystyle_values)
        return values.indices.map { values[it] to names[it] }.filter { it.first != "cart" || CartMenuActivity.supported() }
    }

    fun current(activity: Activity): String = runCatching { GameConfig.globalPrefs(activity).getString("libraryStyle", "list") }.getOrNull() ?: "list"

    /** 選ぶ画面を出す。選んだら保存して onChosen（今と同じものを選んだときは何もしない） */
    fun choose(activity: Activity, onChosen: (String) -> Unit) {
        val list = choices(activity)
        val cur = list.indexOfFirst { it.first == current(activity) }
        PadDialog(activity)
            .setTitle(R.string.pg_libraryStyle_title)
            .setSingleChoiceItems(list.map { it.second }.toTypedArray(), cur) { d, which ->
                d.dismiss()
                val v = list[which].first
                if (v != current(activity)) {
                    GameConfig.globalPrefs(activity).edit().putString("libraryStyle", v).apply()
                    onChosen(v)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
