package com.arcturus.haven.provisioning

import android.app.Activity
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import com.arcturus.haven.R
import com.arcturus.haven.services.IHavenService
import rikka.shizuku.Shizuku

internal object ShizukuAppStop {
    private val main = Handler(Looper.getMainLooper())
    private var active: ServiceConnection? = null

    internal enum class Availability(val message: Int) {
        READY(0),
        NOT_RUNNING(R.string.work_background_shizuku_not_running),
        UNSUPPORTED(R.string.work_background_shizuku_backend),
        NEEDS_PERMISSION(R.string.work_background_shizuku_permission),
    }

    internal fun availability(): Availability = try {
        when {
            !Shizuku.pingBinder() -> Availability.NOT_RUNNING
            Shizuku.getVersion() < 13 || Shizuku.getUid() != 2000 -> Availability.UNSUPPORTED
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Availability.NEEDS_PERMISSION
            else -> Availability.READY
        }
    } catch (_: RuntimeException) {
        Availability.NOT_RUNNING
    }

    @JvmStatic
    fun isAvailable() = availability() == Availability.READY

    @JvmStatic
    fun stop(activity: Activity, work: IHavenService, packageName: String, label: String, done: Runnable) {
        if (active != null || !isAvailable()) {
            Toast.makeText(activity, R.string.shizuku_stop_unavailable, Toast.LENGTH_SHORT).show()
            done.run()
            return
        }
        val args = Shizuku.UserServiceArgs(ComponentName(activity, WorkProfileProvisioner::class.java))
            .tag("haven-app-stop").daemon(false).processNameSuffix("app_stop").version(3)
        val connection = object : ServiceConnection {
            private var started = false
            private val timeout = Runnable { finish(R.string.shizuku_stop_unavailable) }

            fun bind() {
                main.postDelayed(timeout, 12000)
                try {
                    Shizuku.bindUserService(args, this)
                } catch (_: RuntimeException) {
                    finish(R.string.shizuku_stop_unavailable)
                }
            }

            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (active !== this || started) return
                started = true
                main.removeCallbacks(timeout)
                if (activity.isFinishing || activity.isDestroyed) {
                    finish(R.string.shizuku_stop_unavailable)
                    return
                }
                val shell = IWorkProfileProvisioner.Stub.asInterface(binder)
                Thread({
                    val result = if (!runCatching { work.isWorkProfileDebuggingAllowed }.getOrDefault(false)) {
                        R.string.shizuku_stop_debugging_required
                    } else if (!runCatching { work.suspendWorkApp(packageName) }.getOrDefault(false)) {
                        R.string.freeze_state_failed
                    } else if (runCatching {
                        shell.forceStopWorkApp(packageName) && work.isWorkAppStopped(packageName)
                    }.getOrDefault(false)) {
                        R.string.shizuku_stop_success
                    } else {
                        R.string.shizuku_stop_unconfirmed
                    }
                    main.post { finish(result) }
                }, "Haven work app stop").start()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (!started) finish(R.string.shizuku_stop_unavailable)
            }

            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

            private fun finish(message: Int) {
                if (active !== this) return
                active = null
                main.removeCallbacks(timeout)
                runCatching { Shizuku.unbindUserService(args, this, true) }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, activity.getString(message, label), Toast.LENGTH_LONG).show()
                }
                done.run()
            }
        }
        active = connection
        connection.bind()
    }
}
