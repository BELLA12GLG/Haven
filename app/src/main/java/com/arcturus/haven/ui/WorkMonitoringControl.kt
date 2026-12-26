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
import androidx.preference.SwitchPreferenceCompat
import com.arcturus.haven.R
import com.arcturus.haven.provisioning.ShizukuAppStop
import com.arcturus.haven.provisioning.WorkBackgroundService
import com.arcturus.haven.provisioning.WorkBackgroundStore
import rikka.shizuku.Shizuku

internal object WorkMonitoringControl {
    // The two entry points share a request code, but only the initiating view handles its reply.
    private const val REQUEST = 7391

    @JvmStatic
    fun bind(page: Fragment, control: SwitchPreferenceCompat) {
        val owner = page.viewLifecycleOwner
        val context = page.requireContext()
        val store = WorkBackgroundStore(context)
        val intent = Intent(context, WorkBackgroundService::class.java)
        val main = Handler(Looper.getMainLooper())
        var awaiting = false
        var grantedWhilePaused = false

        fun render(status: WorkBackgroundService.Status?) {
            control.isChecked = status?.running == true
            control.isEnabled = !awaiting
            control.setSummary(status?.message ?: R.string.work_background_inactive)
        }

        fun unavailable() {
            render(WorkBackgroundService.state.value)
            Toast.makeText(context, R.string.work_background_unavailable, Toast.LENGTH_LONG).show()
        }

        fun start() {
            if (!ShizukuAppStop.isAvailable()) {
                unavailable()
                return
            }
            store.preferences.edit { putBoolean("enabled", true) }
            try {
                ContextCompat.startForegroundService(context, intent)
                WorkBackgroundService.state.value = WorkBackgroundService.Status(R.string.work_background_connecting)
            } catch (_: RuntimeException) {
                store.preferences.edit { putBoolean("enabled", false) }
                unavailable()
            }
        }

        val listener = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == REQUEST) main.post {
                if (!awaiting) return@post
                awaiting = false
                render(WorkBackgroundService.state.value)
                if (result != PackageManager.PERMISSION_GRANTED) unavailable()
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
                awaiting = false
                main.removeCallbacksAndMessages(null)
                Shizuku.removeRequestPermissionResultListener(listener)
                control.onPreferenceChangeListener = null
            }
        })
        Shizuku.addRequestPermissionResultListener(listener)
        render(WorkBackgroundService.state.value)
        WorkBackgroundService.state.observe(owner, ::render)
        control.setOnPreferenceChangeListener { _, enable ->
            if (enable != true) {
                store.preferences.edit { putBoolean("enabled", false) }
                context.stopService(intent)
                WorkBackgroundService.state.value = WorkBackgroundService.Status(R.string.work_background_inactive)
            } else if (ShizukuAppStop.isAvailable()) {
                start()
            } else {
                try {
                    check(Shizuku.pingBinder() && Shizuku.getVersion() >= 13 && Shizuku.getUid() == 2000)
                    awaiting = true
                    render(WorkBackgroundService.state.value)
                    Shizuku.requestPermission(REQUEST)
                } catch (_: RuntimeException) {
                    awaiting = false
                    unavailable()
                }
            }
            false
        }
    }
}
