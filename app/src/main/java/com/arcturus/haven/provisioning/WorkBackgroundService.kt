package com.arcturus.haven.provisioning

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.MutableLiveData
import com.arcturus.haven.R
import com.arcturus.haven.util.Utility
import rikka.shizuku.Shizuku
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal class WorkBackgroundStore(context: Context) {
    val preferences: SharedPreferences = context.getSharedPreferences("work_background", Context.MODE_PRIVATE)
    val enabled get() = preferences.getBoolean("enabled", false)
    val cache get() = preferences.getBoolean("cache", false)
    val delay get() = preferences.getInt("delay", 30).coerceIn(5, 300)
    val lock get() = preferences.getBoolean("lock", false)
    val all get() = preferences.getBoolean("all", false)
    val background get() = names("background")
    val backgroundTargets get() = WorkBackgroundPolicy.backgroundTargets(background, allow)
    val allow get() = names("allow")
    val deny get() = names("deny")

    private fun names(key: String): Set<String> = preferences.getStringSet(key, emptySet()).orEmpty().toSet()
}

class WorkBackgroundService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val scheduled = mutableMapOf<String, Runnable>()
    private val tickets = ConcurrentHashMap<String, Long>()
    private lateinit var store: WorkBackgroundStore
    private lateinit var power: PowerManager
    private lateinit var keyguard: KeyguardManager
    private lateinit var args: Shizuku.UserServiceArgs
    private var lockWake: PowerManager.WakeLock? = null
    private var launcherApps: LauncherApps? = null
    private var registered = false
    private var bound = false
    private var capabilities = 0
    private var lockDeadline = 0L
    private var watched = emptySet<String>()
    @Volatile private var shell: IWorkProfileProvisioner? = null
    @Volatile private var active = false
    @Volatile private var backgroundRevision = 0L
    @Volatile private var lockRevision = 0L
    private var watchReady = false

    private val connectTimeout = Runnable { fail(R.string.work_background_connection_timeout) }
    private val capabilityTimeout = Runnable { fail(R.string.work_background_checks_timeout) }
    private val watchTimeout = Runnable {
        if (active) {
            watchReady = false
            clearBackgroundActions()
            if (watched.isEmpty()) showIdleRules()
            else state.value = Status(R.string.work_background_watch_unavailable,
                capabilities and WorkBackgroundPolicy.CACHE.inv())
        }
    }
    private val permissionCheck = object : Runnable {
        override fun run() {
            if (!active) return
            val access = ShizukuAppStop.availability()
            if (access != ShizukuAppStop.Availability.READY) fail(access.message)
            else main.postDelayed(this, 10_000)
        }
    }
    private val death = Shizuku.OnBinderDeadListener { main.post { if (active) fail(R.string.work_background_shizuku_not_running) } }
    private val updatePackages = Runnable {
        if (active && store.backgroundTargets.isNotEmpty()) observe()
    }
    private val packagesChanged = object : LauncherApps.Callback() {
        private fun refresh(user: UserHandle) {
            if (user == Process.myUserHandle()) return
            main.removeCallbacks(updatePackages)
            main.postDelayed(updatePackages, 500)
        }
        override fun onPackageAdded(packageName: String, user: UserHandle) = refresh(user)
        override fun onPackageRemoved(packageName: String, user: UserHandle) = refresh(user)
        override fun onPackageChanged(packageName: String, user: UserHandle) = refresh(user)
        override fun onPackagesAvailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = refresh(user)
        override fun onPackagesUnavailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = refresh(user)
    }
    private val rulesChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!active) return@OnSharedPreferenceChangeListener
        if (!store.enabled) {
            clearBackgroundActions()
            stopLockCheck()
            stopSelf()
            return@OnSharedPreferenceChangeListener
        }
        when (key) {
            "background", "allow" -> {
                if (key == "allow") stopLockCheck()
                if (store.backgroundTargets != watched) observe()
            }
            "cache", "delay" -> reschedulePending()
            "lock" -> {
                stopLockCheck()
                if (capabilities and WorkBackgroundPolicy.STOP != 0 && watched.isEmpty()) showIdleRules()
            }
            "all", "deny" -> stopLockCheck()
        }
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            clearBackgroundActions()
            stopLockCheck()
            if (intent.action != Intent.ACTION_SCREEN_OFF || !active || !store.lock) return
            if (!store.all && (store.deny - store.allow).isEmpty()) {
                result.value = Result(0, 0)
                return
            }
            lockDeadline = SystemClock.elapsedRealtime() + LOCK_TIMEOUT
            lockWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Haven:WorkLock").apply {
                acquire(LOCK_TIMEOUT)
            }
            main.post(checkLock)
        }
    }
    private val checkLock = object : Runnable {
        override fun run() {
            if (!active || power.isInteractive || !store.lock ||
                SystemClock.elapsedRealtime() >= lockDeadline) {
                stopLockCheck()
                return
            }
            val service = shell
            if (keyguard.isKeyguardLocked && service != null && capabilities and WorkBackgroundPolicy.STOP != 0) {
                val revision = lockRevision
                val deadline = lockDeadline
                val allow = store.allow
                val deny = store.deny
                val all = store.all
                worker.execute {
                    val guard = object : IWorkActionGuard.Stub() {
                        override fun canApply() = SystemClock.elapsedRealtime() < deadline &&
                            lockRevision == revision && valid(service) && store.lock && store.all == all &&
                            store.allow == allow && store.deny == deny &&
                            !power.isInteractive && keyguard.isKeyguardLocked
                    }
                    val counts = runCatching {
                        service.cleanLockedApps(all, allow.toList(), deny.toList(), guard)
                    }.getOrNull()
                    main.post {
                        if (active && lockRevision == revision) {
                            result.value = Result(counts?.getOrNull(0) ?: -1, counts?.getOrNull(1) ?: 0)
                            stopLockCheck()
                        }
                    }
                }
            } else main.postDelayed(this, 1_000)
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!active) return
            val service = IWorkProfileProvisioner.Stub.asInterface(binder)
            shell = service
            main.removeCallbacks(connectTimeout)
            main.removeCallbacks(capabilityTimeout)
            main.postDelayed(capabilityTimeout, 50_000)
            worker.execute {
                val supported = runCatching { service.backgroundCapabilities() }.getOrNull()
                main.post {
                    if (!active || shell !== service) return@post
                    main.removeCallbacks(capabilityTimeout)
                    when {
                        supported == null -> fail(R.string.work_background_connection_failed)
                        supported == WorkBackgroundPolicy.PROFILE_UNAVAILABLE ->
                            fail(R.string.work_background_profile_unavailable)
                        supported == WorkBackgroundPolicy.USER_CHECK_FAILED ->
                            fail(R.string.work_background_user_check_failed)
                        supported == WorkBackgroundPolicy.USER_LIST_UNAVAILABLE ->
                            fail(R.string.work_background_user_list_unavailable)
                        supported == WorkBackgroundPolicy.OWNER_LIST_UNAVAILABLE ->
                            fail(R.string.work_background_owner_list_unavailable)
                        supported == WorkBackgroundPolicy.OWNER_NOT_HAVES ->
                            fail(R.string.work_background_owner_not_haves)
                        supported == WorkBackgroundPolicy.INVENTORY_UNAVAILABLE ->
                            fail(R.string.work_background_inventory_unavailable)
                        supported == WorkBackgroundPolicy.ACTIVITY_HELP_UNAVAILABLE ->
                            fail(R.string.work_background_activity_help_unavailable)
                        supported == WorkBackgroundPolicy.UID_QUERY_FAILED ->
                            fail(R.string.work_background_uid_query_failed)
                        supported == WorkBackgroundPolicy.UID_OUTPUT_INVALID ->
                            fail(R.string.work_background_uid_output_invalid)
                        supported <= 0 || supported and WorkBackgroundPolicy.STOP == 0 ->
                            fail(R.string.work_background_commands_unavailable)
                        else -> {
                            capabilities = supported
                            observe()
                        }
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (active) fail(R.string.work_background_connection_failed)
        }
        override fun onBindingDied(name: ComponentName) {
            if (active) fail(R.string.work_background_connection_failed)
        }
        override fun onNullBinding(name: ComponentName) {
            if (active) fail(R.string.work_background_connection_failed)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        store = WorkBackgroundStore(this)
        if (intent?.action == ACTION_STOP) {
            store.preferences.edit { putBoolean("enabled", false) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY
        if (!store.enabled) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (Utility.isHavenManagedProfile(this)) {
            fail(R.string.work_background_primary_required)
            return START_NOT_STICKY
        }
        val access = ShizukuAppStop.availability()
        if (access != ShizukuAppStop.Availability.READY) {
            fail(access.message)
            return START_NOT_STICKY
        }
        power = getSystemService(PowerManager::class.java)
        keyguard = getSystemService(KeyguardManager::class.java)
        try {
            startForeground(NOTIFICATION, notification())
        } catch (_: RuntimeException) {
            fail(R.string.work_background_start_failed)
            return START_NOT_STICKY
        }
        try {
            ContextCompat.registerReceiver(this, screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            active = true
            result.value = null
            state.value = Status(R.string.work_background_connecting)
            store.preferences.registerOnSharedPreferenceChangeListener(rulesChanged)
            Shizuku.addBinderDeadListener(death)
            launcherApps = runCatching {
                getSystemService(LauncherApps::class.java)?.also { it.registerCallback(packagesChanged, main) }
            }.getOrNull()
            args = Shizuku.UserServiceArgs(ComponentName(this, WorkProfileProvisioner::class.java))
                .tag("haven-background").daemon(false).processNameSuffix("work_background").version(5)
            bound = true
            main.postDelayed(connectTimeout, 20_000)
            Shizuku.bindUserService(args, connection)
            main.postDelayed(permissionCheck, 10_000)
        } catch (_: RuntimeException) {
            fail(R.string.work_background_connection_failed)
        }
        return START_NOT_STICKY
    }

    private fun observe() {
        val service = shell ?: return
        if (capabilities and WorkBackgroundPolicy.STOP == 0) return
        clearBackgroundActions()
        watchReady = false
        val targets = store.backgroundTargets
        watched = targets
        main.removeCallbacks(watchTimeout)
        val watchSupported = capabilities and WorkBackgroundPolicy.WATCH != 0
        if (!watchSupported) {
            if (targets.isEmpty()) showIdleRules()
            else state.value = Status(R.string.work_background_watch_unavailable, capabilities)
            return
        }
        // An observer instance becomes stale whenever the selected package set changes.
        val observer = object : IWorkUidObserver.Stub() {
            override fun onReady() {
                main.post {
                    if (active && currentObserver === this) {
                        main.removeCallbacks(watchTimeout)
                        watchReady = true
                        state.value = Status(R.string.work_background_active, capabilities)
                    }
                }
            }

            override fun onState(packageName: String, ticket: Long) {
                main.post {
                    if (active && watchReady && currentObserver === this) schedule(packageName, ticket)
                }
            }

            override fun onClosed() {
                main.post {
                    if (active && currentObserver === this) {
                        main.removeCallbacks(watchTimeout)
                        watchTimeout.run()
                    }
                }
            }
        }
        currentObserver = observer
        if (targets.isEmpty()) showIdleRules()
        else {
            state.value = Status(R.string.work_background_connecting, capabilities)
            main.postDelayed(watchTimeout, 30_000)
        }
        worker.execute {
            val ok = runCatching { service.watchBackground(targets.toList(), observer) }.getOrDefault(false)
            if (!ok) main.post {
                if (active && currentObserver === observer) {
                    main.removeCallbacks(watchTimeout)
                    watchTimeout.run()
                }
            }
        }
    }

    private fun showIdleRules() {
        state.value = Status(if (store.lock) R.string.work_background_lock_only
            else R.string.work_background_no_rules, capabilities)
    }

    private var currentObserver: IWorkUidObserver? = null

    private fun schedule(name: String, ticket: Long) {
        scheduled.remove(name)?.let(main::removeCallbacks)
        if (ticket == 0L || !power.isInteractive || keyguard.isKeyguardLocked || name !in store.backgroundTargets) {
            tickets.remove(name)
            return
        }
        val service = shell ?: return
        val cache = store.cache
        val delay = store.delay
        if (cache && capabilities and WorkBackgroundPolicy.CACHE == 0) {
            tickets.remove(name)
            return
        }
        tickets[name] = ticket
        val revision = backgroundRevision
        val task = Runnable {
            scheduled.remove(name)
            worker.execute {
                try {
                    val guard = object : IWorkActionGuard.Stub() {
                        override fun canApply() = tickets[name] == ticket && backgroundRevision == revision &&
                            valid(service) && name in store.backgroundTargets && store.cache == cache &&
                            store.delay == delay && power.isInteractive && !keyguard.isKeyguardLocked
                    }
                    if (guard.canApply()) {
                        val applied = runCatching { service.applyBackground(name, ticket, cache, guard) }.getOrDefault(false)
                        if (!applied) Log.d("Haven", "A background rule did not apply")
                    }
                } finally {
                    tickets.remove(name, ticket)
                }
            }
        }
        scheduled[name] = task
        main.postDelayed(task, delay * 1000L)
    }

    private fun valid(service: IWorkProfileProvisioner) =
        active && shell === service && store.enabled && ShizukuAppStop.isAvailable()

    private fun reschedulePending() {
        backgroundRevision++
        val pending = scheduled.keys.mapNotNull { name -> tickets[name]?.let { name to it } }
        pending.forEach { (name, ticket) -> schedule(name, ticket) }
    }

    private fun clearBackgroundActions() {
        backgroundRevision++
        tickets.clear()
        scheduled.values.forEach(main::removeCallbacks)
        scheduled.clear()
    }

    private fun stopLockCheck() {
        lockRevision++
        main.removeCallbacks(checkLock)
        lockWake?.let { wake -> if (wake.isHeld) runCatching { wake.release() } }
        lockWake = null
        lockDeadline = 0
    }

    private fun fail(message: Int) {
        active = false
        main.removeCallbacks(connectTimeout)
        main.removeCallbacks(capabilityTimeout)
        store.preferences.edit { putBoolean("enabled", false) }
        state.value = Status(message)
        stopSelf()
    }

    override fun onDestroy() {
        active = false
        shell = null
        clearBackgroundActions()
        stopLockCheck()
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        if (registered) unregisterReceiver(screen)
        if (::store.isInitialized) store.preferences.unregisterOnSharedPreferenceChangeListener(rulesChanged)
        Shizuku.removeBinderDeadListener(death)
        launcherApps?.unregisterCallback(packagesChanged)
        if (bound) runCatching { Shizuku.unbindUserService(args, connection, true) }
        if (state.value?.running == true) state.value = Status(R.string.work_background_inactive)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, WorkBackgroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Utility.buildNotification(this, getString(R.string.work_background),
            getString(R.string.work_background), getString(R.string.work_background_active),
            R.drawable.ic_lock_open_white_24dp).apply {
            flags = flags or Notification.FLAG_ONGOING_EVENT
            actions = arrayOf(Notification.Action.Builder(null, getString(R.string.work_background_stop), stop).build())
        }
    }

    internal data class Status(val message: Int, val capabilities: Int = 0) {
        val running get() = when (message) {
            R.string.work_background_connecting, R.string.work_background_active,
            R.string.work_background_watch_unavailable, R.string.work_background_lock_only,
            R.string.work_background_no_rules -> true
            else -> false
        }
    }
    internal data class Result(val applied: Int, val candidates: Int)

    companion object {
        private const val NOTIFICATION = 0xe49c1
        private const val ACTION_STOP = "com.arcturus.haven.action.STOP_WORK_BACKGROUND"
        private const val LOCK_TIMEOUT = 60_000L
        internal val state = MutableLiveData(Status(R.string.work_background_inactive))
        internal val result = MutableLiveData<Result?>()
    }
}
