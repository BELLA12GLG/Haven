package com.arcturus.haven.provisioning

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.core.content.edit
import com.arcturus.haven.util.SettingsManager
import com.arcturus.haven.util.Utility

/** Explicit setup requests are protected by the manifest's device-owner management permission. */
class ShizukuProfileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            context.getSystemService(UserManager::class.java)?.isManagedProfile != true) return

        val state = context.getSharedPreferences("work_profile_provisioning", Context.MODE_PRIVATE)
        if (intent.action == PREPARE) {
            val prepared = state.edit().putBoolean("pending", true).commit()
            if (prepared && isOrderedBroadcast) resultCode = Activity.RESULT_OK
            return
        }

        val shouldFinish = intent.action == FINISH ||
            (intent.action == DevicePolicyManager.ACTION_PROFILE_OWNER_CHANGED && state.getBoolean("pending", false))
        if (!shouldFinish || !Utility.isHavenManagedProfile(context)) return

        try {
            Utility.enforceUserRestrictions(context)
            SettingsManager.getInstance().applyAll()
            Utility.enforceWorkProfilePolicies(context)
            Utility.hideMainActivityInManagedProfile(context)
            state.edit { remove("pending") }
            if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
        } catch (e: RuntimeException) {
            Log.w("Haven", "Could not finish Shizuku work-profile setup", e)
        }
    }

    companion object {
        const val PREPARE = "com.arcturus.haven.action.PREPARE_SHIZUKU_PROFILE"
        const val FINISH = "com.arcturus.haven.action.FINISH_SHIZUKU_PROFILE"
    }
}
