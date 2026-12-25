package com.arcturus.haven.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.CheckBoxPreference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.arcturus.haven.R
import com.arcturus.haven.services.IHavenService
import com.arcturus.haven.services.WorkProfilePolicy
import java.util.concurrent.Executors

class WorkProfilePoliciesFragment : PreferenceFragmentCompat() {
    private var service: IHavenService? = null
    private val controls = mutableMapOf<WorkProfilePolicy, CheckBoxPreference>()
    private var busy = false

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        service = SettingsActivity.workService(requireActivity().intent)
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        preferenceScreen = screen

        for ((title, policies) in listOf(
            R.string.work_policy_group_privacy to listOf(WorkProfilePolicy.SCREEN_CAPTURE, WorkProfilePolicy.CAMERA,
                WorkProfilePolicy.SHARE_LOCATION, WorkProfilePolicy.PRINTING),
            R.string.work_policy_group_apps to listOf(WorkProfilePolicy.INSTALL_APPS, WorkProfilePolicy.UNKNOWN_SOURCES,
                WorkProfilePolicy.UNINSTALL_APPS, WorkProfilePolicy.MODIFY_ACCOUNTS),
            R.string.work_policy_group_sharing to listOf(WorkProfilePolicy.CROSS_PROFILE_COPY,
                WorkProfilePolicy.SHARE_INTO_PROFILE),
        )) {
            val category = PreferenceCategory(requireContext())
            category.setTitle(title)
            screen.addPreference(category)
            for (policy in policies) {
                val control = CheckBoxPreference(requireContext()).apply {
                    key = "work_policy_${policy.key}"
                    setTitle(policy.label)
                    isPersistent = false
                    isEnabled = false
                    setSummary(R.string.work_service_unavailable)
                    setOnPreferenceChangeListener { _, checked ->
                        refresh(policy, checked == true)
                        false
                    }
                }
                controls[policy] = control
                category.addPreference(control)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ViewCompat.setOnApplyWindowInsetsListener(listView) { list, insets ->
            list.setPaddingRelative(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh(policy: WorkProfilePolicy? = null, blocked: Boolean = false) {
        val work = service ?: return
        val targetView = view ?: return
        if (busy) return
        busy = true
        controls.values.forEach { it.isEnabled = false }
        worker.execute {
            val applied = policy == null ||
                runCatching { work.setWorkProfilePolicyBlocked(policy.key, blocked) }.getOrDefault(false)
            val states = runCatching { work.workProfilePolicyStates }.getOrNull()
            main.post {
                busy = false
                if (view !== targetView) {
                    if (isResumed) refresh()
                    return@post
                }
                for ((entry, control) in controls) {
                    val available = states?.containsKey(entry.key) == true
                    control.isChecked = states?.getBoolean(entry.key) == true
                    control.isEnabled = available
                    control.summary = if (available) null else getString(R.string.work_service_unavailable)
                }
                if (!applied) Toast.makeText(requireContext(), R.string.work_policy_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
    }
}
