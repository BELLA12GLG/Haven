package com.arcturus.haven.ui;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.ServiceConnection;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.arcturus.haven.R;
import com.arcturus.haven.HavenApplication;
import com.arcturus.haven.services.FreezeService;
import com.arcturus.haven.services.HavenService;
import com.arcturus.haven.services.IAppInstallCallback;
import com.arcturus.haven.services.IFileShuttleService;
import com.arcturus.haven.services.IFileShuttleServiceCallback;
import com.arcturus.haven.util.AuthenticationUtility;
import com.arcturus.haven.util.FileProviderProxy;
import com.arcturus.haven.util.InstallationProgressListener;
import com.arcturus.haven.util.LocalStorageManager;
import com.arcturus.haven.util.SettingsManager;
import com.arcturus.haven.util.Utility;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

// DummyActivity does nothing about presenting any UI
// It is a wrapper over various different operations
// that might be required to perform across user profiles
// which is only possible through Intents that are in
// the crossProfileIntentFilter
public class DummyActivity extends ComponentActivity {
    public static final String FINALIZE_PROVISION = "com.arcturus.haven.action.FINALIZE_PROVISION";
    public static final String START_SERVICE = "com.arcturus.haven.action.START_SERVICE";
    public static final String TRY_START_SERVICE = "com.arcturus.haven.action.TRY_START_SERVICE";
    public static final String INSTALL_PACKAGE = "com.arcturus.haven.action.INSTALL_PACKAGE";
    public static final String UNINSTALL_PACKAGE = "com.arcturus.haven.action.UNINSTALL_PACKAGE";
    public static final String UNFREEZE_AND_LAUNCH = "com.arcturus.haven.action.UNFREEZE_AND_LAUNCH";
    public static final String PUBLIC_UNFREEZE_AND_LAUNCH = "com.arcturus.haven.action.PUBLIC_UNFREEZE_AND_LAUNCH";
    public static final String PUBLIC_FREEZE_ALL = "com.arcturus.haven.action.PUBLIC_FREEZE_ALL";
    public static final String FREEZE_ALL_IN_LIST = "com.arcturus.haven.action.FREEZE_ALL_IN_LIST";
    // If we use the same intent for parent -> profile and profile -> parent, the user will
    // be prompted with the action chooser with only one choice in it when the intent is
    // forwarded by Utility.transferIntentToProfile()
    // This is a bad experience, so we use two to avoid this.
    public static final String START_FILE_SHUTTLE = "com.arcturus.haven.action.START_FILE_SHUTTLE";
    public static final String START_FILE_SHUTTLE_2 = "com.arcturus.haven.action.START_FILE_SHUTTLE_2";
    public static final String SYNCHRONIZE_PREFERENCE = "com.arcturus.haven.action.SYNCHRONIZE_PREFERENCE";
    private static final String PACKAGEINSTALLER_CALLBACK = "com.arcturus.haven.action.PACKAGEINSTALLER_CALLBACK";

    // Only these actions are allowed without a valid signature
    private static final List<String> ACTIONS_ALLOWED_WITHOUT_SIGNATURE = Arrays.asList(
            FINALIZE_PROVISION,
            PUBLIC_FREEZE_ALL,
            PUBLIC_UNFREEZE_AND_LAUNCH);

    // Only these actions are allowed to be called from the same process (pre-registered)
    // without a valid signature
    private static final List<String> ACTIONS_ALLOWED_WITHOUT_SIGNATURE_SAME_PROCESS = Arrays.asList(
            INSTALL_PACKAGE,
            UNINSTALL_PACKAGE,
            UNFREEZE_AND_LAUNCH);

    private static boolean sHasRequestedPermission = false;
    private static boolean sHasAppliedWorkPolicies = false;
    private static boolean sHasSuppressedWorkLauncherComponents = false;

    private final ActivityResultLauncher<String> mLegacyStoragePermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    doStartFileShuttle();
                } else {
                    finish();
                }
            });
    private static final String STATE_AWAITING_NOTIFICATION = "awaiting_work_notification";
    private Intent mAwaitingNotificationPermission;
    private final ActivityResultLauncher<String> mNotificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                Intent pending = mAwaitingNotificationPermission;
                mAwaitingNotificationPermission = null;
                if (pending != null && pending == getIntent()) dispatch(pending);
            });

    // A state variable to record the last time DummyActivity was informed that someone
    // in the same process needs to call an action without signature
    // Since they must be in the same process as DummyActivity, it will be totally fine
    // to share a memory state
    private static volatile long sLastSameProcessRequest = -1;

    // Register that an intent will be sent to this Activity without signature
    // from the same process. Each registration is allowed for at most 5 seconds.
    public static synchronized void registerSameProcessRequest(Intent intent) {
        sLastSameProcessRequest = new Date().getTime();
        intent.putExtra("is_same_process", true);
    }

    private static synchronized boolean checkSameProcessRequest(Intent intent) {
        if (!intent.getBooleanExtra("is_same_process", false)) return false;
        if (sLastSameProcessRequest == -1) return false;

        boolean ret = new Date().getTime() - sLastSameProcessRequest <= 5000 // Timeout 5s
                && ACTIONS_ALLOWED_WITHOUT_SIGNATURE_SAME_PROCESS.contains(intent.getAction());
        if (ret) {
            sLastSameProcessRequest = -1; // Revoke the registered request
        }

        return ret;
    }

    private static final AtomicInteger sPendingIntentRequestCode = new AtomicInteger(1000);

    private boolean mIsProfileOwner = false;
    private IAppInstallCallback mPendingInstallCallback = null;
    private boolean mInstallCallbackDispatched = false;
    private BroadcastReceiver mPackageInstallerReceiver = null;
    private InstallationProgressListener mInstallProgress;
    private int mInstallSessionId = -1;
    private Uri mForwardedApk;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mIsProfileOwner = Utility.isHavenManagedProfile(this);
        if (mIsProfileOwner && savedInstanceState != null
                && savedInstanceState.getBoolean(STATE_AWAITING_NOTIFICATION)
                && START_SERVICE.equals(getIntent().getAction())) {
            mAwaitingNotificationPermission = getIntent();
            return;
        }
        init();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_AWAITING_NOTIFICATION,
                mAwaitingNotificationPermission != null && mAwaitingNotificationPermission == getIntent());
    }

    private void init() {
        Intent intent = getIntent();

        // First check if we have a registered request from the same process
        // if it passes, we don't have to check if it has proper signature any more
        if (!checkSameProcessRequest(getIntent())) {
            // Check the intent signature first
            // Call checkIntent() first, because we might receive an auth_key from the other side any time.
            // Calling checkIntent() will ensure that the first auth_key is properly received.
            // ONLY the first received one should be stored and trusted.
            if (!AuthenticationUtility.checkIntent(intent)) {
                // If check failed and not in allowed-without-signature list
                if (!ACTIONS_ALLOWED_WITHOUT_SIGNATURE.contains(intent.getAction())) {
                    // Unauthenticated! Just exit IMMEDIATELY
                    finish();
                    return;
                }
            }
        }

        if (mIsProfileOwner) {
            prepareWorkProfile(intent);
            if (START_SERVICE.equals(intent.getAction()) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && !sHasRequestedPermission) {
                sHasRequestedPermission = true;
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    mAwaitingNotificationPermission = intent;
                    mNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
                    return;
                }
            }
        }
        dispatch(intent);
    }

    private void prepareWorkProfile(Intent intent) {
        if (!sHasAppliedWorkPolicies) {
            Utility.enforceWorkProfilePolicies(this);
            Utility.enforceUserRestrictions(this);
            SettingsManager.getInstance().applyAll();
            sHasAppliedWorkPolicies = true;
        }
        if (!FINALIZE_PROVISION.equals(intent.getAction()) && !sHasSuppressedWorkLauncherComponents) {
            Utility.hideMainActivityInManagedProfile(getApplicationContext());
            sHasSuppressedWorkLauncherComponents = true;
        }
    }

    private void dispatch(Intent intent) {
        if (START_SERVICE.equals(intent.getAction())) {
            actionStartService();
        } else if (INSTALL_PACKAGE.equals(intent.getAction())) {
            captureInstallCallback(intent);
            actionInstallPackage();
        } else if (UNINSTALL_PACKAGE.equals(intent.getAction())) {
            captureInstallCallback(intent);
            actionUninstallPackage();
        } else if (FINALIZE_PROVISION.equals(intent.getAction())) {
            actionFinalizeProvision();
        } else if (UNFREEZE_AND_LAUNCH.equals(intent.getAction()) || PUBLIC_UNFREEZE_AND_LAUNCH.equals(intent.getAction())) {
            actionUnfreezeAndLaunch();
        } else if (PUBLIC_FREEZE_ALL.equals(intent.getAction())) {
            actionPublicFreezeAll();
        } else if (FREEZE_ALL_IN_LIST.equals(intent.getAction())) {
            actionFreezeAllInList();
        } else if (START_FILE_SHUTTLE.equals(intent.getAction()) || START_FILE_SHUTTLE_2.equals(intent.getAction())) {
            actionStartFileShuttle();
        } else if (SYNCHRONIZE_PREFERENCE.equals(intent.getAction())) {
            actionSynchronizePreference();
        } else {
            finish();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        cancelPendingInstallOperation();
        setIntent(intent);
        init();
    }

    @Override
    protected void onDestroy() {
        cancelPendingInstallOperation();
        super.onDestroy();
    }

    private void captureInstallCallback(Intent intent) {
        mInstallCallbackDispatched = false;
        mPendingInstallCallback = null;
        if (intent == null || !intent.hasExtra("callback")) {
            return;
        }
        Bundle callbackExtra = intent.getBundleExtra("callback");
        if (callbackExtra != null) {
            mPendingInstallCallback = IAppInstallCallback.Stub
                    .asInterface(callbackExtra.getBinder("callback"));
        }
    }

    private void handlePackageInstallerCallback(Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent pendingUserAction = getParcelableIntentExtra(intent, Intent.EXTRA_INTENT);
            if (pendingUserAction != null) {
                try {
                    startActivity(pendingUserAction);
                } catch (RuntimeException e) {
                    appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
                }
            } else {
                appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
            }
            return;
        }
        mInstallSessionId = -1; // Package Installer has already finalized this session.
        appInstallFinished(mapPackageInstallerStatusToResult(status));
    }

    static int mapPackageInstallerStatusToResult(int status) {
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS:
                return Activity.RESULT_OK;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return Activity.RESULT_CANCELED;
            default:
                return HavenService.RESULT_PACKAGE_OPERATION_FAILED;
        }
    }

    static int buildPendingIntentFlags(int sdkInt) {
        return PendingIntent.FLAG_UPDATE_CURRENT
                | (sdkInt >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
    }

    private IntentSender createPackageInstallerCallbackIntentSender() {
        unregisterPackageInstallerReceiver();
        String callbackAction = PACKAGEINSTALLER_CALLBACK + "." + UUID.randomUUID();
        mPackageInstallerReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                handlePackageInstallerCallback(intent);
            }
        };
        ContextCompat.registerReceiver(
                this,
                mPackageInstallerReceiver,
                new IntentFilter(callbackAction),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        Intent callbackIntent = new Intent(callbackAction);
        callbackIntent.setPackage(getPackageName());
        return PendingIntent.getBroadcast(
                this,
                sPendingIntentRequestCode.getAndIncrement(),
                callbackIntent,
                buildPendingIntentFlags(Build.VERSION.SDK_INT)).getIntentSender();
    }

    private void unregisterPackageInstallerReceiver() {
        if (mPackageInstallerReceiver != null) {
            try {
                unregisterReceiver(mPackageInstallerReceiver);
            } catch (IllegalArgumentException ignored) {
                // Receiver was already unregistered.
            }
            mPackageInstallerReceiver = null;
        }
    }

    private void cancelPendingInstallOperation() {
        releaseInstallResources();
        dispatchInstallCallback(Activity.RESULT_CANCELED);
    }

    private void dispatchInstallCallback(int resultCode) {
        if (mInstallCallbackDispatched) {
            return;
        }
        mInstallCallbackDispatched = true;
        IAppInstallCallback callback = mPendingInstallCallback;
        mPendingInstallCallback = null;
        if (callback == null) {
            return;
        }
        try {
            callback.callback(resultCode);
        } catch (RemoteException ignored) {
            // Caller disconnected; nothing more to report.
        }
    }

    @SuppressWarnings("deprecation")
    private static Uri getParcelableUriExtra(Intent intent, String key) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(key, Uri.class);
        }
        return intent.getParcelableExtra(key);
    }

    @SuppressWarnings("deprecation")
    private static Intent getParcelableIntentExtra(Intent intent, String key) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(key, Intent.class);
        }
        return intent.getParcelableExtra(key);
    }

    private void actionFinalizeProvision() {
        if (mIsProfileOwner) {
            finish();
            // Changing a component state can kill the process that is completing
            // managed-profile provisioning. Hide the launcher entry only after the
            // provisioning activity has returned control to Android.
            android.content.Context appContext = getApplicationContext();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> Utility.hideMainActivityInManagedProfile(appContext), 5000);
        } else {
            // Set the flag telling MainActivity that we have now finished provisioning
            LocalStorageManager.getInstance()
                    .setBoolean(LocalStorageManager.PREF_HAS_SETUP, true);
            LocalStorageManager.getInstance()
                    .setBoolean(LocalStorageManager.PREF_IS_SETTING_UP, false);
            Intent intent = new Intent(SetupWizardActivity.ACTION_PROFILE_PROVISIONED);
            intent.setComponent(new ComponentName(this, SetupWizardActivity.class));
            startActivity(intent);
            Toast.makeText(this, getString(R.string.provision_finished), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void actionStartService() {
        // This needs to be foreground because this activity won't be able to hold
        // the ServiceConnection to it.
        ((HavenApplication) getApplication()).bindHavenService(new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                Intent data = new Intent();
                Bundle bundle = new Bundle();
                bundle.putBinder("service", service);
                data.putExtra("extra", bundle);
                setResult(RESULT_OK, data);
                finish();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                // dummy
            }
        }, true);
    }

    private void actionInstallPackage() {
        mForwardedApk = getParcelableUriExtra(getIntent(), "direct_install_apk");
        String apkPath = getIntent().getStringExtra("apk");
        Uri baseUri = mForwardedApk;
        if (baseUri == null && apkPath != null && !apkPath.isEmpty()) {
            baseUri = Uri.fromFile(new File(apkPath));
        }
        if (baseUri == null) {
            appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
            return;
        }

        PackageInstaller installer = getPackageManager().getPackageInstaller();
        try {
            mInstallSessionId = installer.createSession(new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL));
            mInstallProgress = new InstallationProgressListener(this, installer, mInstallSessionId);
            installer.registerSessionCallback(mInstallProgress);
        } catch (IOException | RuntimeException e) {
            Log.w("Haven", "Could not start the APK install session", e);
            appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
            return;
        }

        String[] splitApks = getIntent().getStringArrayExtra("split_apks");
        stageApks(installer, mInstallSessionId, baseUri, splitApks);
    }

    private void stageApks(PackageInstaller installer, int sessionId, Uri baseUri, String[] splitApks) {
        new Thread(() -> {
            try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                copyApk(session, baseUri, "base.apk");
                if (splitApks != null) {
                    for (int i = 0; i < splitApks.length; i++) {
                        copyApk(session, Uri.fromFile(new File(splitApks[i])), "split_" + i + ".apk");
                    }
                }
            } catch (IOException | RuntimeException e) {
                Log.w("Haven", "Could not stage all APK files", e);
                runOnUiThread(() -> {
                    if (mInstallSessionId == sessionId) {
                        appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
                    }
                });
                return;
            }
            runOnUiThread(() -> commitInstall(installer, sessionId));
        }, "Haven APK staging").start();
    }

    private void copyApk(PackageInstaller.Session session, Uri uri, String name) throws IOException {
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("APK input stream unavailable");
            }
            try (OutputStream output = session.openWrite(name, 0, -1)) {
                Utility.pipe(input, output);
                session.fsync(output);
            }
        }
    }

    private void commitInstall(PackageInstaller installer, int sessionId) {
        if (mInstallSessionId != sessionId || isFinishing() || isDestroyed()) {
            return;
        }
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            session.setStagingProgress(0.1f);
            // A private broadcast keeps the result independent of background activity launch rules.
            session.commit(createPackageInstallerCallbackIntentSender());
        } catch (IOException | RuntimeException e) {
            Log.w("Haven", "Could not commit the APK install session", e);
            appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
        }
    }

    private void actionUninstallPackage() {
        actionUninstallPackageQ();
    }

    private void actionUninstallPackageQ() {
        String pkg = getIntent().getStringExtra("package");
        if (!Utility.isRemovableApp(this, pkg)) {
            appInstallFinished(Activity.RESULT_CANCELED);
            return;
        }
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        try {
            pi.uninstall(pkg, createPackageInstallerCallbackIntentSender());
        } catch (SecurityException | IllegalArgumentException e) {
            appInstallFinished(HavenService.RESULT_PACKAGE_OPERATION_FAILED);
        }
    }

    private void appInstallFinished(int resultCode) {
        releaseInstallResources();
        dispatchInstallCallback(resultCode);

        if (!isFinishing()) {
            finish();
        }
    }

    private void releaseInstallResources() {
        unregisterPackageInstallerReceiver();
        FileProviderProxy.clearForwardProxy(mForwardedApk);
        mForwardedApk = null;

        if (mInstallProgress != null) {
            mInstallProgress.close();
            mInstallProgress = null;
        }

        int sessionId = mInstallSessionId;
        mInstallSessionId = -1;
        if (sessionId >= 0) {
            try {
                getPackageManager().getPackageInstaller().abandonSession(sessionId);
            } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
                // Android may already have finished the session.
            }
        }
    }

    private void actionUnfreezeAndLaunch() {
        // Unfreeze and launch an app
        // (actually this also works if the app is not frozen at all)
        // For now we only support apps in Work profile,
        // so we just check if we are profile owner here
        if (!mIsProfileOwner) {
            // Forward it to work profile
            Intent intent = new Intent(UNFREEZE_AND_LAUNCH);
            Utility.transferIntentToProfile(this, intent);
            String packageName = getIntent().getStringExtra("packageName");
            intent.putExtra("packageName", packageName);
            intent.putExtra("shouldFreeze",
                    SettingsManager.getInstance().getAutoFreezeServiceEnabled() &&
                            LocalStorageManager.getInstance()
                                .stringListContains(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE, packageName));
            if (getIntent().hasExtra("linkedPackages")) {
                // Multiple apps should be unfrozen here
                String[] packages = getIntent().getStringExtra("linkedPackages").split(",");
                boolean[] packagesShouldFreeze = new boolean[packages.length];

                for (int i = 0; i < packages.length; i++) {
                    // Apps in linkedPackages may also need to be auto-frozen
                    // thus, we loop through them and fetch the settings
                    packagesShouldFreeze[i] = SettingsManager.getInstance().getAutoFreezeServiceEnabled() &&
                            LocalStorageManager.getInstance()
                                    .stringListContains(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE, packages[i]);
                }
                intent.putExtra("linkedPackages", packages);
                intent.putExtra("linkedPackagesShouldFreeze", packagesShouldFreeze);
            }
            startActivity(intent);
            finish();
            return;
        }

        // If we have multiple linked apps to unfreeze before launching the main one
        if (getIntent().hasExtra("linkedPackages")) {
            String[] packages = getIntent().getStringArrayExtra("linkedPackages");
            boolean[] packagesShouldFreeze = getIntent().getBooleanArrayExtra("linkedPackagesShouldFreeze");

            if (packages != null && packagesShouldFreeze != null
                    && packages.length == packagesShouldFreeze.length) {
                for (int i = 0; i < packages.length; i++) {
                    if (Utility.setWorkAppHidden(this, packages[i], false) && packagesShouldFreeze[i]) {
                        registerAppToFreeze(packages[i]);
                    }
                }
            }
        }

        // Here is the main package to launch
        String packageName = getIntent().getStringExtra("packageName");

        // Unfreeze the app first
        if (!Utility.setWorkAppHidden(this, packageName, false)) {
            Toast.makeText(this, getString(R.string.launch_app_fail, packageName), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        // Query the start intent
        Intent launchIntent = getPackageManager().getLaunchIntentForPackage(packageName);

        if (launchIntent != null) {
            try {
                startActivity(launchIntent);
                if (getIntent().getBooleanExtra("shouldFreeze", false)) registerAppToFreeze(packageName);
            } catch (ActivityNotFoundException | SecurityException e) {
                Toast.makeText(this, getString(R.string.launch_app_fail, packageName), Toast.LENGTH_SHORT).show();
            }
        } else {
            // Acknowledge the user that the application cannot be launched
            Toast.makeText(this, getString(R.string.launch_app_fail, packageName), Toast.LENGTH_SHORT).show();
        }

        finish();
    }

    private void registerAppToFreeze(String packageName) {
        if (Utility.isRemovableApp(this, packageName)) {
            FreezeService.enqueue(this, packageName);
        }
    }

    private void actionPublicFreezeAll() {
        // For now we only support freezing apps in work profile
        // so forward this to DummyActivity in work profile
        // after loading the full list to freeze
        if (!mIsProfileOwner) {
            Intent intent = new Intent(FREEZE_ALL_IN_LIST);
            Utility.transferIntentToProfile(this, intent);
            String[] list = LocalStorageManager.getInstance()
                    .getStringList(LocalStorageManager.PREF_AUTO_FREEZE_LIST_WORK_PROFILE);
            intent.putExtra("list", list);
            startActivity(intent);
            finish();
        } else {
            finish();
        }
    }

    private void actionFreezeAllInList() {
        if (mIsProfileOwner) {
            String[] list = getIntent().getStringArrayExtra("list");
            if (list == null || list.length == 0) {
                Toast.makeText(this, R.string.freeze_all_empty, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            boolean allFrozen = true;
            for (String pkg : new java.util.LinkedHashSet<>(java.util.Arrays.asList(list))) {
                if (Utility.setWorkAppHidden(this, pkg, true)) {
                    FreezeService.removeFromQueue(pkg);
                } else {
                    allFrozen = false;
                }
            }
            if (!FreezeService.hasPendingAppToFreeze()) stopService(new Intent(this, FreezeService.class));
            Toast.makeText(this, allFrozen ? R.string.freeze_all_success : R.string.freeze_all_partial,
                    Toast.LENGTH_SHORT).show();
            finish();
        } else {
            finish();
        }
    }

    private void actionStartFileShuttle() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // This requires the permission WRITE_EXTERNAL_STORAGE
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                doStartFileShuttle();
            } else {
                mLegacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        } else {
            // The all file access permission should have been granted when enabling File Shuttle
            // since Android R.
            if (Utility.checkAllFileAccessPermission() && Utility.checkSystemAlertPermission(this)) {
                doStartFileShuttle();
            } else {
                finish();
            }
        }
    }

    private void doStartFileShuttle() {
        ((HavenApplication) getApplication()).bindFileShuttleService(new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                IFileShuttleService shuttle = IFileShuttleService.Stub.asInterface(service);
                IFileShuttleServiceCallback callback = IFileShuttleServiceCallback.Stub.asInterface(
                        getIntent().getBundleExtra("extra").getBinder("callback"));
                try {
                    callback.callback(shuttle);
                } catch (RemoteException e) {
                    // Do Nothing
                }

                finish();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                // Do Nothing
            }
        });
    }

    private void actionSynchronizePreference() {
        if (!mIsProfileOwner) {
            finish();
            return;
        }
        Intent request = getIntent();
        String name = request.getStringExtra("name");
        LocalStorageManager storage = LocalStorageManager.getInstance();
        if (LocalStorageManager.PREF_AUTO_FREEZE_DELAY.equals(name) && request.hasExtra("int")) {
            int delay = request.getIntExtra("int", -1);
            if (delay == 0 || delay == 60 || delay == 120 || delay == 300) storage.setInt(name, delay);
        } else if (request.hasExtra("boolean")) {
            boolean enabled = request.getBooleanExtra("boolean", false);
            if (LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND.equals(name)) {
                storage.setBoolean(name, enabled);
            } else if (LocalStorageManager.PREF_AUTO_FREEZE_SERVICE.equals(name)) {
                storage.setBoolean(name, enabled);
                if (!enabled) {
                    FreezeService.clearQueue();
                    stopService(new Intent(this, FreezeService.class));
                }
            } else if (LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER.equals(name)) {
                storage.setBoolean(name, enabled);
                SettingsManager.getInstance().applyCrossProfileFileChooser();
            } else if (LocalStorageManager.PREF_CROSS_PROFILE_PICKER.equals(name)
                    || LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING.equals(name)) {
                storage.setBoolean(name, enabled);
                Utility.enforceWorkProfilePolicies(this);
            }
        }
        finish();
    }
}
