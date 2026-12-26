package com.arcturus.haven.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.arcturus.haven.R
import com.arcturus.haven.provisioning.ShizukuAppStop
import com.arcturus.haven.provisioning.WorkBackgroundPolicy
import com.arcturus.haven.provisioning.WorkBackgroundService
import com.arcturus.haven.provisioning.WorkBackgroundStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import rikka.shizuku.Shizuku

class WorkBackgroundFragment : SettingsPageFragment() {
    private lateinit var store: WorkBackgroundStore
    private lateinit var status: Preference
    private lateinit var cacheMode: Preference
    private lateinit var lock: PreferenceCategory
    private lateinit var lockMode: ListPreference
    private lateinit var denyList: Preference
    private lateinit var allowList: Preference
    private lateinit var report: Preference
    private var awaitingPermission = false
    private var startAfterPermission = false
    private val main = Handler(Looper.getMainLooper())
    private val permission = Shizuku.OnRequestPermissionResultListener { code, granted ->
        if (code == REQUEST) main.post {
            if (awaitingPermission && view != null) {
                awaitingPermission = false
                if (granted == PackageManager.PERMISSION_GRANTED) {
                    if (isResumed) startMonitoring() else startAfterPermission = true
                } else {
                    unavailable()
                }
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        store = WorkBackgroundStore(requireContext())
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            status = row(R.string.work_background_start) { toggleMonitoring() }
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
            lock = PreferenceCategory(context).apply { setTitle(R.string.work_background_lock) }
            addPreference(lock)
            lock.addPreference(SwitchPreferenceCompat(context).apply {
                isPersistent = false
                key = "work_background_lock"
                setTitle(R.string.work_background_lock)
                isChecked = store.lock
                setOnPreferenceChangeListener { _, newValue ->
                    store.preferences.edit { putBoolean("lock", newValue as Boolean) }
                    refreshLock()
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
                    store.preferences.edit { putBoolean("all", newValue == "all") }
                    refreshLock()
                    true
                }
            }
            lock.addPreference(lockMode)
            allowList = row(R.string.work_background_allow) { pick(R.string.work_background_allow, "allow", store.allow) }
                .apply { key = "allow"; summary = count(store.allow.size) }
            denyList = row(R.string.work_background_deny) { pick(R.string.work_background_deny, "deny", store.deny) }
                .apply { key = "deny"; summary = count(store.deny.size) }
            lock.addPreference(allowList)
            lock.addPreference(denyList)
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
            findPreference<Preference>(key)?.summary = count(selection.size)
        }
        refreshLock()
        refreshStatus(WorkBackgroundService.state.value)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        WorkBackgroundService.state.observe(viewLifecycleOwner, ::refreshStatus)
        WorkBackgroundService.result.observe(viewLifecycleOwner) { result ->
            report.isVisible = result != null
            report.summary = result?.let {
                if (it.applied < 0) getString(R.string.work_background_unavailable)
                else getString(R.string.work_background_result, it.applied, it.candidates)
            }
        }
        Shizuku.addRequestPermissionResultListener(permission)
    }

    override fun onResume() {
        super.onResume()
        if (startAfterPermission) {
            startAfterPermission = false
            startMonitoring()
        }
    }

    override fun onDestroyView() {
        Shizuku.removeRequestPermissionResultListener(permission)
        awaitingPermission = false
        startAfterPermission = false
        super.onDestroyView()
    }

    private fun refreshStatus(current: WorkBackgroundService.Status?) {
        val message = current?.message ?: R.string.work_background_inactive
        val running = message !in setOf(R.string.work_background_inactive, R.string.work_background_unavailable)
        status.setTitle(if (running) R.string.work_background_stop else R.string.work_background_start)
        status.setSummary(message)
        val cacheAvailable = ((current?.capabilities ?: 0) and WorkBackgroundPolicy.CACHE) != 0
        cacheMode.setSummary(when {
            !store.cache -> R.string.work_background_force_stop
            running && message != R.string.work_background_connecting && !cacheAvailable ->
                R.string.work_background_cache_unavailable
            else -> R.string.work_background_cache
        })
    }

    private fun refreshLock() {
        lockMode.isEnabled = store.lock
        allowList.isEnabled = store.lock
        denyList.isEnabled = store.lock && !store.all
    }

    private fun toggleMonitoring() {
        if (awaitingPermission) return
        val state = WorkBackgroundService.state.value?.message
        if (state != null && state != R.string.work_background_inactive && state != R.string.work_background_unavailable) {
            store.preferences.edit { putBoolean("enabled", false) }
            requireContext().stopService(Intent(requireContext(), WorkBackgroundService::class.java))
        } else if (ShizukuAppStop.isAvailable()) {
            startMonitoring()
        } else {
            val requested = runCatching {
                check(Shizuku.pingBinder() && Shizuku.getVersion() >= 13 && Shizuku.getUid() == 2000)
                awaitingPermission = true
                Shizuku.requestPermission(REQUEST)
            }
            if (requested.isFailure) {
                awaitingPermission = false
                unavailable()
            }
        }
    }

    private fun startMonitoring() {
        val context = requireContext()
        if (!ShizukuAppStop.isAvailable()) {
            unavailable()
            return
        }
        store.preferences.edit { putBoolean("enabled", true) }
        val started = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, WorkBackgroundService::class.java))
        }
        if (started.isSuccess) {
            WorkBackgroundService.state.value = WorkBackgroundService.Status(R.string.work_background_connecting)
        } else {
            store.preferences.edit { putBoolean("enabled", false) }
            unavailable()
        }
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
        (requireActivity() as SettingsActivity).openPage(
            WorkAppPicker.create(PICK_WORK_APPS, key, getString(title), selected),
        )
    }

    private fun row(title: Int, click: () -> Unit) = Preference(requireContext()).apply {
        setTitle(title)
        setOnPreferenceClickListener { click(); true }
    }

    private fun count(number: Int) = getString(R.string.freeze_group_app_count, number)

    private fun unavailable() {
        Toast.makeText(requireContext(), R.string.work_background_unavailable, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val REQUEST = 7391
        const val PICK_WORK_APPS = "background_app_selection"
    }
}
