package com.arcturus.haven.ui

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.core.content.edit
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.arcturus.haven.R
import com.arcturus.haven.provisioning.WorkBackgroundPolicy
import com.arcturus.haven.provisioning.WorkBackgroundService
import com.arcturus.haven.provisioning.WorkBackgroundStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class WorkBackgroundFragment : SettingsPageFragment() {
    private lateinit var store: WorkBackgroundStore
    private lateinit var status: SwitchPreferenceCompat
    private lateinit var cacheMode: Preference
    private lateinit var lockMode: ListPreference
    private lateinit var denyList: Preference
    private lateinit var allowList: Preference
    private lateinit var report: Preference
    override val highlightFirstPreference = true

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        store = WorkBackgroundStore(requireContext())
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            status = SwitchPreferenceCompat(context).apply {
                key = "work_background_monitor"
                isPersistent = false
                setTitle(R.string.work_background_monitor)
            }
            addPreference(status)
            val rules = PreferenceCategory(context).apply { setTitle(R.string.work_background_rules) }
            addPreference(rules)
            rules.addPreference(row(R.string.work_background_apps) {
                pick(R.string.work_background_apps, "background", store.background)
            }.apply { key = "background"; summary = count(store.background.size) })
            cacheMode = row(R.string.work_background_action) { chooseAction() }
            rules.addPreference(cacheMode)
            rules.addPreference(ListPreference(context).apply {
                isPersistent = false
                key = "work_background_delay"
                setTitle(R.string.work_background_delay)
                entryValues = arrayOf("5", "15", "30", "60", "120", "300")
                entries = entryValues.map { getString(R.string.work_background_seconds, it.toString().toInt()) }.toTypedArray()
                value = store.delay.toString()
                summaryProvider = Preference.SummaryProvider<ListPreference> { pref ->
                    getString(R.string.work_background_seconds, pref.value.toIntOrNull() ?: store.delay)
                }
                setOnPreferenceChangeListener { _, newValue ->
                    store.preferences.edit { putInt("delay", (newValue as String).toInt()) }
                    true
                }
            })
            val lock = PreferenceCategory(context).apply { setTitle(R.string.work_background_lock) }
            addPreference(lock)
            lock.addPreference(SwitchPreferenceCompat(context).apply {
                isPersistent = false
                key = "work_background_lock"
                setTitle(R.string.work_background_lock)
                isChecked = store.lock
                setOnPreferenceChangeListener { _, newValue ->
                    store.preferences.edit { putBoolean("lock", newValue as Boolean) }
                    true
                }
            })
            lockMode = ListPreference(context).apply {
                isPersistent = false
                key = "work_background_scope"
                setTitle(R.string.work_background_scope)
                entries = arrayOf(getString(R.string.work_background_deny_only), getString(R.string.work_background_all_except))
                entryValues = arrayOf("deny", "all")
                value = if (store.all) "all" else "deny"
                summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                setOnPreferenceChangeListener { _, newValue ->
                    if (newValue == "all" && !store.all) {
                        // Let the preference dialog dismiss before opening a second window.
                        view?.post { if (isResumed) confirmAllScope() }
                        false
                    } else {
                        store.preferences.edit { putBoolean("all", newValue == "all") }
                        refreshLists()
                        true
                    }
                }
            }
            lock.addPreference(lockMode)
            allowList = row(R.string.work_background_allow) { pick(R.string.work_background_allow, "allow", store.allow) }
                .apply { key = "allow"; summary = count(store.allow.size) }
            denyList = row(R.string.work_background_deny) { pick(R.string.work_background_deny, "deny", store.deny) }
                .apply { key = "deny"; summary = count(store.deny.size) }
            lock.addPreference(denyList)
            lock.addPreference(allowList)
            report = Preference(context).apply {
                setTitle(R.string.work_background_last_result)
                isSelectable = false
                isVisible = false
            }
            lock.addPreference(report)
        }
        parentFragmentManager.setFragmentResultListener(PICK_WORK_APPS, this) { _, result ->
            val key = result.getString(WorkAppPicker.TARGET) ?: return@setFragmentResultListener
            val current = when (key) {
                "background" -> store.background
                "allow" -> store.allow
                "deny" -> store.deny
                else -> return@setFragmentResultListener
            }
            val selection = WorkAppPicker.applyChanges(result, current)
            store.preferences.edit { putStringSet(key, selection) }
            refreshLists()
        }
        refreshLists()
        refreshStatus(WorkBackgroundService.state.value)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        WorkMonitoringControl.bind(this, status)
        WorkBackgroundService.state.observe(viewLifecycleOwner) { current -> refreshStatus(current) }
        if (arguments?.getBoolean(FOCUS_SCOPE) == true) scrollToPreference("work_background_scope")
        WorkBackgroundService.result.observe(viewLifecycleOwner) { result ->
            report.isVisible = result != null
            report.summary = result?.let {
                if (it.applied < 0) getString(R.string.work_background_unavailable)
                else getString(R.string.work_background_result, it.applied, it.candidates)
            }
        }
    }

    private fun refreshStatus(current: WorkBackgroundService.Status?) {
        val message = current?.message
        val cacheAvailable = ((current?.capabilities ?: 0) and WorkBackgroundPolicy.CACHE) != 0
        cacheMode.setSummary(when {
            !store.cache -> R.string.work_background_force_stop
            current?.running == true && message != R.string.work_background_connecting && !cacheAvailable ->
                R.string.work_background_cache_unavailable
            else -> R.string.work_background_cache
        })
    }

    private fun refreshLists() {
        val protected = store.background.intersect(store.allow).size
        findPreference<Preference>("background")?.summary = if (protected == 0) count(store.background.size)
            else getString(R.string.work_background_targets_protected, store.background.size, protected)
        allowList.summary = getString(R.string.work_background_allow_summary, store.allow.size)
        denyList.summary = if (store.all) getString(R.string.work_background_deny_inactive, store.deny.size)
            else count(store.deny.size)
    }

    private fun confirmAllScope() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.work_background_all_except)
            .setMessage(R.string.work_background_confirm_all)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.work_background_apply_scope) { _, _ ->
                store.preferences.edit { putBoolean("all", true) }
                lockMode.value = "all"
                refreshLists()
            }.show()
    }

    private fun chooseAction() {
        val cacheSupported = (WorkBackgroundService.state.value?.capabilities ?: 0) and WorkBackgroundPolicy.CACHE != 0
        val actions = if (cacheSupported) arrayOf(getString(R.string.work_background_force_stop),
            getString(R.string.work_background_cache)) else arrayOf(getString(R.string.work_background_force_stop))
        MaterialAlertDialogBuilder(requireContext()).setTitle(
            if (cacheSupported) R.string.work_background_action else R.string.work_background_cache_unavailable,
        ).setSingleChoiceItems(actions, if (store.cache) (if (cacheSupported) 1 else -1) else 0) { dialog, position ->
            store.preferences.edit { putBoolean("cache", position == 1) }
            refreshStatus(WorkBackgroundService.state.value)
            dialog.dismiss()
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun pick(title: Int, key: String, selected: Set<String>) {
        val saveLabel = when (key) {
            "allow" -> getString(R.string.work_background_save_allow)
            "deny" -> getString(R.string.work_background_save_deny)
            else -> null
        }
        (requireActivity() as SettingsActivity).openPage(
            WorkAppPicker.create(PICK_WORK_APPS, key, getString(R.string.freeze_group_apps),
                selected, getString(title), saveLabel, automationOnly = true),
        )
    }

    private fun row(title: Int, click: () -> Unit) = Preference(requireContext()).apply {
        setTitle(title)
        setOnPreferenceClickListener { click(); true }
    }

    private fun count(number: Int) = getString(R.string.freeze_group_app_count, number)

    companion object {
        private const val FOCUS_SCOPE = "focus_scope"
        private const val PICK_WORK_APPS = "background_app_selection"

        @JvmStatic
        fun getCleanupScopeSummary(context: Context): Int =
            if (WorkBackgroundStore(context).all) R.string.work_background_all_except
            else R.string.work_background_deny_only

        @JvmStatic
        fun forCleanupScope() = WorkBackgroundFragment().apply {
            arguments = Bundle().apply { putBoolean(FOCUS_SCOPE, true) }
        }
    }
}
