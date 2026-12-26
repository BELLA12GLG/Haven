package com.arcturus.haven.provisioning

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle

/** Allows the authorized shell to persist the existing preparation flag when a broadcast is skipped. */
class ProfilePreparationProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = checkNotNull(context)
        // ContentProvider.call() must enforce its own operation-specific permissions.
        if (Binder.getCallingUid() != 2000) throw SecurityException("Work-profile preparation requires the shell")
        context.enforceCallingPermission("android.permission.MANAGE_PROFILE_AND_DEVICE_OWNERS", null)
        require(method == METHOD_PREPARE && arg == null && (extras == null || extras.isEmpty)) {
            "Unrecognized work-profile preparation request"
        }
        check(ShizukuProfileReceiver.isManagedProfile(context)) { "Target is not a managed profile" }
        return Bundle().apply {
            putBoolean(ProfilePreparation.READY_KEY, ShizukuProfileReceiver.markPrepared(context))
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        internal const val METHOD_PREPARE = "prepare"
    }
}
