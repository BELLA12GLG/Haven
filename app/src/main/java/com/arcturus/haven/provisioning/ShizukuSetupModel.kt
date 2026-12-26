package com.arcturus.haven.provisioning

import android.app.Application
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import com.arcturus.haven.R
import com.arcturus.haven.util.AuthenticationUtility
import rikka.shizuku.Shizuku

class ShizukuSetupModel(application: Application) : AndroidViewModel(application) {
    class State(
        @StringRes val message: Int,
        val busy: Boolean = false,
        val verifyUntil: Long = 0,
        val diagnostic: String = "",
        @StringRes val stage: Int = 0,
    )

    val state = MutableLiveData(State(R.string.setup_shizuku_explanation))
    private val handler = Handler(Looper.getMainLooper())
    private val args = Shizuku.UserServiceArgs(ComponentName(application, WorkProfileProvisioner::class.java))
        .tag("haven-work-profile").daemon(false).processNameSuffix("profile_setup").version(6)
    private var connection: ServiceConnection? = null
    private var verificationDeadline = 0L
    private val retryVerification = Runnable { publishVerification() }
    private val permissionRequest = 4107
    private val permissionTimeout = Runnable { fail(R.string.setup_shizuku_permission_denied) }
    private val permissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(code: Int, grant: Int) {
            if (code != permissionRequest) return
            Shizuku.removeRequestPermissionResultListener(this)
            handler.removeCallbacks(permissionTimeout)
            if (grant == PackageManager.PERMISSION_GRANTED) bind() else fail(R.string.setup_shizuku_permission_denied)
        }
    }

    fun begin() {
        if (state.value?.busy == true) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            Process.myUserHandle() != UserHandle.getUserHandleForUid(0)) {
            fail(R.string.setup_shizuku_unsupported)
            return
        }
        try {
            if (!Shizuku.pingBinder()) {
                fail(R.string.setup_shizuku_not_running)
                return
            }
            if (Shizuku.getVersion() < 13 || Shizuku.getUid() != 2000) {
                fail(R.string.setup_shizuku_backend)
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bind()
            } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                fail(R.string.setup_shizuku_permission_denied)
            } else {
                state.value = State(R.string.setup_shizuku_working, busy = true)
                Shizuku.addRequestPermissionResultListener(permissionListener)
                handler.postDelayed(permissionTimeout, 90000)
                Shizuku.requestPermission(permissionRequest)
            }
        } catch (e: RuntimeException) {
            fail(R.string.setup_shizuku_not_running, e.message.orEmpty())
        }
    }

    private fun bind() {
        state.value = State(R.string.setup_shizuku_working, busy = true)
        val attempt = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (connection !== this) return
                handler.removeCallbacksAndMessages(this)
                val request = this
                Thread({
                    val result = runCatching { IWorkProfileProvisioner.Stub.asInterface(binder).provision() }
                    handler.post {
                        if (connection !== request) return@post
                        disconnect()
                        result.onSuccess { response ->
                            if (response.getBoolean("created")) AuthenticationUtility.reset()
                            val stage = response.getString("stage").orEmpty()
                            val diagnostic = buildString {
                                append(stage)
                                val profile = response.getInt("profile", -1)
                                if (profile > 0) append(" (user ").append(profile).append(')')
                                val detail = response.getString("detail").orEmpty()
                                if (detail.isNotBlank()) append('\n').append(detail)
                            }
                            if (response.getBoolean("ok")) {
                                verificationDeadline = SystemClock.elapsedRealtime() + 20000
                                state.value = State(R.string.setup_shizuku_verifying, busy = true,
                                    verifyUntil = verificationDeadline, diagnostic = diagnostic,
                                    stage = stageLabel(stage))
                            } else {
                                fail(R.string.setup_shizuku_failed, diagnostic, stageLabel(stage))
                            }
                        }.onFailure { fail(R.string.setup_shizuku_failed, it.message.orEmpty()) }
                    }
                }, "Haven work-profile setup").start()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (connection === this) fail(R.string.setup_shizuku_not_running)
            }
        }
        connection = attempt
        try {
            handler.postAtTime({
                if (connection === attempt) fail(R.string.setup_shizuku_not_running)
            }, attempt, SystemClock.uptimeMillis() + 12000)
            Shizuku.bindUserService(args, attempt)
        } catch (e: RuntimeException) {
            fail(R.string.setup_shizuku_not_running, e.message.orEmpty())
        }
    }

    fun probeStarted() {
        val current = state.value ?: return
        state.value = State(R.string.setup_shizuku_verifying, busy = true, diagnostic = current.diagnostic,
            stage = current.stage)
    }

    fun retryProfileVerification() {
        if (SystemClock.elapsedRealtime() < verificationDeadline) {
            handler.removeCallbacks(retryVerification)
            handler.postDelayed(retryVerification, 500)
        } else {
            verificationFailed()
        }
    }

    private fun publishVerification() {
        val current = state.value ?: return
        if (SystemClock.elapsedRealtime() >= verificationDeadline) {
            verificationFailed()
            return
        }
        state.value = State(R.string.setup_shizuku_verifying, busy = true,
            verifyUntil = verificationDeadline, diagnostic = current.diagnostic, stage = current.stage)
    }

    fun beginAfterUnsuccessfulProbe() {
        state.value = State(R.string.setup_shizuku_explanation)
        begin()
    }

    private fun stageLabel(stage: String) = when (stage) {
        "verify-parent", "inspect-users" -> R.string.setup_shizuku_stage_users
        "inspect-owners", "assign-profile-owner" -> R.string.setup_shizuku_stage_admin
        "create-profile", "start-profile" -> R.string.setup_shizuku_stage_create
        "install-haven", "prepare-profile", "finish-profile" -> R.string.setup_shizuku_stage_finish
        else -> 0
    }

    fun verificationFailed() {
        val current = state.value
        val stage = current?.stage?.takeIf { it != 0 } ?: R.string.setup_shizuku_stage_finish
        fail(R.string.setup_shizuku_verify_failed, current?.diagnostic.orEmpty(), stage)
    }

    private fun fail(@StringRes message: Int, diagnostic: String = "", @StringRes stage: Int = 0) {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        handler.removeCallbacks(permissionTimeout)
        handler.removeCallbacks(retryVerification)
        disconnect()
        state.value = State(message, diagnostic = diagnostic, stage = stage)
    }

    private fun disconnect() {
        val current = connection ?: return
        connection = null
        handler.removeCallbacksAndMessages(current)
        runCatching { Shizuku.unbindUserService(args, current, true) }
    }

    override fun onCleared() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        handler.removeCallbacks(permissionTimeout)
        handler.removeCallbacks(retryVerification)
        disconnect()
    }
}
