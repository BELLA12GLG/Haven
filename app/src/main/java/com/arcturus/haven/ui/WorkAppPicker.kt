package com.arcturus.haven.ui

import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import com.arcturus.haven.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal object WorkAppPicker {
    fun show(context: Context, title: CharSequence, apps: Map<String, String>,
             selected: Set<String>, save: (Set<String>) -> Unit) {
        val selection = selected.toMutableSet()
        var visible = emptyList<String>()
        val search = EditText(context).apply {
            setHint(R.string.freeze_group_search)
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        val list = ListView(context).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            setOnItemClickListener { _, _, position, _ ->
                val name = visible[position]
                if (isItemChecked(position)) selection.add(name) else selection.remove(name)
            }
        }
        fun filter() {
            val query = search.text.trim()
            visible = apps.keys.filter { it.contains(query, true) || apps.getValue(it).contains(query, true) }
            list.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_multiple_choice,
                visible.map { apps.getValue(it) })
            visible.forEachIndexed { index, name -> list.setItemChecked(index, name in selection) }
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(search)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                resources.displayMetrics.heightPixels / 3))
        }
        search.doAfterTextChanged { filter() }
        filter()
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title).setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> save(selection.toSet()) }
            .setNeutralButton(R.string.freeze_group_select_visible, null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                if (visible.all(selection::contains)) selection.removeAll(visible.toSet())
                else selection.addAll(visible)
                filter()
            }
        }
        dialog.show()
    }
}
