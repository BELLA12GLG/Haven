package com.arcturus.haven.services;

import android.app.Activity;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.RestrictionEntry;
import android.content.RestrictionsManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserManager;

import androidx.annotation.Nullable;
import androidx.core.app.ServiceCompat;
import androidx.core.content.IntentCompat;

import com.arcturus.haven.R;
import com.arcturus.haven.HavenApplication;
import com.arcturus.haven.provisioning.WorkBackgroundPolicy;
import com.arcturus.haven.receivers.HavenDeviceAdminReceiver;
import com.arcturus.haven.ui.DummyActivity;
import com.arcturus.haven.util.ApplicationInfoWrapper;
import com.arcturus.haven.util.FileProviderProxy;
import com.arcturus.haven.util.SettingsManager;
import com.arcturus.haven.util.UriForwardProxy;
import com.arcturus.haven.util.Utility;
import com.arcturus.haven.util.WorkInventoryCache;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class HavenService extends Service {
    public static final int RESULT_CANNOT_INSTALL_SYSTEM_APP = 100001;
    public static final int RESULT_PACKAGE_OPERATION_FAILED = 100002;

    private static final int MAX_ICON_PIXELS = 192;
    private volatile boolean workInventoryPartial;
    private final ThreadPoolExecutor inventoryWorker = createWorker("Haven inventory", 1, 8);
    private final ThreadPoolExecutor iconWorkers = createWorker("Haven icon", 2, 64);

    private static final int NOTIFICATION_ID = 0x49a11;
    private DevicePolicyManager mPolicyManager = null;
    private boolean mIsProfileOwner = false;
    private PackageManager mPackageManager = null;
    private ComponentName mAdminComponent = null;
    // When we need to start an activity, we need something else to do it for us
    // as per background limitation of Android 10
    // We mostly need this for app cloning / installation
    // (we could probably just invoke DummyActivity directly from the other side,
    //  but there are cases where DummyActivity isn't needed, e.g. when cloning
    //  system applications. These cases can be handled without DummyActivity
    //  and without any visual interference.)
    // Note that this proxy can only start activity that is accessible to the
    // main profile and within the application itself.
    private IStartActivityProxy mStartActivityProxy = null;
    private final IHavenService.Stub mBinder = new IHavenService.Stub() {
        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code >= Binder.FIRST_CALL_TRANSACTION && code <= Binder.LAST_CALL_TRANSACTION) {
                enforceCallingOrSelfPermission("com.arcturus.haven.permission.INTERNAL_PROFILE_IPC",
                        "Haven service requires a trusted profile client");
            }
            return super.onTransact(code, data, reply, flags);
        }

        @Override
        public boolean applyProfilePreference(String key, int value) throws RemoteException {
            requireManagedProfile();
            long identity = Binder.clearCallingIdentity();
            try {
                return SettingsManager.getInstance().applyWorkProfilePreference(key, value);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override
        public Bundle getWorkProfilePreferences() {
            requireManagedProfile();
            return SettingsManager.getInstance().workProfilePreferences();
        }

        @Override
        public void ping() {
            // Do nothing, just let the other side know we are alive
        }

        @Override
        public void stopHavenService(boolean kill) {
            // dirty: just wait for some time and kill this service itself
            new Thread(() -> {
                try {
                    Thread.sleep(1);
                } catch (Exception e) {

                }

                ((HavenApplication) getApplication()).unbindHavenService();

                if (kill && !(mIsProfileOwner && FreezeService.hasPendingAppToFreeze())) {
                    // Just kill the entire process if this signal is received and the process has nothing to do
                    System.exit(0);
                }
            }).start();
        }

        @Override
        public void getApps(IGetAppsCallback callback, boolean showAll) {
            queryApps(callback, showAll, false);
        }

        @Override
        public void getWorkAutomationApps(IGetAppsCallback callback) {
            requireManagedProfile();
            queryApps(callback, false, true);
        }

        @Override
        public boolean isWorkInventoryPartial() {
            requireManagedProfile();
            return workInventoryPartial;
        }

        @Override
        public void loadIcon(ApplicationInfoWrapper info, ILoadIconCallback callback) {
            try {
                iconWorkers.execute(() -> {
                    Bitmap icon = null;
                    try {
                        ApplicationInfo installed = mPackageManager.getApplicationInfo(info.getPackageName(),
                                PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES);
                        icon = renderAppIcon(installed.loadUnbadgedIcon(mPackageManager));
                    } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                        // An app can disappear or its resources can become unavailable.
                    }
                    deliverIcon(callback, icon);
                });
            } catch (RejectedExecutionException busy) {
                deliverIcon(callback, null);
            }
        }

        @Override
        public void installApp(ApplicationInfoWrapper app, IAppInstallCallback callback) throws RemoteException {
            if (!app.isSystem()) {
                // Installing a non-system app requires firing up PackageInstaller
                // Delegate this operation to DummyActivity because
                // Only it can receive a result
                Intent intent = new Intent(DummyActivity.INSTALL_PACKAGE);
                intent.setComponent(new ComponentName(HavenService.this, DummyActivity.class));
                intent.putExtra("package", app.getPackageName());
                intent.putExtra("apk", app.getSourceDir());
                intent.putExtra("split_apks", app.getSplitApks());

                // Send the callback to the DummyActivity
                Bundle callbackExtra = new Bundle();
                callbackExtra.putBinder("callback", callback.asBinder());
                intent.putExtra("callback", callbackExtra);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                launchActivityForResult(intent, callback);
            } else {
                if (mIsProfileOwner) {
                    // We can only enable system apps in our own profile
                    mPolicyManager.enableSystemApp(
                            mAdminComponent,
                            app.getPackageName());

                    // Also set the hidden state to false.
                    mPolicyManager.setApplicationHidden(
                            mAdminComponent,
                            app.getPackageName(), false);

                    callback.callback(Activity.RESULT_OK);
                } else {
                    callback.callback(RESULT_CANNOT_INSTALL_SYSTEM_APP);
                }
            }
        }

        @Override
        public void installApk(UriForwardProxy uriForwarder, IAppInstallCallback callback) throws RemoteException {
            // Directly install an APK through a given Fd
            // instead of installing an existing one
            Intent intent = new Intent(DummyActivity.INSTALL_PACKAGE);
            intent.setComponent(new ComponentName(HavenService.this, DummyActivity.class));
            // Generate a content Uri pointing to the Fd
            // DummyActivity is expected to release the Fd after finishing
            Uri uri = FileProviderProxy.setUriForwardProxy(uriForwarder);
            intent.putExtra("direct_install_apk", uri);

            // Send the callback to the DummyActivity
            Bundle callbackExtra = new Bundle();
            callbackExtra.putBinder("callback", callback.asBinder());
            intent.putExtra("callback", callbackExtra);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            launchActivityForResult(intent, callback);
        }

        @Override
        public void uninstallApp(ApplicationInfoWrapper app, IAppInstallCallback callback) throws RemoteException {
            String packageName = app == null ? null : app.getPackageName();
            if (!Utility.isRemovableApp(HavenService.this, packageName)) {
                callback.callback(RESULT_CANNOT_INSTALL_SYSTEM_APP);
                return;
            }

            Intent intent = new Intent(DummyActivity.UNINSTALL_PACKAGE);
            intent.setComponent(new ComponentName(HavenService.this, DummyActivity.class));
            intent.putExtra("package", packageName);
            Bundle callbackExtra = new Bundle();
            callbackExtra.putBinder("callback", callback.asBinder());
            intent.putExtra("callback", callbackExtra);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            launchActivityForResult(intent, callback);
        }

        @Override
        public boolean freezeApp(ApplicationInfoWrapper app) {
            if (app == null || !Utility.setWorkAppHidden(HavenService.this, app.getPackageName(), true)) {
                return false;
            }
            FreezeService.removeFromQueue(app.getPackageName());
            if (!FreezeService.hasPendingAppToFreeze()) stopService(new Intent(HavenService.this, FreezeService.class));
            return true;
        }

        @Override
        public int freezeWorkApps(List<String> packageNames) {
            requireManagedProfile();
            if (packageNames == null) return 0;
            int count = 0;
            for (String name : new HashSet<>(packageNames)) {
                if (Utility.setWorkAppHidden(HavenService.this, name, true)) {
                    FreezeService.removeFromQueue(name);
                    count++;
                }
            }
            if (!FreezeService.hasPendingAppToFreeze()) stopService(new Intent(HavenService.this, FreezeService.class));
            return count;
        }

        @Override
        public void cancelPendingAutoFreeze(List<String> packageNames) {
            requireManagedProfile();
            if (packageNames == null || packageNames.isEmpty()) return;
            packageNames.forEach(FreezeService::removeFromQueue);
            if (!FreezeService.hasPendingAppToFreeze()) stopService(new Intent(HavenService.this, FreezeService.class));
        }

        @Override
        public boolean suspendWorkApp(String packageName) {
            if (!Utility.setWorkAppSuspended(HavenService.this, packageName, true)) return false;
            cancelPendingAutoFreeze(java.util.Collections.singletonList(packageName));
            return true;
        }

        @Override
        public boolean isWorkAppStopped(String packageName) {
            requireManagedProfile();
            if (!Utility.isRemovableApp(HavenService.this, packageName)) return false;
            try {
                ApplicationInfo info = mPackageManager.getApplicationInfo(packageName, 0);
                return (info.flags & ApplicationInfo.FLAG_STOPPED) != 0
                        && (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0;
            } catch (PackageManager.NameNotFoundException ignored) {
                return false;
            }
        }

        @Override
        public boolean unfreezeApp(ApplicationInfoWrapper app) {
            return app != null && Utility.restoreWorkApp(HavenService.this, app.getPackageName());
        }

        @Override
        public boolean isWorkProfileDebuggingAllowed() {
            if (!Utility.isHavenManagedProfile(HavenService.this)) {
                throw new SecurityException("Debugging policy requires an owned managed profile");
            }
            return !getSystemService(UserManager.class).hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES);
        }

        @Override
        public boolean setWorkProfileDebuggingAllowed(boolean allowed) {
            if (!Utility.isHavenManagedProfile(HavenService.this)) {
                throw new SecurityException("Debugging policy requires an owned managed profile");
            }
            if (allowed) {
                mPolicyManager.clearUserRestriction(mAdminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES);
            } else {
                mPolicyManager.addUserRestriction(mAdminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES);
            }
            return isWorkProfileDebuggingAllowed() == allowed;
        }

        @Override
        public boolean setWorkProfilePolicyBlocked(String key, boolean blocked) {
            requireManagedProfile();
            WorkProfilePolicy policy = WorkProfilePolicy.forKey(key);
            policy.setBlocked(mPolicyManager, mAdminComponent, blocked);
            return policy.isBlocked(mPolicyManager, getSystemService(UserManager.class)) == blocked;
        }

        @Override
        public Bundle getWorkProfilePolicyStates() {
            requireManagedProfile();
            UserManager users = getSystemService(UserManager.class);
            Bundle states = new Bundle();
            for (WorkProfilePolicy policy : WorkProfilePolicy.values()) {
                try {
                    states.putBoolean(policy.getKey(), policy.isBlocked(mPolicyManager, users));
                } catch (SecurityException | IllegalStateException | UnsupportedOperationException ignored) {
                    // An unavailable policy is omitted so other policies can still be edited.
                }
            }
            return states;
        }

        @Override
        public Bundle getWorkProfilePermissions(String packageName) {
            return workPermissions().list(packageName);
        }

        @Override
        public boolean setWorkProfilePermission(String packageName, String name, int state) {
            return workPermissions().set(packageName, name, state);
        }

        @Override
        public boolean hasUsageStatsPermission() {
            return Utility.checkUsageStatsPermission(HavenService.this);
        }

        @Override
        public boolean hasSystemAlertPermission() {
            return Utility.checkSystemAlertPermission(HavenService.this);
        }

        @Override
        public boolean hasAllFileAccessPermission() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return false;
            }
            return Utility.checkAllFileAccessPermission();
        }

        @Override
        public List<String> getCrossProfileWidgetProviders() {
            if (!mIsProfileOwner)
                throw new IllegalStateException("Cannot access cross-profile widget providers without being profile owner");
            return mPolicyManager.getCrossProfileWidgetProviders(mAdminComponent);
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean setCrossProfileWidgetProviderEnabled(String pkgName, boolean enabled) {
            if (!mIsProfileOwner)
                throw new IllegalStateException("Cannot access cross-profile widget providers without being profile owner");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
                HashSet<String> packages = new HashSet<>(mPolicyManager.getCrossProfileWidgetProviders(mAdminComponent));
                boolean changed = updateWidgetProviderAllowlist(packages, pkgName, enabled);
                if (changed) {
                    mPolicyManager.setCrossProfileWidgetProviders(packages);
                }
                return changed;
            }
            if (enabled) {
                return mPolicyManager.addCrossProfileWidgetProvider(mAdminComponent, pkgName);
            } else {
                return mPolicyManager.removeCrossProfileWidgetProvider(mAdminComponent, pkgName);
            }
        }

        @Override
        public void setStartActivityProxy(IStartActivityProxy proxy) {
            mStartActivityProxy = proxy;
        }

        @Override
        public List<String> getCrossProfilePackages() throws RemoteException {
            if (!mIsProfileOwner)
                throw new IllegalStateException("Cannot access cross-profile packages without being profile owner");
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
                throw new IllegalStateException("Cross-profile packages support is only available on Android 11 and later");
            return new ArrayList<>(mPolicyManager.getCrossProfilePackages(mAdminComponent));
        }

        @Override
        public void setCrossProfilePackages(List<String> packages) throws RemoteException {
            if (!mIsProfileOwner)
                throw new IllegalStateException("Cannot access cross-profile packages without being profile owner");
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
                throw new IllegalStateException("Cross-profile packages support is only available on Android 11 and later");
            mPolicyManager.setCrossProfilePackages(mAdminComponent, new HashSet<>(packages));
        }

        @Override
        public Bundle getManagedApplicationRestrictions(String packageName) {
            if (!mIsProfileOwner) {
                throw new IllegalStateException("Application restrictions require profile owner access");
            }

            Bundle result = new Bundle();
            Bundle configured = mPolicyManager.getApplicationRestrictions(mAdminComponent, packageName);
            result.putBundle("values", configured == null ? new Bundle() : configured);

            ArrayList<Bundle> schema = new ArrayList<>();
            List<RestrictionEntry> entries = getSystemService(RestrictionsManager.class)
                    .getManifestRestrictions(packageName);
            if (entries != null) {
                for (RestrictionEntry entry : entries) {
                    Bundle item = new Bundle();
                    item.putString("key", entry.getKey());
                    item.putString("title", entry.getTitle());
                    item.putString("description", entry.getDescription());
                    item.putInt("type", entry.getType());
                    item.putBoolean("defaultBoolean", entry.getSelectedState());
                    item.putInt("defaultInteger", entry.getIntValue());
                    item.putString("defaultString", entry.getSelectedString());
                    item.putStringArray("defaultStrings", entry.getAllSelectedStrings());
                    item.putStringArray("choiceEntries", entry.getChoiceEntries());
                    item.putStringArray("choiceValues", entry.getChoiceValues());
                    schema.add(item);
                }
            }
            result.putParcelableArrayList("schema", schema);
            return result;
        }

        @Override
        public void setManagedApplicationRestrictions(String packageName, Bundle restrictions) {
            if (!mIsProfileOwner) {
                throw new IllegalStateException("Application restrictions require profile owner access");
            }
            mPolicyManager.setApplicationRestrictions(mAdminComponent, packageName, restrictions);
        }
    };

    private void requireManagedProfile() {
        if (!Utility.isHavenManagedProfile(this)) {
            throw new SecurityException("Policy management requires an owned managed profile");
        }
    }

    private WorkProfilePermissions workPermissions() {
        requireManagedProfile();
        return new WorkProfilePermissions(this, mPolicyManager, mAdminComponent);
    }

    @Override
    public void onCreate() {
        mPolicyManager = getSystemService(DevicePolicyManager.class);
        mPackageManager = getPackageManager();
        mIsProfileOwner = Utility.isHavenManagedProfile(this);
        mAdminComponent = new ComponentName(getApplicationContext(), HavenDeviceAdminReceiver.class);
    }

    private void queryApps(IGetAppsCallback callback, boolean showAll, boolean automationOnly) {
        try {
            inventoryWorker.execute(() -> deliverInventory(callback, readInventory(showAll, automationOnly)));
        } catch (RejectedExecutionException busy) {
            deliverInventory(callback, null);
        }
    }

    private List<ApplicationInfoWrapper> readInventory(boolean showAll, boolean automationOnly) {
        List<ApplicationInfoWrapper> result = null;
        try {
            int flags = PackageManager.MATCH_DISABLED_COMPONENTS;
            if (!automationOnly) flags |= PackageManager.MATCH_UNINSTALLED_PACKAGES;
            List<ApplicationInfo> inventory;
            boolean partial = false;
            try {
                inventory = getInstalledApplications(flags);
            } catch (SecurityException failure) {
                if (!mIsProfileOwner) throw failure;
                inventory = readKnownWorkApplications(flags);
                partial = true;
            }
            Set<Integer> sharedUids = new HashSet<>();
            if (automationOnly) {
                Set<Integer> seenUids = new HashSet<>();
                for (ApplicationInfo app : inventory) {
                    if ((app.flags & ApplicationInfo.FLAG_INSTALLED) != 0 && !seenUids.add(app.uid)) {
                        sharedUids.add(app.uid);
                    }
                }
            }
            result = inventory.stream()
                    .filter(app -> !getPackageName().equals(app.packageName))
                    .filter(app -> {
                        boolean system = (app.flags & (ApplicationInfo.FLAG_SYSTEM
                                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                        boolean installed = (app.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
                        if (automationOnly) {
                            return installed && !system && !sharedUids.contains(app.uid)
                                    && WorkBackgroundPolicy.isAutomationPackage(app.packageName, app.uid);
                        }
                        return showAll || (!system && installed) || isHidden(app.packageName)
                                || mPackageManager.getLaunchIntentForPackage(app.packageName) != null;
                    })
                    .map(ApplicationInfoWrapper::new)
                    .map(app -> app.loadLabel(mPackageManager).setHidden(!automationOnly && isHidden(app.getPackageName())))
                    .sorted(java.util.Comparator
                            .comparing(ApplicationInfoWrapper::getLabel, String.CASE_INSENSITIVE_ORDER)
                            .thenComparing(ApplicationInfoWrapper::getPackageName))
                    .collect(Collectors.toList());
            if (mIsProfileOwner) {
                if (!automationOnly) WorkInventoryCache.rememberAll(this, inventory);
                workInventoryPartial = partial;
            }
        } catch (RuntimeException failure) {
            android.util.Log.w("Haven", "Could not query the app inventory", failure);
        }
        return result;
    }

    private List<ApplicationInfo> readKnownWorkApplications(int flags) {
        LauncherApps launcher = getSystemService(LauncherApps.class);
        if (launcher == null) throw new IllegalStateException("Launcher service unavailable");
        Set<String> names = WorkInventoryCache.read(this);
        for (LauncherActivityInfo activity : launcher.getActivityList(null, Process.myUserHandle())) {
            names.add(activity.getApplicationInfo().packageName);
        }
        List<ApplicationInfo> applications = new ArrayList<>();
        for (String name : names) {
            try {
                applications.add(mPackageManager.getApplicationInfo(name, flags));
            } catch (PackageManager.NameNotFoundException ignored) {
                // The app may have been removed while the inventory was loading.
            } catch (SecurityException failure) {
                android.util.Log.w("Haven", "Could not read an application from the partial inventory", failure);
            }
        }
        return applications;
    }

    private static ThreadPoolExecutor createWorker(String name, int threads, int queueSize) {
        return new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueSize), task -> new Thread(task, name));
    }

    static Bitmap renderAppIcon(Drawable icon) {
        int width = Math.max(1, icon.getIntrinsicWidth());
        int height = Math.max(1, icon.getIntrinsicHeight());
        double scale = Math.min(1.0, (double) MAX_ICON_PIXELS / Math.max(width, height));
        Bitmap result = Bitmap.createBitmap(Math.max(1, (int) (width * scale)),
                Math.max(1, (int) (height * scale)), Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, result.getWidth(), result.getHeight());
        icon.draw(new Canvas(result));
        return result;
    }

    private static void deliverIcon(ILoadIconCallback callback, Bitmap icon) {
        try {
            callback.callback(icon);
        } catch (RemoteException ignored) {
            // The caller has disconnected.
        }
    }

    private static void deliverInventory(IGetAppsCallback callback, List<ApplicationInfoWrapper> apps) {
        try {
            callback.callback(apps);
        } catch (RemoteException failure) {
            android.util.Log.w("Haven", "Could not deliver the app inventory", failure);
        }
    }

    @Override
    public void onDestroy() {
        inventoryWorker.shutdownNow();
        iconWorkers.shutdownNow();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private List<ApplicationInfo> getInstalledApplications(int flags) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return mPackageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags));
            }
            return mPackageManager.getInstalledApplications(flags);
        } catch (SecurityException applicationQueryFailure) {
            if (!mIsProfileOwner) throw applicationQueryFailure;

            // Some systems reject application enumeration inside a managed profile.
            // Try the package enumeration API with the same user context and flags.
            try {
                List<PackageInfo> packages = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ? mPackageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags))
                        : mPackageManager.getInstalledPackages(flags);
                List<ApplicationInfo> applications = applicationsFromPackages(packages);
                android.util.Log.i("Haven", "Read work inventory through package enumeration");
                return applications;
            } catch (RuntimeException packageQueryFailure) {
                packageQueryFailure.addSuppressed(applicationQueryFailure);
                throw packageQueryFailure;
            }
        }
    }

    static List<ApplicationInfo> applicationsFromPackages(List<PackageInfo> packages) {
        List<ApplicationInfo> applications = new ArrayList<>(packages.size());
        for (PackageInfo pkg : packages) {
            if (pkg == null || pkg.applicationInfo == null) {
                throw new IllegalStateException("Package inventory contains incomplete application data");
            }
            applications.add(pkg.applicationInfo);
        }
        return applications;
    }

    static boolean updateWidgetProviderAllowlist(Set<String> packages, String packageName, boolean enabled) {
        return enabled ? packages.add(packageName) : packages.remove(packageName);
    }

    private void launchActivityForResult(Intent intent, IAppInstallCallback callback) {
        IStartActivityProxy proxy = mStartActivityProxy;
        if (proxy != null) {
            try {
                DummyActivity.registerSameProcessRequest(intent);
                proxy.startActivity(intent);
                return;
            } catch (RemoteException | ActivityNotFoundException | SecurityException | IllegalStateException e) {
                // The target profile or its activity may be unavailable.
            }
        }
        Uri uri = IntentCompat.getParcelableExtra(intent, "direct_install_apk", Uri.class);
        FileProviderProxy.clearForwardProxy(uri);
        reportCancelled(callback);
    }

    private void reportCancelled(IAppInstallCallback callback) {
        try {
            callback.callback(Activity.RESULT_CANCELED);
        } catch (RemoteException ignored) {
            // The caller has already disconnected; nothing more can be reported.
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        if (intent.getBooleanExtra("foreground", false)) {
            setForeground();
        }
        return mBinder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Stop our foreground notification (if it was created at all) when
        // all clients have disconnected.
        // This helps to ensure no notification is left when the Haven activity
        // is closed.
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        return false;
    }

    private boolean isHidden(String packageName) {
        return mIsProfileOwner && mPolicyManager.isApplicationHidden(mAdminComponent, packageName);
    }

    private void setForeground() {
        startForeground(NOTIFICATION_ID, Utility.buildNotification(this,
                getString(R.string.app_name),
                getString(R.string.service_title),
                getString(R.string.service_desc),
                R.drawable.ic_notification_white_24dp));
    }
}
