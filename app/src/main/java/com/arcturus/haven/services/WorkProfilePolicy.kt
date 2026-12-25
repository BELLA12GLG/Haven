package com.arcturus.haven.services

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.UserManager
import com.arcturus.haven.R

/** Policies available to a profile owner on a personally owned device. */
enum class WorkProfilePolicy(val key: String, val label: Int, private val restriction: String? = null) {
    SCREEN_CAPTURE("screen_capture", R.string.work_policy_screen_capture),
    CAMERA("camera", R.string.work_policy_camera),
    INSTALL_APPS("install_apps", R.string.work_policy_install_apps, UserManager.DISALLOW_INSTALL_APPS),
    UNKNOWN_SOURCES("unknown_sources", R.string.work_policy_unknown_sources,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES),
    UNINSTALL_APPS("uninstall_apps", R.string.work_policy_uninstall_apps, UserManager.DISALLOW_UNINSTALL_APPS),
    MODIFY_ACCOUNTS("modify_accounts", R.string.work_policy_modify_accounts, UserManager.DISALLOW_MODIFY_ACCOUNTS),
    SHARE_LOCATION("share_location", R.string.work_policy_share_location, UserManager.DISALLOW_SHARE_LOCATION),
    PRINTING("printing", R.string.work_policy_printing, UserManager.DISALLOW_PRINTING),
    CROSS_PROFILE_COPY("cross_profile_copy", R.string.work_policy_cross_profile_copy,
        UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE),
    SHARE_INTO_PROFILE("share_into_profile", R.string.work_policy_share_into_profile,
        UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE);

    fun isBlocked(policies: DevicePolicyManager, users: UserManager): Boolean = when (this) {
        SCREEN_CAPTURE -> policies.getScreenCaptureDisabled(null)
        CAMERA -> policies.getCameraDisabled(null)
        else -> users.hasUserRestriction(checkNotNull(restriction))
    }

    fun setBlocked(policies: DevicePolicyManager, admin: ComponentName, blocked: Boolean) {
        when (this) {
            SCREEN_CAPTURE -> policies.setScreenCaptureDisabled(admin, blocked)
            CAMERA -> policies.setCameraDisabled(admin, blocked)
            else -> {
                val name = checkNotNull(restriction)
                if (blocked) policies.addUserRestriction(admin, name)
                else policies.clearUserRestriction(admin, name)
            }
        }
    }

    companion object {
        @JvmStatic
        fun forKey(key: String?): WorkProfilePolicy =
            requireNotNull(entries.firstOrNull { it.key == key }) { "Unknown work profile policy" }
    }
}
