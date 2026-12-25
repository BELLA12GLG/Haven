package com.arcturus.haven.services

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.Bundle

/** Read and manage declared runtime permissions using the work profile's package manager. */
internal class WorkProfilePermissions(
    private val context: Context,
    private val policies: DevicePolicyManager,
    private val admin: ComponentName,
) {
    private val packages = context.packageManager

    @Suppress("DEPRECATION")
    fun apps(): Bundle {
        val apps = packages.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .filter { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 && canManage(it.packageName) }
            .map { it.packageName to packages.getApplicationLabel(it).toString() }
            .sortedWith(compareBy({ it.second.lowercase() }, { it.first }))
        return Bundle().apply {
            putStringArray("packages", apps.map { it.first }.toTypedArray())
            putStringArray("labels", apps.map { it.second }.toTypedArray())
        }
    }

    fun list(packageName: String): Bundle {
        val permissions = runtimePermissions(packageName)
        return Bundle().apply {
            putStringArray("names", permissions.map { it.name }.toTypedArray())
            putStringArray("labels", permissions.map { it.loadLabel(packages).toString() }.toTypedArray())
            putIntArray("states", permissions.map {
                policies.getPermissionGrantState(admin, packageName, it.name)
            }.toIntArray())
            putBooleanArray("granted", permissions.map {
                packages.checkPermission(it.name, packageName) == PackageManager.PERMISSION_GRANTED
            }.toBooleanArray())
        }
    }

    fun set(packageName: String, name: String, state: Int): Boolean {
        require(state == DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT ||
            state == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED ||
            state == DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED)
        require(runtimePermissions(packageName).any { it.name == name }) { "Not a declared runtime permission" }
        return policies.setPermissionGrantState(admin, packageName, name, state) &&
            policies.getPermissionGrantState(admin, packageName, name) == state
    }

    private fun canManage(packageName: String) =
        packageName.isNotBlank() && packageName != context.packageName && packageName != "android"

    @Suppress("DEPRECATION")
    private fun runtimePermissions(packageName: String): List<PermissionInfo> {
        require(canManage(packageName))
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        val info: PackageInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packages.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                packages.getPackageInfo(packageName, flags)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            throw IllegalArgumentException("App is unavailable in the work profile", e)
        }
        require(info.applicationInfo?.let { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 } == true) {
            "App is unavailable in the work profile"
        }
        return info.requestedPermissions.orEmpty().distinct().mapNotNull { name ->
            try {
                packages.getPermissionInfo(name, 0).takeIf {
                    it.protection == PermissionInfo.PROTECTION_DANGEROUS
                }
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }.sortedBy { it.name }
    }
}
