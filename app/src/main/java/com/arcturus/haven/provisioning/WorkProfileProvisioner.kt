package com.arcturus.haven.provisioning

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.UserHandle
import com.arcturus.haven.receivers.HavenDeviceAdminReceiver
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Shizuku loads this binder in its ADB shell process. All operations have fixed arguments. */
class WorkProfileProvisioner(private val context: Context) : IWorkProfileProvisioner.Stub() {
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
                "Open HaveS in the primary Android user before provisioning"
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

            val profileOwner: ProfileInventory.Owner?
            if (existing == null) {
                check(0 !in existingOwners) { "The primary user already has an administrator" }
                stage = "create-profile"
                val output = command("pm", "create-user", "--profileOf", "0", "--managed", "HaveS")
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
                ProfilePreparation.confirm(
                    broadcastOutput = broadcast(user, ShizukuProfileReceiver.PREPARE),
                    prepareDirectly = {
                        verifyProfile(profile)
                        command(
                            "content", "call", "--user", user,
                            "--uri", "content://$packageName.work_profile_preparation",
                            "--method", ProfilePreparationProvider.METHOD_PREPARE,
                        )
                    },
                )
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
            // The parent still requires an authenticated probe from HaveS running as profile owner.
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

    private val watchLock = Any()
    private val columns = Regex("""\s+""")
    private val sequence = AtomicLong()
    private val transitions = mutableMapOf<Int, WorkBackgroundPolicy.Transition>()
    @Volatile private var watcher: java.lang.Process? = null

    @Synchronized
    override fun forceStopWorkApp(targetPackage: String): Boolean {
        checkCaller()
        if (!Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""").matches(targetPackage)
            || targetPackage == packageName) return false
        return try {
            val user = workUser().toString()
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

    override fun backgroundCapabilities(): Int {
        checkCaller()
        val user = try {
            workUser()
        } catch (e: WorkProfileCheckFailure) {
            return e.status
        }
        val inventory = safe<Map<String, Int>?>(null) { eligible(user) }
        if (inventory == null) return WorkBackgroundPolicy.INVENTORY_UNAVAILABLE
        val help = safe<String?>(null) {
            command(
                "am", "help", timeoutSeconds = 5, outputLimit = 128 * 1024,
                acceptsExit = WorkBackgroundPolicy::acceptsActivityHelpExit,
            )
        }
        return WorkBackgroundPolicy.capabilities(
            help,
            stateProbe = {
                safe<String?>(null) {
                    command("am", "get-uid-state", Process.myUid().toString(), timeoutSeconds = 4)
                }
            },
            freezerSupported = { Build.VERSION.SDK_INT >= 34 && safe(false, ::freezerEnabled) },
        )
    }

    @Synchronized
    override fun cleanLockedApps(
        all: Boolean, allow: List<String>, deny: List<String>, guard: IWorkActionGuard,
    ): IntArray {
        checkCaller()
        return safe(intArrayOf(-1, 0)) {
            val power = context.getSystemService(PowerManager::class.java)
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            fun stillLocked() = guard.canApply() && !power.isInteractive && keyguard.isKeyguardLocked
            if (!stillLocked()) return@safe intArrayOf(0, 0)
            val user = workUser()
            val inventory = eligible(user)
            val targets = WorkBackgroundPolicy.targets(inventory.keys, allow.toSet(), deny.toSet(), all)
            var applied = 0
            for (name in targets) {
                if (!stillLocked()) break
                val uid = inventory.getValue(name)
                if (safe(false) {
                    uidState(uid) in WorkBackgroundPolicy.lockStates &&
                        isInstalledAs(user, name, uid) && stillLocked() && stop(user, name)
                }) applied++
                if (Thread.currentThread().isInterrupted) break
            }
            intArrayOf(applied, targets.size)
        }
    }

    @Synchronized
    override fun watchBackground(packages: List<String>, observer: IWorkUidObserver): Boolean {
        checkCaller()
        synchronized(watchLock) {
            watcher?.destroyForcibly()
            watcher = null
            transitions.clear()
        }
        if (packages.isEmpty()) return true
        return safe(false) {
            val requested = packages.toHashSet()
            val targets = eligible(workUser()).filterKeys { it in requested }
                .entries.associate { it.value to it.key }
            if (targets.isEmpty()) return@safe false
            val process = ProcessBuilder("/system/bin/am", "watch-uids").redirectErrorStream(true).start()
            synchronized(watchLock) { watcher = process }
            Thread({
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.startsWith("Watching uid states") && watcher === process) observer.onReady()
                            val (uid, state) = WorkBackgroundPolicy.visibilityEvent(line) ?: return@forEach
                            val name = targets[uid] ?: return@forEach
                            val ticket = synchronized(watchLock) {
                                if (watcher !== process) return@synchronized null
                                val transition = transitions.getOrPut(uid) { WorkBackgroundPolicy.Transition() }
                                if (transition.observe(state, sequence::incrementAndGet)) transition.ticket else null
                            }
                            if (ticket != null) observer.onState(name, ticket)
                        }
                    }
                } catch (_: Exception) {
                    // Loss of the observer invalidates every outstanding action.
                } finally {
                    process.destroyForcibly()
                    val closed = synchronized(watchLock) {
                        if (watcher !== process) false else {
                            watcher = null
                            transitions.clear()
                            true
                        }
                    }
                    if (closed) safe(Unit) { observer.onClosed() }
                }
            }, "HaveS work UID observer").apply { isDaemon = true; start() }
            true
        }
    }

    @Synchronized
    override fun applyBackground(
        targetPackage: String, ticket: Long, cache: Boolean, guard: IWorkActionGuard,
    ): Boolean {
        checkCaller()
        return safe(false) {
            if (ticket <= 0 || !guard.canApply()) return@safe false
            val user = workUser()
            val uid = eligible(user)[targetPackage] ?: return@safe false
            val power = context.getSystemService(PowerManager::class.java)
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            fun allowed(): Boolean {
                if (!guard.canApply()) return false
                return power.isInteractive && !keyguard.isKeyguardLocked && synchronized(watchLock) {
                    watcher?.isAlive == true && transitions[uid]?.ticket == ticket
                }
            }
            if (!allowed()) return@safe false
            val state = uidState(uid)
            if (state !in WorkBackgroundPolicy.backgroundStates) return@safe false
            if (!cache) return@safe isInstalledAs(user, targetPackage, uid) && allowed() && stop(user, targetPackage)

            if (Build.VERSION.SDK_INT < 34 || state !in WorkBackgroundPolicy.cacheStates || !freezerEnabled()) {
                return@safe false
            }
            val processes = processes(uid, targetPackage)
            var applied = false
            for ((pid, name) in processes) {
                if (uidState(uid) !in WorkBackgroundPolicy.cacheStates ||
                    processes(uid, targetPackage)[pid] != name || !allowed()) break
                val output = command("am", "freeze", pid, timeoutSeconds = 4)
                if (output.lineSequence().none { it.startsWith("Freezing process $name ($pid) sticky=false") }) {
                    return@safe false
                }
                applied = true
            }
            applied
        }
    }

    private class WorkProfileCheckFailure(val status: Int) : IllegalStateException()

    private fun workUser(): Int {
        if (!safe(false) { command("am", "get-current-user", timeoutSeconds = 4).trim() == "0" }) {
            throw WorkProfileCheckFailure(WorkBackgroundPolicy.USER_CHECK_FAILED)
        }
        val users = safe<List<ProfileInventory.User>?>(null) { readUsers(timeoutSeconds = 4) }
            ?: throw WorkProfileCheckFailure(WorkBackgroundPolicy.USER_LIST_UNAVAILABLE)
        val profile = users.singleOrNull { it.isManagedProfile && it.parentId == 0 }
        if (profile == null || profile.id <= 0 || profile.isUnavailable) {
            throw WorkProfileCheckFailure(WorkBackgroundPolicy.PROFILE_UNAVAILABLE)
        }
        val owners = safe<Map<Int, ProfileInventory.Owner>?>(null) { readOwners(timeoutSeconds = 4) }
            ?: throw WorkProfileCheckFailure(WorkBackgroundPolicy.OWNER_LIST_UNAVAILABLE)
        if (owners[profile.id]?.let(::isHavenOwner) != true) {
            throw WorkProfileCheckFailure(WorkBackgroundPolicy.OWNER_NOT_HAVES)
        }
        return profile.id
    }

    private fun eligible(user: Int): Map<String, Int> = WorkBackgroundPolicy.inventory(
        user, packageName,
        command("pm", "list", "packages", "-U", "--user", user.toString(), timeoutSeconds = 5, outputLimit = 512 * 1024),
        command("pm", "list", "packages", "-U", "--user", user.toString(), "-3", timeoutSeconds = 5, outputLimit = 512 * 1024),
    )

    private fun uidState(uid: Int): String? = WorkBackgroundPolicy.uidState(
        command("am", "get-uid-state", uid.toString(), timeoutSeconds = 4),
    )

    private fun isInstalledAs(user: Int, target: String, uid: Int) =
        command("pm", "list", "packages", "-U", "-3", "--user", user.toString(), target, timeoutSeconds = 4)
            .lineSequence().any { it.trim() == "package:$target uid:$uid" }

    private fun stop(user: Int, target: String) =
        command("am", "force-stop", "--user", user.toString(), target, timeoutSeconds = 5).isBlank()

    private fun freezerEnabled() =
        command("dumpsys", "activity", "settings", timeoutSeconds = 5, outputLimit = 128 * 1024)
            .lineSequence().any { it.trim() == "use_freezer=true" }

    private fun processes(uid: Int, target: String): Map<String, String> =
        command("ps", "-A", "-o", "UID,PID,NAME", timeoutSeconds = 4, outputLimit = 512 * 1024)
            .lineSequence().map { it.trim().split(columns, limit = 3) }
            .filter { it.size == 3 && it[0].toIntOrNull() == uid && (it[1].toIntOrNull() ?: 0) > 0 }
            .filter { it[2] == target || it[2].startsWith("$target:") }
            .associate { it[1] to it[2] }

    private fun <T> safe(fallback: T, action: () -> T): T = try {
        action()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        fallback
    } catch (_: Exception) {
        fallback
    }

    override fun destroy() {
        check(Binder.getCallingUid() == appUid || Binder.getCallingUid() == Process.myUid()) {
            "Unexpected provisioning service caller"
        }
        watcher?.destroyForcibly()
        kotlin.system.exitProcess(0)
    }

    private fun checkCaller() {
        if (Binder.getCallingUid() != appUid || Process.myUid() != 2000 ||
            UserHandle.getUserHandleForUid(appUid) != UserHandle.getUserHandleForUid(0)) {
            throw SecurityException("Shizuku provisioning requires HaveS in the primary user and Shizuku started by ADB")
        }
    }

    private fun readUsers(timeoutSeconds: Long = 25): List<ProfileInventory.User> {
        val verbose = try {
            ProfileInventory.parseUsers(command("cmd", "user", "list", "-v", "--all", timeoutSeconds = timeoutSeconds))
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
        if (verbose != null && verbose.none(ProfileInventory.User::needsDiagnostics)) return verbose

        val summary = command("pm", "list", "users", timeoutSeconds = timeoutSeconds)
        val dump = command("dumpsys", "user", timeoutSeconds = timeoutSeconds, outputLimit = 512 * 1024)
        return ProfileInventory.parseUserDump(summary, dump).also { users ->
            check(users.none(ProfileInventory.User::needsDiagnostics)) {
                "Android did not identify the type or parent of a profile"
            }
        }
    }

    private fun verifyProfile(id: Int) {
        check(id > 0 && readUsers().any { it.id == id && it.isManagedProfile && it.parentId == 0 && !it.isUnavailable }) {
            "Android could not verify the managed profile for the primary user"
        }
    }

    private fun readOwners(timeoutSeconds: Long = 25) =
        ProfileInventory.parseOwners(command("dpm", "list-owners", timeoutSeconds = timeoutSeconds))

    private fun readOwnersWithRetry(): Map<Int, ProfileInventory.Owner> {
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

    private fun isHavenOwner(owner: ProfileInventory.Owner) =
        owner.isProfileOwner && ComponentName.unflattenFromString(owner.component) == admin

    private fun broadcast(user: String, action: String) = command(
        "am", "broadcast", "--user", user, "-f", "0x20", "-a", action, "-n", receiver.flattenToString(),
    )

    private fun command(executable: String, vararg args: String, timeoutSeconds: Long = 25,
                        outputLimit: Int = 48 * 1024, acceptsExit: (Int) -> Boolean = { it == 0 }): String {
        val process = ProcessBuilder("/system/bin/$executable", *args).redirectErrorStream(true).start()
        val output = ByteArrayOutputStream()
        var truncated = false
        val reader = Thread {
            runCatching {
                process.inputStream.use { input ->
                    val chunk = ByteArray(2048)
                    var read = input.read(chunk)
                    while (read >= 0) {
                        val available = (outputLimit - output.size()).coerceAtLeast(0)
                        if (read > available) truncated = true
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
            check(!truncated) { "Android command output exceeded its limit" }
            val text = output.toString(Charsets.UTF_8.name())
            check(acceptsExit(process.exitValue())) { text.trim().ifEmpty { "Android returned exit code ${process.exitValue()}" } }
            return text
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
