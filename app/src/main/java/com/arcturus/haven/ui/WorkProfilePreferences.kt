package com.arcturus.haven.ui

import android.app.admin.DevicePolicyManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.arcturus.haven.R
import com.arcturus.haven.services.IHavenService
import com.arcturus.haven.services.WorkProfilePolicy
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class WorkProfilePreferences(
    private val fragment: SettingsFragment,
    private val service: IHavenService?,
    category: PreferenceCategory,
) {
    private val context = fragment.requireContext()
    private val controls = WorkProfilePolicy.entries.associateWith { policy ->
        CheckBoxPreference(context).apply {
            key = "work_policy_${policy.key}"
            setTitle(policy.label)
            isPersistent = false
            isEnabled = false
            category.addPreference(this)
            setOnPreferenceChangeListener { _, value ->
                val applied = runCatching {
                    service?.setWorkProfilePolicyBlocked(policy.key, value == true)
                }.getOrNull() == true
                refresh(policy, this)
                if (!applied) showFailure()
                false
            }
        }
    }
    private val appChooser = Preference(context).apply {
        key = "work_policy_app_permissions"
        setTitle(R.string.work_policy_app_permissions)
        isEnabled = service?.asBinder()?.isBinderAlive == true
        category.addPreference(this)
        setOnPreferenceClickListener {
            readPermissions({ it.workProfilePermissionApps }, ::showApps)
            true
        }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var busy = false

    fun refresh() {
        controls.forEach { (policy, preference) -> refresh(policy, preference) }
        appChooser.isEnabled = !busy && service?.asBinder()?.isBinderAlive == true
        appChooser.setSummary(if (appChooser.isEnabled || busy) {
            R.string.work_policy_app_permissions_summary
        } else {
            R.string.work_service_unavailable
        })
    }

    private fun refresh(policy: WorkProfilePolicy, preference: CheckBoxPreference) {
        val blocked = runCatching { service?.isWorkProfilePolicyBlocked(policy.key) }.getOrNull()
        preference.isEnabled = blocked != null
        preference.isChecked = blocked == true
        if (blocked == null) preference.setSummary(R.string.work_service_unavailable)
        else preference.summary = null
    }

    private fun showApps(response: Bundle) {
        val packages = response.getStringArray("packages").orEmpty()
        val labels = response.getStringArray("labels").orEmpty()
        val entries = packages.mapIndexed { index, name -> "${labels[index]}\n$name" }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.work_policy_app_permissions)
            .setNegativeButton(android.R.string.cancel, null)
            .apply {
                if (entries.isEmpty()) setMessage(R.string.work_policy_no_apps)
                else setItems(entries) { _, index -> openApp(packages[index], labels[index]) }
            }
            .show()
    }

    private fun openApp(packageName: String, label: String) {
        readPermissions({ it.getWorkProfilePermissions(packageName) }) { response ->
            val names = response.getStringArray("names").orEmpty()
            val labels = response.getStringArray("labels").orEmpty()
            val states = response.getIntArray("states") ?: intArrayOf()
            val granted = response.getBooleanArray("granted") ?: booleanArrayOf()
            val entries = names.indices.map { index ->
                val permission = "${labels[index]}\n${names[index]}"
                val effective = if (granted[index]) R.string.work_policy_actual_granted else R.string.work_policy_actual_denied
                "$permission\n${context.getString(stateLabel(states[index]))} · ${context.getString(effective)}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(context)
                .setTitle(label)
                .setNegativeButton(android.R.string.cancel, null)
                .apply {
                    if (entries.isEmpty()) setMessage(R.string.work_policy_no_permissions)
                    else setItems(entries) { _, index ->
                        editPermission(packageName, label, names[index], labels[index], states[index])
                    }
                }
                .show()
        }
    }

    private fun editPermission(packageName: String, appLabel: String, name: String, label: String, state: Int) {
        val states = intArrayOf(DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
            DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED, DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED)
        val labels = states.map { context.getString(stateLabel(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(label)
            .setNegativeButton(android.R.string.cancel, null)
            .setSingleChoiceItems(labels, states.indexOf(state)) { dialog, index ->
                dialog.dismiss()
                readPermissions({
                    Bundle().apply {
                        putBoolean("applied", it.setWorkProfilePermission(packageName, name, states[index]))
                    }
                }) { response ->
                    if (!response.getBoolean("applied")) showFailure()
                    openApp(packageName, appLabel)
                }
            }
            .show()
    }

    private fun stateLabel(state: Int) = when (state) {
        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED -> R.string.work_policy_grant
        DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED -> R.string.work_policy_deny
        else -> R.string.work_policy_default
    }

    private fun readPermissions(action: (IHavenService) -> Bundle, display: (Bundle) -> Unit) {
        val view = fragment.view ?: return
        val work = service ?: return
        if (busy) return
        busy = true
        appChooser.isEnabled = false
        Thread({
            val response = runCatching { action(work) }.getOrNull()
            mainHandler.post {
                busy = false
                appChooser.isEnabled = work.asBinder().isBinderAlive
                if (fragment.view !== view || !fragment.isResumed) return@post
                if (response == null) showFailure() else display(response)
            }
        }, "Haven permission settings").start()
    }

    private fun showFailure() {
        Toast.makeText(context, R.string.work_policy_failed, Toast.LENGTH_LONG).show()
    }
}
