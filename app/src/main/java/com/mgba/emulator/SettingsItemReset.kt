package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.TwoStatePreference

/**
 * 設定を項目ごとに初期値へ戻す（項目16）。
 *   戻し方は「全てリセット」（SettingsReset.resetAll）と全く同じで、その項目の保存値を消すだけ。
 *   このアプリでは、値が保存されていない項目は、読む側がすべて初回起動と同じ初期値で読む
 *   （XML の defaultValue と読み側の初期値が一致している）ため、消すこと自体が「初期値に戻す」になる。
 *   初期値の一覧表を別に持つことはしない（ずれる元になるため）。
 *   対象は、フラグメントの保存先に値を持つ項目だけ：
 *     - persistent="false" の項目（同期の設定など、値が別の場所にあるもの）は、ここでは戻せない
 *     - 押すと何かをするだけの行（Preference）・分類の行は、戻す値が無いので対象外
 *     - 全てリセットでも残すもの（RetroAchievements のログイン・言語）は、ここでも対象外
 */
object SettingsItemReset {

    /** その項目が「項目ごとに初期値へ戻す」の対象か */
    fun isResettable(pref: Preference): Boolean {
        val key = pref.key ?: return false
        if (!pref.isPersistent) return false
        if (SettingsReset.isKept(key)) return false
        return pref is TwoStatePreference || pref is ListPreference ||
            pref is EditTextPreference || pref is MultiSelectListPreference ||
            pref is SeekBarPreference
    }

    /** その項目の保存値を消す（初回起動と同じ「未保存」の状態に戻る） */
    fun reset(prefs: SharedPreferences, key: String) {
        prefs.edit().remove(key).commit()
    }

    /**
     * 初期値の確認用：設定 XML を仮の保存先で読み込み、その項目の初期値を返す（実の保存先には触らない）。
     * 初期値は XML の defaultValue から来る（初回起動で画面が作る値と同源）。
     */
    fun defaultValue(context: Context, xmlRes: Int, key: String): Any? {
        val probe = "mgba_reset_probe"
        val pm = PreferenceManager(context)
        pm.setSharedPreferencesName(probe)
        pm.setSharedPreferencesMode(Context.MODE_PRIVATE)
        val root = pm.inflateFromResource(context, xmlRes, null) ?: return null
        val found = find(root, key)
        val v: Any? = when (found) {
            is TwoStatePreference -> found.isChecked
            is ListPreference -> found.value
            is EditTextPreference -> found.text
            is MultiSelectListPreference -> found.values
            is SeekBarPreference -> found.value
            else -> null
        }
        runCatching { context.getSharedPreferences(probe, Context.MODE_PRIVATE).edit().clear().commit() }
        return v
    }

    private fun find(group: PreferenceGroup, key: String): Preference? {
        for (i in 0 until group.preferenceCount) {
            val p = group.getPreference(i)
            if (p.key == key) return p
            if (p is PreferenceGroup) find(p, key)?.let { return it }
        }
        return null
    }
}
