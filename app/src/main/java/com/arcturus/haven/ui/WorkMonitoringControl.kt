package com.arcturus.haven.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.preference.SwitchPreferenceCompat
import com.arcturus.haven.R
import com.arcturus.haven.launcher.bridge.HavenProfileSession
import com.arcturus.haven.provisioning.ShizukuAppStop
import com.arcturus.haven.provisioning.WorkBackgroundService
import com.arcturus.haven.provisioning.WorkBackgroundStore
import com.arcturus.haven.util.Utility
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicInteger

internal object WorkMonitoringControl {
    private val nextRequest = AtomicInteger(7391)
    private const val PERMISSION_TIMEOUT_MS = 60_000L

    @JvmStatic
    fun bind(page: Fragment, control: SwitchPreferenceCompat) {
        val owner = page.viewLifecycleOwner
        val context = page.requireContext()
        val store = WorkBackgroundStore(context)
        val intent = Intent(context, WorkBackgroundService::class.java)
        val main = Handler(Looper.getMainLooper())
        var request = 0
        var grantedWhilePaused = false

        fun render(status: WorkBackgroundService.Status?) {
            control.isChecked = status?.running == true
            control.isEnabled = request == 0
            control.setSummary(status?.message ?: R.string.work_background_inactive)
        }

        fun unavailable(message: Int) {
            val status = WorkBackgroundService.Status(message)
            WorkBackgroundService.state.value = status
            render(status)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }

        fun start() {
            val access = ShizukuAppStop.availability()
            if (access != ShizukuAppStop.Availability.READY) {
                unavailable(access.message)
                return
            }
            if (Utility.isHavenManagedProfile(context)) {
                unavailable(R.string.work_background_primary_required)
                return
            }
            if (HavenProfileSession.isWorkProfilePaused(context)) {
                unavailable(R.string.work_background_profile_paused)
                return
            }
            val work = SettingsActivity.workService(page.requireActivity().intent)
            if (runCatching { work?.isWorkProfileDebuggingAllowed }.getOrNull() == false) {
                unavailable(R.string.work_background_debugging_required)
                return
            }
            store.preferences.edit { putBoolean("enabled", true) }
            try {
                ContextCompat.startForegroundService(context, intent)
                WorkBackgroundService.state.value = WorkBackgroundService.Status(R.string.work_background_connecting)
            } catch (_: RuntimeException) {
                store.preferences.edit { putBoolean("enabled", false) }
                unavailable(R.string.work_background_start_failed)
            }
        }

        val permissionTimeout = Runnable {
            if (request != 0) {
                request = 0
                unavailable(R.string.work_background_shizuku_permission)
            }
        }
        val listener = Shizuku.OnRequestPermissionResultListener { code, result ->
            main.post {
                if (request == 0 || code != request) return@post
                request = 0
                main.removeCallbacks(permissionTimeout)
                render(WorkBackgroundService.state.value)
                if (result != PackageManager.PERMISSION_GRANTED) unavailable(R.string.work_background_shizuku_permission)
                else if (page.isResumed) start()
                else grantedWhilePaused = true
            }
        }
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                if (grantedWhilePaused) {
                    grantedWhilePaused = false
                    start()
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                request = 0
                main.removeCallbacksAndMessages(null)
                Shizuku.removeRequestPermissionResultListener(listener)
                control.onPreferenceChangeListener = null
            }
        })
        Shizuku.addRequestPermissionResultListener(listener)
        render(WorkBackgroundService.state.value)
        // With fragment reordering, both settings views may briefly have live owners.
        WorkBackgroundService.state.observe(owner, object : Observer<WorkBackgroundService.Status?> {
            override fun onChanged(value: WorkBackgroundService.Status?) = render(value)
        })
        control.setOnPreferenceChangeListener { _, enable ->
            if (enable != true) {
                store.preferences.edit { putBoolean("enabled", false) }
                context.stopService(intent)
                WorkBackgroundService.state.value = WorkBackgroundService.Status(R.string.work_background_inactive)
            } else {
                when (val access = ShizukuAppStop.availability()) {
                    ShizukuAppStop.Availability.READY -> start()
                    ShizukuAppStop.Availability.NEEDS_PERMISSION -> {
                        try {
                            request = nextRequest.incrementAndGet()
                            render(WorkBackgroundService.state.value)
                            Shizuku.requestPermission(request)
                            main.postDelayed(permissionTimeout, PERMISSION_TIMEOUT_MS)
                        } catch (_: RuntimeException) {
                            request = 0
                            unavailable(R.string.work_background_shizuku_permission)
                        }
                    }
                    else -> unavailable(access.message)
                }
            }
            false
        }
    }
}
