package com.mgba.emulator

import android.content.Context
import java.io.File

/**
 * SharedPreferences の保存ファイル（shared_prefs/<名前>.xml）を直接読んで、
 * その時点の最新の中身を型付きの値（Boolean / Int / Long / Float / String /
 * Set<String>）の表で返す。
 *
 * SharedPreferences はプロセスごとに読み込んで保持するため、別のプロセスが
 * 書き換えた値は、このプロセスの保持した古い写しのままになる
 * （MODE_MULTI_PROCESS は今の Android では確実には効かない）。
 * 棚（:cart3d プロセス）のように、前面にいる間ずっと生き続けるプロセスが、
 * 本体プロセスで変わった値を読むときは、ファイルから読み直す必要がある。
 * CartMenuActivity.freshGlobalString（prefs_v2 の文字列だけが対象）を、
 * 保存先と値の型を問わない形に広げたもの。
 *
 * ファイルが無い・読めないときは null を返すので、呼び出し側は通常の
 * SharedPreferences の読み取りへ倒すこと。null でないのにキーが無い場合は
 * 「そのキーは今は保存されていない」が正しい答えであり、古い写しへ
 * 倒してはいけない（別のプロセスが消した値を蘇らせてしまう）。
 */
object FreshPrefs {

    fun snapshot(context: Context, name: String): Map<String, Any?>? = runCatching {
        val f = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
        if (!f.exists()) return@runCatching null
        val out = HashMap<String, Any?>()
        val parser = android.util.Xml.newPullParser()
        f.inputStream().use { input ->
            parser.setInput(input, "utf-8")
            var event = parser.eventType
            var setKey: String? = null
            val setValues = HashSet<String>()
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                when (event) {
                    org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name) {
                        "set" -> {
                            setKey = parser.getAttributeValue(null, "name")
                            setValues.clear()
                        }
                        "string" -> {
                            val key = parser.getAttributeValue(null, "name")
                            val value = parser.nextText()
                            if (setKey != null) setValues += value
                            else if (key != null) out[key] = value
                        }
                        "boolean" -> parser.getAttributeValue(null, "name")?.let {
                            out[it] = parser.getAttributeValue(null, "value") == "true"
                        }
                        "int" -> parser.getAttributeValue(null, "name")?.let {
                            out[it] = parser.getAttributeValue(null, "value")?.toIntOrNull() ?: 0
                        }
                        "long" -> parser.getAttributeValue(null, "name")?.let {
                            out[it] = parser.getAttributeValue(null, "value")?.toLongOrNull() ?: 0L
                        }
                        "float" -> parser.getAttributeValue(null, "name")?.let {
                            out[it] = parser.getAttributeValue(null, "value")?.toFloatOrNull() ?: 0f
                        }
                    }
                    org.xmlpull.v1.XmlPullParser.END_TAG -> {
                        if (parser.name == "set" && setKey != null) {
                            out[setKey] = HashSet(setValues)
                            setKey = null
                        }
                    }
                }
                event = parser.next()
            }
        }
        out
    }.getOrNull()
}
