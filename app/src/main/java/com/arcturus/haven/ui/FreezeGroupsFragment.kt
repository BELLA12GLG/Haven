package com.arcturus.haven.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.widget.EditText
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.arcturus.haven.R
import com.arcturus.haven.services.IGetAppsCallback
import com.arcturus.haven.util.ApplicationInfoWrapper
import com.arcturus.haven.util.FreezeGroups
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class FreezeGroupsFragment : PreferenceFragmentCompat() {
    private val work get() = SettingsActivity.workService(requireActivity().intent)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) = render()

    private fun render() {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(Preference(context).apply {
                setTitle(R.string.freeze_group_create)
                setOnPreferenceClickListener { editName(null); true }
            })
            FreezeGroups.read().forEach { group ->
                addPreference(SwitchPreferenceCompat(context).apply {
                    isPersistent = false
                    title = label(group)
                    summary = getString(R.string.freeze_group_app_count, group.packages.size)
                    isChecked = group.enabled
                    setOnPreferenceChangeListener { _, enabled ->
                        mutate { FreezeGroups.update(group.id) { it.copy(enabled = enabled as Boolean) } }
                        true
                    }
                })
                addPreference(Preference(context).apply {
                    title = getString(R.string.freeze_group_manage, label(group))
                    setOnPreferenceClickListener { manage(group); true }
                })
            }
        }
    }

    private fun label(group: FreezeGroups.Group) = group.name ?: getString(R.string.freeze_group_default)

    private fun mutate(update: () -> Unit) {
        val before = FreezeGroups.enabledPackages()
        update()
        val removed = before - FreezeGroups.enabledPackages()
        val service = work
        if (removed.isNotEmpty() && service != null) {
            try {
                service.cancelPendingAutoFreeze(removed.toList())
            } catch (_: RemoteException) {
                Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show()
            } catch (_: SecurityException) {
                Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
        render()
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
                    mutate {
                        if (group == null) FreezeGroups.create(name)
                        else FreezeGroups.update(group.id) { it.copy(name = name) }
                    }
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun manage(group: FreezeGroups.Group) {
        MaterialAlertDialogBuilder(requireContext()).setTitle(label(group))
            .setItems(arrayOf(getString(R.string.freeze_group_apps), getString(R.string.freeze_group_rename),
                getString(R.string.freeze_group_delete))) { _, action ->
                when (action) {
                    0 -> pick(group)
                    1 -> editName(group)
                    2 -> MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.freeze_group_delete)
                        .setMessage(getString(R.string.freeze_group_delete_message, label(group)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            mutate { FreezeGroups.update(group.id) { null } }
                        }.show()
                }
            }.show()
    }

    private val main = Handler(Looper.getMainLooper())

    private fun pick(group: FreezeGroups.Group) {
        val service = work
        val requested = runCatching {
            checkNotNull(service).getApps(object : IGetAppsCallback.Stub() {
                override fun callback(apps: MutableList<ApplicationInfoWrapper>?) {
                    main.post {
                        if (view == null || !isResumed) return@post
                        val current = FreezeGroups.read().firstOrNull { it.id == group.id } ?: return@post
                        val labels = apps.orEmpty().filterNot(ApplicationInfoWrapper::isSystem)
                            .associate { it.packageName to "${it.label}\n${it.packageName}" }.toMutableMap()
                        current.packages.forEach { labels.putIfAbsent(it, it) }
                        WorkAppPicker.show(requireContext(), label(current), labels, current.packages) { selected ->
                            mutate { FreezeGroups.update(current.id) { it.copy(packages = selected) } }
                        }
                    }
                }
            }, false)
        }
        if (requested.isFailure) {
            Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
}
