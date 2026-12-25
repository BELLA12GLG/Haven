package com.arcturus.haven.provisioning

import android.content.ComponentName
import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import com.arcturus.haven.receivers.HavenDeviceAdminReceiver
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Shizuku loads this binder in its ADB shell process. All operations have fixed arguments. */
class WorkProfileProvisioner(context: Context) : IWorkProfileProvisioner.Stub() {
    private val appUid = context.applicationInfo.uid
    private val packageName = context.packageName
    private val admin = ComponentName(packageName, HavenDeviceAdminReceiver::class.java.name)
    private val receiver = ComponentName(packageName, ShizukuProfileReceiver::class.java.name)

    @Synchronized
    override fun provision(): Bundle {
        checkCaller()
        var stage = "verify-parent"
        var created = false
        var profile = -1
        fun result(ok: Boolean, detail: String) = Bundle().apply {
            putBoolean("ok", ok)
            putBoolean("created", created)
            putInt("profile", profile)
            putString("stage", stage)
            putString("detail", detail.take(600))
        }
        try {
            check(command("am", "get-current-user").trim() == "0") {
                "Open Haven in the primary Android user before provisioning"
            }
            stage = "inspect-users"
            val users = readUsers()
            check(users.none { it.isManagedProfile && it.parentId == null }) {
                "Android did not identify the parent of a managed profile"
            }
            val candidates = users.filter { it.isManagedProfile && it.parentId == 0 }
            check(candidates.size <= 1) { "Multiple managed profiles for the primary user" }
            val existing = candidates.singleOrNull()
            stage = "inspect-owners"
            val existingOwners = readOwnersWithRetry()

            val profileOwner: String?
            if (existing == null) {
                check(0 !in existingOwners) { "The primary user already has an administrator" }
                stage = "create-profile"
                val output = command("pm", "create-user", "--profileOf", "0", "--managed", "Haven")
                profile = checkNotNull(Regex("""(?m)^Success: created user id (\d+)\s*$""")
                    .find(output)?.groupValues?.get(1)?.toIntOrNull()) {
                    "Android did not report the newly created profile ID"
                }
                created = true
                verifyProfile(profile)
                profileOwner = readOwnersWithRetry()[profile]
                check(profileOwner == null) { "The new profile already has a policy owner" }
            } else {
                profile = existing.id
                check(!existing.isUnavailable) { "Android reports an incomplete or unavailable profile" }
                profileOwner = existingOwners[profile]
                check(profileOwner == null || isHavenOwner(profileOwner)) {
                    "The existing profile belongs to another administrator"
                }
                check(profileOwner != null || 0 !in existingOwners) {
                    "The primary user already has an administrator"
                }
            }

            val user = profile.toString()
            stage = "start-profile"
            verifyProfile(profile)
            val start = command("am", "start-user", "-w", user)
            check(start.contains("Success") && !start.contains("Error:")) { start.trim() }

            var ownerDetail = ""
            if (profileOwner == null) {
                stage = "install-haven"
                verifyProfile(profile)
                command("pm", "install-existing", "--user", user, packageName)
                stage = "prepare-profile"
                requireBroadcastSuccess(broadcast(user, ShizukuProfileReceiver.PREPARE))
                stage = "assign-profile-owner"
                verifyProfile(profile)
                val assignment = ProfileOwnerAssignment.assign(
                    readOwner = {
                        val owners = readOwners(timeoutSeconds = 3)
                        check(0 !in owners) { "The primary user already has an administrator" }
                        owners[profile]
                    },
                    isExpectedOwner = ::isHavenOwner,
                    assignOwner = {
                        verifyProfile(profile)
                        val owners = readOwners(timeoutSeconds = 3)
                        check(0 !in owners) { "The primary user already has an administrator" }
                        val owner = owners[profile]
                        check(owner == null || isHavenOwner(owner)) {
                            "The work profile belongs to another administrator"
                        }
                        if (owner == null) {
                            command("dpm", "set-profile-owner", "--user", user, admin.flattenToString())
                        }
                    },
                    pause = { Thread.sleep(400) },
                )
                ownerDetail = assignment.detail
                if (assignment.confirmed) stage = "finish-profile"
            } else {
                stage = "finish-profile"
            }
            verifyProfile(profile)
            // On recent Android versions assigning the owner can disable shell access in the
            // work profile. The system owner-changed broadcast also finishes a prepared profile.
            val finalization = runCatching { broadcast(user, ShizukuProfileReceiver.FINISH) }
            // The parent still requires an authenticated probe from Haven running as profile owner.
            val detail = finalization.fold({ it.trim() }, { it.message.orEmpty() })
            return result(true, listOf(ownerDetail, detail).filter(String::isNotBlank).joinToString("\n"))
        } catch (e: IOException) {
            return result(false, e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            return result(false, e.message ?: "Unrecognized Android profile or owner list")
        } catch (e: IllegalStateException) {
            return result(false, e.message.orEmpty())
        } catch (e: SecurityException) {
            return result(false, e.message.orEmpty())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return result(false, "The provisioning operation was interrupted")
        }
    }

    @Synchronized
    override fun forceStopWorkApp(targetPackage: String): Boolean {
        checkCaller()
        if (!Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""").matches(targetPackage)
            || targetPackage == packageName) return false
        return try {
            check(command("am", "get-current-user", timeoutSeconds = 4).trim() == "0")
            val profile = readUsers(timeoutSeconds = 4).single { it.isManagedProfile && it.parentId == 0 && !it.isUnavailable }
            val owner = readOwners(timeoutSeconds = 4)[profile.id]
            check(owner != null && isHavenOwner(owner))
            val user = profile.id.toString()
            val thirdPartyApps = command("pm", "list", "packages", "-3", "--user", user,
                targetPackage, timeoutSeconds = 5)
            check(thirdPartyApps.lineSequence().any { it.trim() == "package:$targetPackage" })
            command("am", "force-stop", "--user", user, targetPackage, timeoutSeconds = 5).isBlank()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        }
    }

    override fun destroy() {
        check(Binder.getCallingUid() == appUid || Binder.getCallingUid() == Process.myUid()) {
            "Unexpected provisioning service caller"
        }
        kotlin.system.exitProcess(0)
    }

    private fun checkCaller() {
        if (Binder.getCallingUid() != appUid || Process.myUid() != 2000 ||
            UserHandle.getUserHandleForUid(appUid) != UserHandle.getUserHandleForUid(0)) {
            throw SecurityException("Shizuku provisioning requires Haven in the primary user and Shizuku started by ADB")
        }
    }

    private fun readUsers(timeoutSeconds: Long = 25): List<ProfileInventory.User> {
        try {
            return ProfileInventory.parseUsers(command("cmd", "user", "list", "-v", "--all", timeoutSeconds = timeoutSeconds))
        } catch (_: IllegalArgumentException) {
            // Some vendor shells print a compact user list even when verbose output is requested.
        } catch (_: IllegalStateException) {
            // If the verbose option is unavailable, require compatible read-only diagnostics.
        }
        val summary = command("pm", "list", "users", timeoutSeconds = timeoutSeconds)
        return ProfileInventory.parseUserDump(summary, command("dumpsys", "user", timeoutSeconds = timeoutSeconds))
    }

    private fun verifyProfile(id: Int) {
        check(id > 0 && readUsers().any { it.id == id && it.isManagedProfile && it.parentId == 0 && !it.isUnavailable }) {
            "Android could not verify the managed profile for the primary user"
        }
    }

    private fun readOwners(timeoutSeconds: Long = 25) =
        ProfileInventory.parseOwners(command("dpm", "list-owners", timeoutSeconds = timeoutSeconds))

    private fun readOwnersWithRetry(): Map<Int, String> {
        repeat(2) {
            try {
                return readOwners(timeoutSeconds = 4)
            } catch (_: IOException) {
                Thread.sleep(400)
            } catch (_: IllegalArgumentException) {
                Thread.sleep(400)
            } catch (_: IllegalStateException) {
                Thread.sleep(400)
            } catch (_: SecurityException) {
                Thread.sleep(400)
            }
        }
        return readOwners(timeoutSeconds = 4)
    }

    private fun isHavenOwner(owner: String) = ComponentName.unflattenFromString(owner) == admin

    private fun broadcast(user: String, action: String) = command(
        "am", "broadcast", "--user", user, "-f", "0x20", "-a", action, "-n", receiver.flattenToString(),
    )

    private fun requireBroadcastSuccess(output: String) {
        check(Regex("""Broadcast completed: result=-1(?:,|\s|$)""").containsMatchIn(output)) {
            output.trim().ifEmpty { "The work-profile receiver did not confirm initialization" }
        }
    }

    private fun command(executable: String, vararg args: String, timeoutSeconds: Long = 25): String {
        val process = ProcessBuilder("/system/bin/$executable", *args).redirectErrorStream(true).start()
        val output = ByteArrayOutputStream()
        val reader = Thread {
            runCatching {
                process.inputStream.use { input ->
                    val chunk = ByteArray(2048)
                    var read = input.read(chunk)
                    while (read >= 0) {
                        val available = (48 * 1024 - output.size()).coerceAtLeast(0)
                        if (available > 0) output.write(chunk, 0, read.coerceAtMost(available))
                        read = input.read(chunk)
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            check(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) { "Android command timed out" }
            reader.join(2000)
            check(!reader.isAlive) { "Android command output did not close" }
            val text = output.toString(Charsets.UTF_8.name())
            check(process.exitValue() == 0) { text.trim().ifEmpty { "Android returned exit code ${process.exitValue()}" } }
            return text
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
