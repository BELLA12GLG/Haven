package com.arcturus.haven.ui;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.viewpager2.adapter.FragmentStateAdapter;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import com.arcturus.haven.R;
import com.arcturus.haven.HavenApplication;
import com.arcturus.haven.services.HavenService;
import com.arcturus.haven.services.IAppInstallCallback;
import com.arcturus.haven.services.IHavenService;
import com.arcturus.haven.services.IStartActivityProxy;
import com.arcturus.haven.util.LocalStorageManager;
import com.arcturus.haven.util.FreezeGroups;
import com.arcturus.haven.util.SettingsManager;
import com.arcturus.haven.util.UriForwardProxy;
import com.arcturus.haven.util.Utility;

public class MainActivity extends AppCompatActivity {

    private final ActivityResultLauncher<Void> mStartSetup =
            registerForActivityResult(new SetupWizardActivity.SetupWizardContract(), this::setupWizardCb);
    private final ActivityResultLauncher<Void> mResumeSetup =
            registerForActivityResult(new SetupWizardActivity.ResumeSetupContract(), this::setupWizardCb);
    private final ActivityResultLauncher<String[]> mSelectApk =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onApkSelected);
    // Logic of the following intents are quite complicated; use the generic contract for more control
    private final ActivityResultLauncher<Intent> mTryStartWorkService =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::tryStartWorkServiceCb);
    private final ActivityResultLauncher<Intent> mBindWorkService =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::bindWorkServiceCb);

    private LocalStorageManager mStorage = null;
    private MainUiViewModel mUiViewModel = null;
    private ViewPager2 mPager = null;
    private ViewPager2.OnPageChangeCallback mPageSelection;

    // Flag to avoid double-killing our services while restarting
    private boolean mRestarting = false;

    // Two services running in main / work profile
    private IHavenService mServiceMain = null;
    private IHavenService mServiceWork = null;
    private boolean mFreezeRunning;

    // Show all applications or not
    // default to false
    boolean mShowAll = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        mUiViewModel = new ViewModelProvider(this).get(MainUiViewModel.class);
        setSupportActionBar(findViewById(R.id.main_toolbar));
        setTitle(R.string.app_name);
        initSearch();
        findViewById(R.id.main_reconnect_work).setOnClickListener(view -> {
            view.setVisibility(View.GONE);
            if (mServiceMain == null || !mServiceMain.asBinder().isBinderAlive()) bindServices();
            else tryStartWorkService();
        });
        mStorage = LocalStorageManager.getInstance();

        if (Utility.isHavenManagedProfile(this)) {
            // We are now in our own profile
            // We should never start the main activity here.
            android.util.Log.d("MainActivity", "started in user profile. stopping.");
            finish();
        } else {
            init();
        }

    }

    private void initSearch() {
        TextInputEditText search = findViewById(R.id.main_search_text);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {

            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mUiViewModel.setSearchQuery(s.toString().toLowerCase(Locale.ROOT).trim());
            }

            @Override
            public void afterTextChanged(Editable s) {

            }
        });
    }

    private void init() {
        if (mStorage.getBoolean(LocalStorageManager.PREF_IS_SETTING_UP) && !Utility.isWorkProfileAvailable(this)) {
            // System has already finished provisioning, but Haven still
            // needs to be brought up inside the work profile
            mResumeSetup.launch(null);
        } else if (!mStorage.getBoolean(LocalStorageManager.PREF_HAS_SETUP)
                && !Utility.isWorkProfileAvailable(this)) {
            mStartSetup.launch(null);
        } else {
            // Initialize the settings
            SettingsManager.getInstance().applyAll();
            // Initialize the app (start by binding the services)
            bindServices();
        }
    }

    private void setupWizardCb(Boolean result) {
        if (result)
            init();
        else
            finish();
    }

    private void bindServices() {
        try {
            boolean bound = ((HavenApplication) getApplication()).bindHavenService(new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    if (isFinishing() || isDestroyed()) return;
                    mServiceMain = IHavenService.Stub.asInterface(service);
                    tryStartWorkService();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    mServiceMain = null;
                    showWorkConnectionFailure("main_service_disconnected");
                }

                @Override
                public void onBindingDied(ComponentName name) {
                    onServiceDisconnected(name);
                }

                @Override
                public void onNullBinding(ComponentName name) {
                    onServiceDisconnected(name);
                }
            }, false);
            if (!bound) showWorkConnectionFailure("main_service_unavailable");
        } catch (RuntimeException e) {
            Log.w("HaveS", "Could not bind the primary-user service", e);
            showWorkConnectionFailure("main_service_unavailable");
        }
    }

    private void tryStartWorkService() {
        launchWorkBridge(WorkProfileProbeActivity.TRY_START_SERVICE, mTryStartWorkService);
    }

    private void tryStartWorkServiceCb(ActivityResult result) {
        if (result.getResultCode() == RESULT_OK) {
            launchWorkBridge(WorkProfileProbeActivity.START_SERVICE, mBindWorkService);
        } else {
            showWorkConnectionFailure(bridgeFailure(result, "probe_cancelled"));
        }
    }

    private void launchWorkBridge(String action, ActivityResultLauncher<Intent> launcher) {
        Intent intent = new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            Utility.transferIntentToProfile(this, intent);
            launcher.launch(intent);
        } catch (IllegalStateException | ActivityNotFoundException | SecurityException e) {
            Log.w("HaveS", "Could not start work-profile action " + action, e);
            showWorkConnectionFailure("route_unavailable");
        }
    }

    private void bindWorkServiceCb(ActivityResult result) {
        Intent data = result.getData();
        Bundle extra = data == null ? null : data.getBundleExtra("extra");
        IBinder binder = extra == null ? null : extra.getBinder("service");
        if (result.getResultCode() != RESULT_OK || binder == null || !binder.isBinderAlive() || mServiceMain == null) {
            showWorkConnectionFailure(bridgeFailure(result, "missing_service_binder"));
            return;
        }
        mServiceWork = IHavenService.Stub.asInterface(binder);
        try {
            registerStartActivityProxies();
            findViewById(R.id.main_reconnect_work).setVisibility(View.GONE);
            buildView();
        } catch (RemoteException | SecurityException e) {
            Log.w("HaveS", "Could not initialize the work-profile service connection", e);
            showWorkConnectionFailure("service_initialization_failed");
        }
    }

    private static String bridgeFailure(ActivityResult result, String fallback) {
        Intent data = result.getData();
        String reason = data == null ? null : data.getStringExtra(WorkProfileProbeActivity.EXTRA_FAILURE);
        return reason == null ? fallback : reason;
    }

    private void showWorkConnectionFailure(String reason) {
        if (isFinishing() || isDestroyed()) return;
        Log.w("HaveS", "Could not connect to work profile: " + reason);
        mServiceWork = null;
        findViewById(R.id.main_reconnect_work).setVisibility(View.VISIBLE);
        showWorkServiceUnavailable();
    }

    void onWorkInventoryUnavailable() {
        showWorkConnectionFailure("inventory_unavailable");
    }

    private void showWorkServiceUnavailable() {
        Toast.makeText(this, R.string.work_service_unavailable, Toast.LENGTH_SHORT).show();
    }

    private void buildView() {
        // Finally we can build the view
        // Find all the views
        mPager = findViewById(R.id.main_pager);
        BottomNavigationView nav = findViewById(R.id.main_bottom_navigation);

        if (mPageSelection != null) mPager.unregisterOnPageChangeCallback(mPageSelection);
        int selectedPage = nav.getSelectedItemId() == R.id.bottom_navigation_work ? 1 : 0;
        IHavenService main = mServiceMain;
        IHavenService work = mServiceWork;
        mPager.setAdapter(new FragmentStateAdapter(this) {
            @NonNull
            @Override
            public Fragment createFragment(int position) {
                if (position == 0) {
                    return AppListFragment.newInstance(main, false);
                } else if (position == 1) {
                    return AppListFragment.newInstance(work, true);
                } else {
                    throw new RuntimeException("How did this happen?");
                }
            }

            @Override
            public int getItemCount() {
                return 2;
            }
        });
        mPager.setCurrentItem(selectedPage, false);
        mPageSelection = new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                nav.setSelectedItemId(position == 0 ? R.id.bottom_navigation_main : R.id.bottom_navigation_work);
            }
        };
        mPager.registerOnPageChangeCallback(mPageSelection);
        nav.setOnItemSelectedListener((MenuItem item) -> {
            int itemId = item.getItemId();
            if (itemId == R.id.bottom_navigation_main) {
                mPager.setCurrentItem(0);
            } else if (itemId == R.id.bottom_navigation_work) {
                mPager.setCurrentItem(1);
            }
            return true;
        });
    }

    // Get the service on the other side
    // remote (work) -> main
    // main -> remote (work)
    IHavenService getOtherService(boolean isRemote) {
        return isRemote ? mServiceMain : mServiceWork;
    }

    boolean servicesAlive() {
        try {
            mServiceMain.ping();
        } catch (Exception e) {
            return false;
        }

        try {
            mServiceWork.ping();
        } catch (Exception e) {
            return false;
        }

        return true;
    }

    private void registerStartActivityProxies() throws RemoteException {
        mServiceMain.setStartActivityProxy(new IStartActivityProxy.Stub() {
            @Override
            public void startActivity(Intent intent) throws RemoteException {
                MainActivity.this.startActivity(intent);
            }
        });

        mServiceWork.setStartActivityProxy(new IStartActivityProxy.Stub() {
            @Override
            public void startActivity(Intent intent) throws RemoteException {
                // Using the full intent may cause the package manager to
                // fail to find the DummyActivity inside profile.
                // Instead we try to use an empty intent with only the action
                // and then extract the correct component name
                Intent dummyIntent = new Intent(intent.getAction());
                Utility.transferIntentToProfileUnsigned(MainActivity.this, dummyIntent);
                intent.setComponent(dummyIntent.getComponent());
                MainActivity.this.startActivity(intent);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mServiceMain != null && mServiceWork != null && !servicesAlive()) {
            // First, ensure that the services are killed before we restart
            // Otherwise, the system will reuse the services and the new activity
            // will end up depending on those old services that we are going to kill
            // in onDestroy()
            doOnDestroy();

            // Tell the onDestroy() logic that we are restarting. Do not kill the
            // KillerService again because the new activity will be starting a new one
            mRestarting = true;

            // Restart the activity if the services are no longer alive
            // This might be caused by KillerService being destroyed and
            // bringing all the other services with it
            // Restart with a fresh, explicit launcher intent. Never re-launch the external
            // intent that originally reached this exported activity.
            Intent intent = createRestartIntent(this);
            finish();
            startActivity(intent);
        }
    }

    static Intent createRestartIntent(Context context) {
        return new Intent(context, MainActivity.class);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        // DO NOT kill anything if we are restarting
        // by the time this method is called, the new
        // activity could have started those services
        // again. We will mess up the new activity
        // if we kill again.
        if (!mRestarting)
            doOnDestroy();
    }

    private void doOnDestroy() {
        Utility.killHavenServices(mServiceMain, mServiceWork);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.main_activity_menu, menu);
        return true;
    }

    @MainThread
    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.main_menu_freeze_all) {
            freezeEnabledGroups();
            return true;
        }
        if (itemId == R.id.main_menu_settings || itemId == R.id.main_menu_work_profile_policies) {
            startActivity(SettingsActivity.createIntent(this, mServiceWork,
                    itemId == R.id.main_menu_work_profile_policies));
            return true;
        }
        if (itemId == R.id.main_menu_create_freeze_all_shortcut) {
            Intent launchIntent = new Intent(DummyActivity.PUBLIC_FREEZE_ALL);
            launchIntent.setComponent(new ComponentName(this, DummyActivity.class));
            launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            Utility.createLauncherShortcut(this, launchIntent,
                    Icon.createWithResource(this, R.mipmap.ic_freeze),
                    "Haven-freeze-all", getString(R.string.freeze_all_shortcut));
            return true;
        }
        if (itemId == R.id.main_menu_install_app_to_profile) {
            mSelectApk.launch(new String[]{"application/vnd.android.package-archive"});
            return true;
        }
        if (itemId == R.id.main_menu_show_all) {
            if (!item.isChecked()) {
                new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.show_all_warning)
                        .setPositiveButton(R.string.first_run_alert_continue,
                                (dialog, which) -> applyShowAllToggle(item))
                        .setNegativeButton(R.string.first_run_alert_cancel, null)
                        .show();
            } else {
                applyShowAllToggle(item);
            }
            return true;
        }
        if (itemId == R.id.main_menu_documents_ui) {
            Intent documentsUiIntent = new Intent(Intent.ACTION_VIEW);
            documentsUiIntent.setDataAndType(null, "vnd.android.document/root");
            startActivity(documentsUiIntent);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @MainThread
    private void freezeEnabledGroups() {
        if (mFreezeRunning) return;
        List<String> packages = new ArrayList<>(FreezeGroups.enabledPackages());
        if (packages.isEmpty()) {
            Toast.makeText(this, R.string.freeze_groups_empty_action, Toast.LENGTH_SHORT).show();
            return;
        }
        IHavenService work = mServiceWork;
        if (work == null) {
            Toast.makeText(this, R.string.work_service_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        mFreezeRunning = true;
        new Thread(() -> {
            int message;
            try {
                message = work.freezeWorkApps(packages) == packages.size()
                        ? R.string.freeze_all_success : R.string.freeze_all_partial;
            } catch (RemoteException | SecurityException ignored) {
                message = R.string.work_service_unavailable;
            }
            int result = message;
            runOnUiThread(() -> {
                mFreezeRunning = false;
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
                mUiViewModel.refreshApps(true);
            });
        }, "Haven freeze groups").start();
    }

    private void applyShowAllToggle(MenuItem item) {
        mShowAll = !item.isChecked();
        item.setChecked(mShowAll);
        mUiViewModel.refreshApps(mPager != null && mPager.getCurrentItem() == 1);
    }

    private void onApkSelected(Uri uri) {
        if (uri == null) return;
        if (mServiceWork == null || !mServiceWork.asBinder().isBinderAlive()) {
            showWorkServiceUnavailable();
            return;
        }
        UriForwardProxy proxy = new UriForwardProxy(getApplicationContext(), uri);

        try {
            mServiceWork.installApk(proxy, new IAppInstallCallback.Stub() {
                @Override
                public void callback(int result) {
                    runOnUiThread(() -> {
                        int message = result == RESULT_OK ? R.string.install_app_to_profile_success
                                : result == HavenService.RESULT_PACKAGE_OPERATION_FAILED
                                        ? R.string.app_operation_failed : R.string.app_operation_cancelled;
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    });
                }
            });
        } catch (RemoteException e) {
            showWorkServiceUnavailable();
        }
    }
}
