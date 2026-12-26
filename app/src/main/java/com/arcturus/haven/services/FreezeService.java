package com.arcturus.haven.services;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.arcturus.haven.R;
import com.arcturus.haven.util.SettingsManager;
import com.arcturus.haven.util.Utility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keeps work apps launched with auto-freeze queued until the work profile can hide them. */
public class FreezeService extends Service {
    private static final String ACTION_FREEZE_NOW = "com.arcturus.haven.action.FREEZE_QUEUED_APPS";
    private static final String EXTRA_PACKAGE = "package";
    private static final long APP_INACTIVE_TIMEOUT = 1000;
    private static final int NOTIFICATION_ID = 0xe49c0;
    private static final Set<String> pending = new LinkedHashSet<>();

    private AlarmManager alarms;
    private PowerManager power;
    private Map<String, UsageStats> lockUsage = Collections.emptyMap();
    private long lockTime;
    private boolean screenOff;
    private boolean observingScreen;
    private boolean foreground;
    private final AlarmManager.OnAlarmListener freezeOnLock = () -> {
        if (screenOff) freezeQueued(false);
    };

    public static void enqueue(Context context, String app) {
        try {
            ContextCompat.startForegroundService(context, new Intent(context, FreezeService.class)
                    .putExtra(EXTRA_PACKAGE, app));
        } catch (IllegalStateException | SecurityException e) {
            Log.w("Haven", "Could not start the work profile auto-freeze service", e);
            Toast.makeText(context, context.getString(R.string.freeze_state_failed, app), Toast.LENGTH_SHORT).show();
        }
    }

    public static synchronized void removeFromQueue(String app) {
        pending.remove(app);
    }

    public static synchronized void clearQueue() {
        pending.clear();
    }

    public static synchronized boolean hasPendingAppToFreeze() {
        return !pending.isEmpty();
    }

    private static synchronized void queueApp(String app) {
        pending.add(app);
    }

    private static synchronized List<String> queuedApps() {
        return new ArrayList<>(pending);
    }

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                screenOff = false;
                alarms.cancel(freezeOnLock);
                return;
            }
            if (!Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) return;
            screenOff = true;
            lockTime = System.currentTimeMillis();
            lockUsage = Collections.emptyMap();
            if (SettingsManager.getInstance().getSkipForegroundEnabled()
                    && Utility.checkUsageStatsPermission(FreezeService.this)) {
                UsageStatsManager usage = getSystemService(UsageStatsManager.class);
                if (usage != null) {
                    try {
                        Map<String, UsageStats> result = usage.queryAndAggregateUsageStats(
                                lockTime - APP_INACTIVE_TIMEOUT, lockTime);
                        if (result != null) lockUsage = result;
                    } catch (SecurityException e) {
                        Log.w("Haven", "Work profile usage access was revoked", e);
                    }
                }
            }

            long delay = Math.max(0, SettingsManager.getInstance().getAutoFreezeDelay()) * 1000L;
            if (delay == 0) {
                freezeQueued(false);
                return;
            }
            long at = SystemClock.elapsedRealtime() + delay;
            try {
                alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "Haven auto-freeze",
                        freezeOnLock, null);
            } catch (SecurityException e) {
                alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, "Haven auto-freeze",
                        freezeOnLock, null);
            }
        }
    };

    private static synchronized void freezeIfQueued(Context context, String app) {
        if (pending.contains(app) && Utility.setWorkAppHidden(context, app, true)) pending.remove(app);
    }

    private void freezeQueued(boolean manual) {
        for (String app : queuedApps()) {
            if (!manual && (power.isInteractive() || !SettingsManager.getInstance().getAutoFreezeServiceEnabled())) break;
            if (!Utility.isRemovableApp(this, app)) {
                removeFromQueue(app);
                continue;
            }
            UsageStats stats = lockUsage.get(app);
            if (!manual && stats != null && lockTime - stats.getLastTimeUsed() <= APP_INACTIVE_TIMEOUT
                    && stats.getTotalTimeInForeground() >= APP_INACTIVE_TIMEOUT) {
                continue;
            }
            freezeIfQueued(this, app);
        }
        if (!hasPendingAppToFreeze()) stopSelf();
        else if (manual) Toast.makeText(this, R.string.freeze_all_partial, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (!Utility.isHavenManagedProfile(this)) return;
        alarms = getSystemService(AlarmManager.class);
        power = getSystemService(PowerManager.class);
        IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        screen.addAction(Intent.ACTION_SCREEN_ON);
        ContextCompat.registerReceiver(this, screenReceiver, screen, ContextCompat.RECEIVER_NOT_EXPORTED);
        observingScreen = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!observingScreen || intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        try {
            if (!foreground) {
                startForeground(NOTIFICATION_ID, freezeNotification());
                foreground = true;
            }
        } catch (IllegalStateException | SecurityException e) {
            Log.w("Haven", "Work profile rejected the auto-freeze foreground service", e);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_FREEZE_NOW.equals(intent.getAction())) {
            freezeQueued(true);
        } else {
            String app = intent.getStringExtra(EXTRA_PACKAGE);
            if (Utility.isRemovableApp(this, app)) queueApp(app);
            if (!hasPendingAppToFreeze()) stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (observingScreen) {
            alarms.cancel(freezeOnLock);
            unregisterReceiver(screenReceiver);
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification freezeNotification() {
        Notification notification = Utility.buildNotification(this,
                getString(R.string.service_auto_freeze_title),
                getString(R.string.service_auto_freeze_title),
                getString(R.string.service_auto_freeze_desc),
                R.drawable.ic_lock_open_white_24dp);
        Intent freeze = new Intent(this, FreezeService.class).setAction(ACTION_FREEZE_NOW);
        notification.actions = new Notification.Action[] {
                new Notification.Action.Builder(
                        null, getString(R.string.service_auto_freeze_now),
                        PendingIntent.getService(this, 0, freeze, PendingIntent.FLAG_IMMUTABLE)).build()
        };
        return notification;
    }
}
