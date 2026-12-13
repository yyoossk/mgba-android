package com.mgba.emulator

import android.app.Activity
import android.content.SharedPreferences
import android.text.InputType
import android.widget.EditText
import android.widget.Toast

/**
 * コレクション（利用者が作る分類）の画面まわり。
 * 保存は Library（「library」の SharedPreferences、お気に入りと同じ場所・同じ ROM 名の鍵）。
 * 一覧の画面（MainActivity）とカートリッジ側の個別メニュー（GameMenuActivity）が共用する。
 * 所属の変更はどちらの画面からでも同じ保存に書くので、もう一方の画面にもそのまま出る
 */
object CollectionsUi {

    /**
     * 個別メニューから：このゲームが入るコレクションをチェックで選ぶ。
     * OK を押したときに、チェックの状態と保存が食い違うものだけ書き換え、変わったら onChanged を呼ぶ
     */
    fun showMembership(activity: Activity, lib: SharedPreferences, romName: String, onChanged: () -> Unit) {
        val cols = Library.collections(lib)
        if (cols.isEmpty()) {
            PadDialog(activity)
                .setTitle(R.string.collections_title)
                .setMessage(R.string.collection_empty)
                .setPositiveButton(R.string.collection_new) { _, _ -> create(activity, lib) { onChanged() } }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        val now = Library.collectionsOf(lib, romName)
        val checked = BooleanArray(cols.size) { cols[it].id in now }
        PadDialog(activity)
            .setTitle(R.string.collections_title)
            .setMultiChoiceItems(cols.map { it.name }.toTypedArray(), checked) { _, which, on -> checked[which] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                var changed = false
                for (i in cols.indices) {
                    if ((cols[i].id in now) != checked[i]) {
                        Library.setCollectionMember(lib, cols[i].id, romName, checked[i])
                        changed = true
                    }
                }
                if (changed) onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 一覧の絞り込みを選ぶ：絞り込まない／コレクション／新しいコレクション／管理。
     * 選んでいるものには ✓ を付ける（歯車メニューの「お気に入りだけ表示」と同じ見せ方）
     */
    fun showFilterPicker(activity: Activity, lib: SharedPreferences, onChanged: () -> Unit) {
        val cols = Library.collections(lib)
        val active = Library.collectionFilter(lib)
        val labels = ArrayList<String>()
        labels += (if (active == null) "✓ " else "") + activity.getString(R.string.collection_none)
        for (c in cols) labels += (if (c.id == active) "✓ " else "") + c.name
        labels += activity.getString(R.string.collection_new)
        if (cols.isNotEmpty()) labels += activity.getString(R.string.collection_manage)
        PadDialog(activity)
            .setTitle(R.string.collections_title)
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which == 0 -> { Library.setCollectionFilter(lib, null); onChanged() }
                    which <= cols.size -> { Library.setCollectionFilter(lib, cols[which - 1].id); onChanged() }
                    which == cols.size + 1 -> create(activity, lib) { c ->
                        // 作ったコレクションは、そのまま絞り込みにも使う（作った直後に中身を入れたくなるため）
                        Library.setCollectionFilter(lib, c.id)
                        onChanged()
                    }
                    else -> manage(activity, lib, onChanged)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** コレクションの管理（一覧から選んで、名前を変える／削除する） */
    fun manage(activity: Activity, lib: SharedPreferences, onChanged: () -> Unit) {
        val cols = Library.collections(lib)
        if (cols.isEmpty()) return
        PadDialog(activity)
            .setTitle(R.string.collection_manage)
            .setItems(cols.map { it.name }.toTypedArray()) { _, which -> manageOne(activity, lib, cols[which], onChanged) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun manageOne(activity: Activity, lib: SharedPreferences, col: Library.Collection, onChanged: () -> Unit) {
        val items = arrayOf(
            activity.getString(R.string.collection_rename),
            activity.getString(R.string.rom_delete),
        )
        PadDialog(activity)
            .setTitle(col.name)
            .setItems(items) { _, which ->
                if (which == 0) rename(activity, lib, col, onChanged)
                else PadDialog(activity)
                    .setTitle(R.string.collection_manage)
                    .setMessage(activity.getString(R.string.collection_delete_confirm, col.name))
                    .setPositiveButton(R.string.rom_delete) { _, _ ->
                        Library.deleteCollection(lib, col.id)
                        onChanged()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 新しいコレクション（名前を入れる）。空の名前と同名は受け付けない */
    fun create(activity: Activity, lib: SharedPreferences, onCreated: (Library.Collection) -> Unit) {
        nameInput(activity, activity.getString(R.string.collection_new), "") { name ->
            when {
                name.isEmpty() -> Toast.makeText(activity, R.string.collection_name_empty, Toast.LENGTH_SHORT).show()
                Library.collections(lib).any { it.name == name } ->
                    Toast.makeText(activity, R.string.collection_name_dup, Toast.LENGTH_SHORT).show()
                else -> onCreated(Library.createCollection(lib, name))
            }
        }
    }

    private fun rename(activity: Activity, lib: SharedPreferences, col: Library.Collection, onChanged: () -> Unit) {
        nameInput(activity, activity.getString(R.string.collection_rename), col.name) { name ->
            when {
                name.isEmpty() -> Toast.makeText(activity, R.string.collection_name_empty, Toast.LENGTH_SHORT).show()
                name == col.name -> Unit
                Library.collections(lib).any { it.id != col.id && it.name == name } ->
                    Toast.makeText(activity, R.string.collection_name_dup, Toast.LENGTH_SHORT).show()
                else -> { Library.renameCollection(lib, col.id, name); onChanged() }
            }
        }
    }

    /** 名前を入れる小さなダイアログ（今の名前を入れた状態で出す） */
    private fun nameInput(activity: Activity, title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(activity).apply {
            setText(initial)
            hint = activity.getString(R.string.collection_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        PadDialog(activity)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
