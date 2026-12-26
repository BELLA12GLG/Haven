package com.arcturus.haven.ui;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

import com.arcturus.haven.HavenApplication;
import com.arcturus.haven.util.AuthenticationUtility;
import com.arcturus.haven.util.Utility;

/** Returns readiness or a service binder to a caller across the profile boundary. */
public class WorkProfileProbeActivity extends ComponentActivity {
    public static final String TRY_START_SERVICE = "com.arcturus.haven.action.TRY_START_SERVICE";
    public static final String START_SERVICE = "com.arcturus.haven.action.START_SERVICE";
    static final String EXTRA_FAILURE = "com.arcturus.haven.extra.WORK_BRIDGE_FAILURE";
    private static final String STATE_WAITING_FOR_NOTIFICATION = "waiting_for_work_notification";
    private static boolean sRequestedNotificationPermission;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mWaitingForNotification;
    private final ActivityResultLauncher<String> mNotificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!mWaitingForNotification) return;
                mWaitingForNotification = false;
                bindWorkService();
            });

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String action = getIntent().getAction();
        if (!START_SERVICE.equals(action) && !TRY_START_SERVICE.equals(action)) {
            finish();
            return;
        }
        if (!Utility.isHavenManagedProfile(this)) {
            fail("not_profile_owner");
            return;
        }
        if (START_SERVICE.equals(action) && state != null && state.getBoolean(STATE_WAITING_FOR_NOTIFICATION)) {
            mWaitingForNotification = true;
            return;
        }
        if (!AuthenticationUtility.checkIntent(getIntent())) {
            fail("authentication_failed");
            return;
        }
        if (TRY_START_SERVICE.equals(action)) {
            setResult(RESULT_OK);
            finish();
            return;
        }
        try {
            DummyActivity.prepareWorkProfile(this, false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !sRequestedNotificationPermission
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                sRequestedNotificationPermission = true;
                mWaitingForNotification = true;
                mNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
            } else {
                bindWorkService();
            }
        } catch (RuntimeException e) {
            Log.w("HaveS", "Could not prepare the work-profile service", e);
            fail("profile_preparation_failed");
        }
    }

    private void bindWorkService() {
        if (isFinishing() || isDestroyed()) return;
        mHandler.postDelayed(() -> fail("service_timeout"), 10_000);
        try {
            boolean bound = ((HavenApplication) getApplication()).bindHavenService(new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    if (isFinishing() || isDestroyed()) return;
                    if (service == null || !service.isBinderAlive()) {
                        fail("service_unavailable");
                        return;
                    }
                    Bundle payload = new Bundle();
                    payload.putBinder("service", service);
                    setResult(RESULT_OK, new Intent().putExtra("extra", payload));
                    finish();
                }

                @Override public void onServiceDisconnected(ComponentName name) { fail("service_disconnected"); }
                @Override public void onBindingDied(ComponentName name) { fail("service_disconnected"); }
                @Override public void onNullBinding(ComponentName name) { fail("service_unavailable"); }
            }, true);
            if (!bound) fail("service_unavailable");
        } catch (RuntimeException e) {
            Log.w("HaveS", "Could not bind the work-profile service", e);
            fail("service_unavailable");
        }
    }

    private void fail(String reason) {
        if (isFinishing() || isDestroyed()) return;
        Log.w("HaveS", "Work-profile bridge: " + reason);
        setResult(RESULT_CANCELED, new Intent().putExtra(EXTRA_FAILURE, reason));
        finish();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(STATE_WAITING_FOR_NOTIFICATION, mWaitingForNotification);
    }

    @Override
    protected void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
