package com.arcturus.haven.ui

import android.os.Bundle
import android.os.RemoteException
import android.widget.EditText
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.arcturus.haven.R
import com.arcturus.haven.util.FreezeGroups
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class FreezeGroupsFragment : SettingsPageFragment() {
    private val work get() = SettingsActivity.workService(requireActivity().intent)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        render()
        parentFragmentManager.setFragmentResultListener(PICK_GROUP_APPS, this) { _, result ->
            val id = result.getString(WorkAppPicker.TARGET) ?: return@setFragmentResultListener
            updateGroup(id) { it.copy(packages = WorkAppPicker.applyChanges(result, it.packages)) }
        }
    }

    private fun render() {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(Preference(context).apply {
                setTitle(R.string.freeze_group_create)
                setOnPreferenceClickListener { editName(null); true }
            })
            FreezeGroups.read().forEach { group ->
                val section = PreferenceCategory(context).apply { title = label(group) }
                addPreference(section)
                section.addPreference(SwitchPreferenceCompat(context).apply {
                    isPersistent = false
                    setTitle(R.string.freeze_group_enabled)
                    isChecked = group.enabled
                    setOnPreferenceChangeListener { _, enabled ->
                        updateGroup(group.id, redraw = false) { it.copy(enabled = enabled as Boolean) }
                    }
                })
                section.addPreference(Preference(context).apply {
                    setTitle(R.string.freeze_group_apps)
                    summary = getString(R.string.freeze_group_app_count, group.packages.size)
                    setOnPreferenceClickListener { pick(group); true }
                })
                section.addPreference(Preference(context).apply {
                    title = getString(R.string.freeze_group_manage, label(group))
                    setOnPreferenceClickListener { manage(group); true }
                })
            }
        }
    }

    private fun label(group: FreezeGroups.Group) = group.name ?: getString(R.string.freeze_group_default)

    private fun updateGroup(id: String, redraw: Boolean = true,
                            transform: (FreezeGroups.Group) -> FreezeGroups.Group?): Boolean {
        val saved = FreezeGroups.update(id, ::cancelRemoved, transform)
        if (saved && redraw) render()
        return saved
    }

    private fun cancelRemoved(removed: Set<String>): Boolean {
        val service = work
        if (service != null) {
            try {
                service.cancelPendingAutoFreeze(removed.toList())
                return true
            } catch (_: RemoteException) {
                // A paused profile cannot acknowledge the cancellation.
            } catch (_: SecurityException) {
                // Leave the current group intact if the work profile rejects the call.
            }
        }
        Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show()
        return false
    }

    private fun editName(group: FreezeGroups.Group?) {
        val input = EditText(requireContext()).apply {
            isSingleLine = true
            if (group != null) setText(label(group))
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (group == null) R.string.freeze_group_create else R.string.freeze_group_rename)
            .setView(input).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isBlank() || name.length > 60) {
                    input.error = getString(R.string.freeze_group_name_length)
                } else {
                    if (group == null) {
                        FreezeGroups.create(name)
                        render()
                    } else {
                        updateGroup(group.id) { it.copy(name = name) }
                    }
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun manage(group: FreezeGroups.Group) {
        MaterialAlertDialogBuilder(requireContext()).setTitle(label(group))
            .setItems(arrayOf(getString(R.string.freeze_group_rename),
                getString(R.string.freeze_group_delete))) { _, action ->
                when (action) {
                    0 -> editName(group)
                    1 -> MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.freeze_group_delete)
                        .setMessage(getString(R.string.freeze_group_delete_message, label(group)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            updateGroup(group.id) { null }
                        }.show()
                }
            }.show()
    }

    private fun pick(group: FreezeGroups.Group) {
        val current = FreezeGroups.read().firstOrNull { it.id == group.id } ?: return
        (requireActivity() as SettingsActivity).openPage(
            WorkAppPicker.create(PICK_GROUP_APPS, current.id,
                getString(R.string.freeze_group_apps), current.packages, label(current)),
        )
    }

    private companion object {
        const val PICK_GROUP_APPS = "freeze_group_app_selection"
    }
}
