package com.arcturus.haven.ui;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.RestrictionEntry;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.text.InputType;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.view.ActionMode;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.arcturus.haven.R;
import com.arcturus.haven.provisioning.ShizukuAppStop;
import com.arcturus.haven.services.IAppInstallCallback;
import com.arcturus.haven.services.IGetAppsCallback;
import com.arcturus.haven.services.ILoadIconCallback;
import com.arcturus.haven.services.IHavenService;
import com.arcturus.haven.services.HavenService;
import com.arcturus.haven.util.ApplicationInfoWrapper;
import com.arcturus.haven.util.FreezeGroups;
import com.arcturus.haven.util.Utility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class AppListFragment extends BaseFragment {
    // Menu Items
    private static final int MENU_ITEM_CLONE = 10001;
    private static final int MENU_ITEM_UNINSTALL = 10002;
    private static final int MENU_ITEM_FREEZE = 10003;
    private static final int MENU_ITEM_UNFREEZE = 10004;
    private static final int MENU_ITEM_LAUNCH = 10005;
    private static final int MENU_ITEM_CREATE_UNFREEZE_SHORTCUT = 10006;
    private static final int MENU_ITEM_AUTO_FREEZE = 10007;
    private static final int MENU_ITEM_ALLOW_CROSS_PROFILE_WIDGET = 10008;
    private static final int MENU_ITEM_ALLOW_CROSS_PROFILE_INTERACTION = 10009;
    private static final int MENU_ITEM_MANAGE_APP_RESTRICTIONS = 10010;
    private static final int MENU_ITEM_FREEZE_SELECTED = 10011;
    private static final int MENU_ITEM_PERMISSIONS = 10012;
    private static final int MENU_ITEM_SUSPEND = 10013;
    private static final int MENU_ITEM_SHIZUKU_STOP = 10014;

    private IHavenService mService = null;
    private boolean mIsRemote = false;
    private boolean mRefreshing = false;
    private int mRefreshAttempt;
    private Drawable mDefaultIcon = null;
    private PopupMenu mAppMenu;

    // Cache of allowed Cross-profile widget providers
    // Only useful if this fragment manages the work profile
    private Set<String> mCrossProfileWidgetProviders = new HashSet<>();

    // Packages allowed to interact across profiles
    private Set<String> mCrossProfilePackages = new HashSet<>();

    // Views
    private RecyclerView mList = null;
    private AppListAdapter mAdapter = null;
    private SwipeRefreshLayout mSwipeRefresh = null;

    // Variable to store the current action mode object if any
    private ActionMode mActionMode = null;

    static AppListFragment newInstance(IHavenService service, boolean isRemote) {
        AppListFragment fragment = new AppListFragment();
        Bundle args = new Bundle();
        args.putBinder("service", service.asBinder());
        args.putBoolean("is_remote", isRemote);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mDefaultIcon = getActivity().getPackageManager().getDefaultActivityIcon();
        IBinder service = getArguments().getBinder("service");
        mService = IHavenService.Stub.asInterface(service);
        mIsRemote = getArguments().getBoolean("is_remote");
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    public void onPause() {
        super.onPause();
        if (mAppMenu != null) mAppMenu.dismiss();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_list, container, false);

        // Save the views
        mList = view.findViewById(R.id.fragment_list_recycler_view);
        mSwipeRefresh = view.findViewById(R.id.fragment_swipe_refresh);
        mAdapter = new AppListAdapter(mService, mDefaultIcon);
        mAdapter.setContextMenuHandler(this::showAppMenu);
        if (mIsRemote) {
            // Allow multi-select actions if this is in the work profile
            // to allow things like multi-app unfreeze shortcuts
            mAdapter.allowMultiSelect();
            mAdapter.setActionModeHandler(this::createMultiSelectActionMode);
            mAdapter.setActionModeCancelHandler(() -> {
                if (mActionMode != null) {
                    mActionMode.finish();
                }
            });
        }
        mList.setAdapter(mAdapter);
        mList.setLayoutManager(new LinearLayoutManager(getActivity()));
        mList.setHasFixedSize(true);

        mSwipeRefresh.setColorSchemeColors(
                ContextCompat.getColor(requireContext(), R.color.md_theme_primary),
                ContextCompat.getColor(requireContext(), R.color.md_theme_secondary),
                ContextCompat.getColor(requireContext(), R.color.md_theme_tertiary));
        mSwipeRefresh.setProgressBackgroundColorSchemeColor(
                ContextCompat.getColor(requireContext(), R.color.md_theme_surfaceContainerHigh));
        mSwipeRefresh.setOnRefreshListener(this::refresh);
        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        MainUiViewModel model = new ViewModelProvider(requireActivity()).get(MainUiViewModel.class);
        model.searchQuery().observe(getViewLifecycleOwner(), query -> {
            String filter = query == null || query.isEmpty() ? null : query;
            mAdapter.setSearchQuery(filter);
        });
        model.refreshRequests().observe(getViewLifecycleOwner(), request -> {
            if (request != null && request.isRemoteProfile() == mIsRemote && request.markHandled()) {
                refresh();
            }
        });
    }

    void refresh() {
        if (mAdapter == null) return;
        if (mRefreshing) return;
        if (mAdapter.isMultiSelectMode()) {
            mSwipeRefresh.setRefreshing(false);
            return; // Disallow refreshing when we are multi-selecting
        }
        mRefreshing = true;
        SwipeRefreshLayout progress = mSwipeRefresh;
        progress.setRefreshing(true);
        int attempt = ++mRefreshAttempt;
        Runnable timeout = () -> {
            if (attempt == mRefreshAttempt && mRefreshing) showAppRefreshFailure();
        };
        progress.postDelayed(timeout, 15_000);

        try {
            mService.getApps(new IGetAppsCallback.Stub() {
                @Override
                public void callback(List<ApplicationInfoWrapper> apps) {
                    if (apps == null) {
                        runOnUiThread(timeout);
                        return;
                    }
                    boolean partial = false;
                    if (mIsRemote) {
                        try {
                            partial = mService.isWorkInventoryPartial();
                        } catch (RemoteException | RuntimeException e) {
                            android.util.Log.w("HaveS", "Could not verify work inventory completeness", e);
                            partial = true;
                        }
                    }
                    boolean inventoryPartial = partial;
                    runOnUiThread(() -> {
                        if (attempt != mRefreshAttempt || !mRefreshing || getView() == null) return;
                        progress.removeCallbacks(timeout);
                        progress.setRefreshing(false);
                        mAdapter.setData(apps);
                        mRefreshing = false;
                        if (inventoryPartial) {
                            Toast.makeText(requireContext(), R.string.work_inventory_partial,
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    if (mIsRemote) refreshCrossProfileOptions(attempt);
                }
            }, ((MainActivity) requireActivity()).mShowAll);
        } catch (RemoteException | SecurityException | IllegalStateException e) {
            progress.removeCallbacks(timeout);
            showAppRefreshFailure();
        }
    }

    private void refreshCrossProfileOptions(int attempt) {
        List<String> widgets = Collections.emptyList();
        List<String> packages = Collections.emptyList();
        try {
            widgets = mService.getCrossProfileWidgetProviders();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                packages = mService.getCrossProfilePackages();
            }
        } catch (RemoteException | RuntimeException ignored) {
            // An optional vendor policy must not prevent the app inventory from loading.
        }
        List<String> refreshedWidgets = widgets;
        List<String> refreshedPackages = packages;
        runOnUiThread(() -> {
            if (attempt != mRefreshAttempt || getView() == null) return;
            mCrossProfileWidgetProviders.clear();
            if (refreshedWidgets != null) mCrossProfileWidgetProviders.addAll(refreshedWidgets);
            mCrossProfilePackages.clear();
            if (refreshedPackages != null) mCrossProfilePackages.addAll(refreshedPackages);
        });
    }

    @Override
    public void onDestroyView() {
        mRefreshAttempt++;
        mRefreshing = false;
        super.onDestroyView();
    }

    private void showAppRefreshFailure() {
        mRefreshing = false;
        if (getView() == null) return;
        mSwipeRefresh.setRefreshing(false);
        if (mIsRemote) {
            ((MainActivity) requireActivity()).onWorkInventoryUnavailable();
        } else {
            Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    // Enter multi-select mode for work profile
    boolean createMultiSelectActionMode() {
        mActionMode = ((AppCompatActivity) getActivity()).startSupportActionMode(new ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                menu.add(Menu.NONE, MENU_ITEM_FREEZE_SELECTED, Menu.NONE, R.string.freeze_app)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
                menu.add(Menu.NONE, MENU_ITEM_CREATE_UNFREEZE_SHORTCUT, Menu.NONE, R.string.create_unfreeze_shortcut)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
                return true;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                mode.setTitle(R.string.batch_operation);
                return true;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                List<ApplicationInfoWrapper> list = mAdapter.getSelectedItems();
                if (list == null || list.isEmpty()) {
                    return false;
                }

                switch (item.getItemId()) {
                    case MENU_ITEM_FREEZE_SELECTED:
                        freezeSelected(list);
                        mode.finish();
                        return true;
                    case MENU_ITEM_CREATE_UNFREEZE_SHORTCUT:
                        // When multiple apps are selected for creating unfreeze & launch shortcut
                        // the shortcut will launch the first one, before which all the others
                        // will be unfrozen. This helps apps that has dependency relationships.
                        loadIconAndAddUnfreezeShortcut(list.get(0), list);
                        mode.finish();
                        return true;
                }

                return false;
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
                mActionMode = null;
                mAdapter.cancelMultiSelectMode();
            }
        });
        return true;
    }

    private void showAppMenu(ApplicationInfoWrapper app, View anchor) {
        if (mAppMenu != null) mAppMenu.dismiss();
        PopupMenu popup = new PopupMenu(requireContext(), anchor);
        mAppMenu = popup;
        populateAppMenu(popup.getMenu(), app);
        popup.setOnMenuItemClickListener(item -> onAppMenuItemSelected(item, app));
        popup.setOnDismissListener(ignored -> {
            if (mAppMenu == popup) mAppMenu = null;
        });
        popup.show();
    }

    private void changeFreeze(ApplicationInfoWrapper app, boolean freeze) {
        boolean changed = false;
        try {
            changed = freeze ? mService.freezeApp(app) : mService.unfreezeApp(app);
        } catch (RemoteException ignored) {
            // The work profile may have gone offline.
        }
        int message = changed ? (freeze ? R.string.freeze_success : R.string.unfreeze_success)
                : R.string.freeze_state_failed;
        Toast.makeText(requireContext(), getString(message, app.getLabel()), Toast.LENGTH_SHORT).show();
        refresh();
    }

    private void freezeSelected(List<ApplicationInfoWrapper> apps) {
        List<String> packages = new ArrayList<>();
        for (ApplicationInfoWrapper app : apps) {
            if (!app.isSystem()) packages.add(app.getPackageName());
        }
        if (packages.isEmpty()) {
            Toast.makeText(requireContext(), R.string.freeze_all_partial, Toast.LENGTH_SHORT).show();
            return;
        }

        View currentView = requireView();
        int requested = apps.size();
        new Thread(() -> {
            int changed;
            try {
                changed = mService.freezeWorkApps(packages);
            } catch (RemoteException | SecurityException e) {
                changed = 0;
            }
            int message = changed == requested ? R.string.freeze_all_success : R.string.freeze_all_partial;
            currentView.post(() -> {
                if (getView() != currentView || !isAdded()) return;
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
                refresh();
            });
        }, "Haven freeze selected").start();
    }

    private void launchWorkApp(ApplicationInfoWrapper app) {
        Intent intent = new Intent(DummyActivity.UNFREEZE_AND_LAUNCH);
        intent.setComponent(new ComponentName(requireContext(), DummyActivity.class));
        intent.putExtra("packageName", app.getPackageName());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        DummyActivity.registerSameProcessRequest(intent);
        startActivity(intent);
    }

    private void populateAppMenu(Menu menu, ApplicationInfoWrapper app) {

        if (mIsRemote) {
            if (!app.isSystem())
                menu.add(Menu.NONE, MENU_ITEM_CLONE, Menu.NONE, R.string.clone_to_main_profile);
            // Freezing / Unfreezing is only available in profiles that we can control
            if (app.isRestricted()) {
                menu.add(Menu.NONE, MENU_ITEM_UNFREEZE, Menu.NONE, R.string.unfreeze_app);
                menu.add(Menu.NONE, MENU_ITEM_LAUNCH, Menu.NONE, R.string.unfreeze_and_launch);
            } else {
                if (!app.isSystem()) {
                    menu.add(Menu.NONE, MENU_ITEM_SUSPEND, Menu.NONE, R.string.suspend_work_app);
                    menu.add(Menu.NONE, MENU_ITEM_FREEZE, Menu.NONE, R.string.freeze_work_app_and_hide_icon);
                }
                menu.add(Menu.NONE, MENU_ITEM_LAUNCH, Menu.NONE, R.string.launch);
            }
            if (!app.isSystem() && !app.isHidden()
                    && ShizukuAppStop.isAvailable()) {
                menu.add(Menu.NONE, MENU_ITEM_SHIZUKU_STOP, Menu.NONE, R.string.shizuku_stop_work_app);
            }
            menu.add(Menu.NONE, MENU_ITEM_PERMISSIONS, Menu.NONE, R.string.work_policy_app_permissions);
            boolean autoFreezeEnabled = FreezeGroups.enabledPackages().contains(app.getPackageName());
            if (!app.isSystem() || autoFreezeEnabled) {
                menu.add(Menu.NONE, MENU_ITEM_AUTO_FREEZE, Menu.NONE, R.string.auto_freeze)
                        .setCheckable(true).setChecked(autoFreezeEnabled);
            }
            // Cross-profile widget / packages settings is also limited to work profile
            MenuItem crossProfileWidget =
                    menu.add(Menu.NONE, MENU_ITEM_ALLOW_CROSS_PROFILE_WIDGET, Menu.NONE,
                            R.string.allow_cross_profile_widgets);
            crossProfileWidget.setCheckable(true);
            crossProfileWidget.setChecked(
                    mCrossProfileWidgetProviders.contains(app.getPackageName()));

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                MenuItem crossProfileInteraction =
                        menu.add(Menu.NONE, MENU_ITEM_ALLOW_CROSS_PROFILE_INTERACTION, Menu.NONE,
                                R.string.allow_cross_profile_interaction);
                crossProfileInteraction.setCheckable(true);
                crossProfileInteraction.setChecked(
                        mCrossProfilePackages.contains(app.getPackageName()));
            }

            if (!app.isHidden()) {
                menu.add(Menu.NONE, MENU_ITEM_MANAGE_APP_RESTRICTIONS, Menu.NONE,
                        R.string.manage_app_restrictions);
            }

            menu.add(Menu.NONE, MENU_ITEM_CREATE_UNFREEZE_SHORTCUT, Menu.NONE, R.string.create_unfreeze_shortcut);
        } else {
            menu.add(Menu.NONE, MENU_ITEM_CLONE, Menu.NONE, R.string.clone_to_work_profile);
        }

        if (!app.isSystem()) {
            menu.add(Menu.NONE, MENU_ITEM_UNINSTALL, Menu.NONE, R.string.uninstall_app);
        }

    }

    private boolean onAppMenuItemSelected(MenuItem item, ApplicationInfoWrapper app) {

        switch (item.getItemId()) {
            case MENU_ITEM_CLONE:
                if (Utility.isMIUI() && !app.isSystem()) {
                    // Cannot clone non-system apps on MIUI
                    new MaterialAlertDialogBuilder(requireContext())
                            .setMessage(R.string.miui_cannot_clone)
                            .setPositiveButton(android.R.string.ok, null)
                            .setNegativeButton(R.string.continue_anyway, (diag, button) ->
                                    installOrUninstall(app, true))
                            .show();
                } else {
                    installOrUninstall(app, true);
                }
                return true;
            case MENU_ITEM_UNINSTALL:
                installOrUninstall(app, false);
                return true;
            case MENU_ITEM_FREEZE:
            case MENU_ITEM_UNFREEZE:
                changeFreeze(app, item.getItemId() == MENU_ITEM_FREEZE);
                return true;
            case MENU_ITEM_SHIZUKU_STOP:
                ShizukuAppStop.stop(requireActivity(), mService, app.getPackageName(),
                        app.getLabel(), () -> {
                            if (isAdded() && getView() != null) refresh();
                        });
                return true;
            case MENU_ITEM_SUSPEND:
                boolean suspended;
                try {
                    suspended = mService.suspendWorkApp(app.getPackageName());
                } catch (RemoteException | SecurityException ignored) {
                    suspended = false;
                }
                Toast.makeText(requireContext(), getString(
                        suspended ? R.string.suspend_work_app_success : R.string.freeze_state_failed,
                        app.getLabel()), Toast.LENGTH_SHORT).show();
                refresh();
                return true;
            case MENU_ITEM_LAUNCH:
                launchWorkApp(app);
                return true;
            case MENU_ITEM_CREATE_UNFREEZE_SHORTCUT:
                loadIconAndAddUnfreezeShortcut(app, null);
                return true;
            case MENU_ITEM_PERMISSIONS:
                WorkAppPermissionSheet.show(requireActivity(), mService, app.getPackageName(),
                        app.getLabel(), null);
                return true;
            case MENU_ITEM_AUTO_FREEZE:
                boolean orig = FreezeGroups.enabledPackages().contains(app.getPackageName());

                if (!orig) {
                    FreezeGroups.addApp(app.getPackageName());
                } else {
                    try {
                        mService.cancelPendingAutoFreeze(Collections.singletonList(app.getPackageName()));
                        FreezeGroups.removeApp(app.getPackageName(), true);
                    } catch (RemoteException | SecurityException ignored) {
                        Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show();
                    }
                }
                return true;
            case MENU_ITEM_ALLOW_CROSS_PROFILE_WIDGET: {
                boolean newState = !item.isChecked();
                try {
                    if (mService.setCrossProfileWidgetProviderEnabled(app.getPackageName(), newState)) {
                        item.setChecked(newState);

                        // Update the cached list of all cross-profile widget providers
                        if (newState) {
                            mCrossProfileWidgetProviders.add(app.getPackageName());
                        } else {
                            mCrossProfileWidgetProviders.remove(app.getPackageName());
                        }
                    }
                } catch (RemoteException e) {

                }
                return true;
            }
            case MENU_ITEM_MANAGE_APP_RESTRICTIONS:
                showManagedApplicationRestrictions(app.getPackageName(), app.getLabel());
                return true;
            case MENU_ITEM_ALLOW_CROSS_PROFILE_INTERACTION: {
                boolean newState = !item.isChecked();
                if (newState) {
                    mCrossProfilePackages.add(app.getPackageName());
                } else {
                    mCrossProfilePackages.remove(app.getPackageName());
                }
                try {
                    mService.setCrossProfilePackages(new ArrayList<>(mCrossProfilePackages));
                    item.setChecked(newState);
                } catch (RemoteException ignored) {

                }
                return true;
            }
        }

        return false;
    }

    private void showManagedApplicationRestrictions(String packageName, String appLabel) {
        if (getActivity() != null) {
            ManagedRestrictionsDialog.show(requireActivity(), mService, packageName, appLabel, true);
        }
    }

    void installOrUninstall(final ApplicationInfoWrapper app, final boolean isInstall) {
        IAppInstallCallback.Stub callback = new IAppInstallCallback.Stub() {
            @Override
            public void callback(int result) {
                runOnUiThread(() ->
                        installAppCallback(result, app, isInstall));
            }
        };

        try {
            if (isInstall) {
                ((MainActivity) getActivity()).getOtherService(mIsRemote)
                        .installApp(app, callback);
            } else {
                mService.uninstallApp(app, callback);
            }
        } catch (RemoteException | SecurityException | IllegalStateException e) {
            Toast.makeText(requireContext(), R.string.work_service_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    void installAppCallback(int result, ApplicationInfoWrapper app, boolean isInstall) {
        if (result == Activity.RESULT_OK) {
            if (mIsRemote && !isInstall) {
                FreezeGroups.removeApp(app.getPackageName(), false);
            }
            String message = getString(isInstall ? R.string.clone_success : R.string.uninstall_success);
            message = String.format(message, app.getLabel());
            Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
            refresh();
        } else if (result == HavenService.RESULT_CANNOT_INSTALL_SYSTEM_APP) {
            Toast.makeText(getContext(),
                    getString(isInstall ? R.string.clone_fail_system_app :
                            R.string.uninstall_fail_system_app), Toast.LENGTH_SHORT).show();
        } else {
            int message = result == HavenService.RESULT_PACKAGE_OPERATION_FAILED
                    ? R.string.app_operation_failed : R.string.app_operation_cancelled;
            Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
        }
    }

    void loadIconAndAddUnfreezeShortcut(final ApplicationInfoWrapper app, final List<ApplicationInfoWrapper> linkedApps) {
        try {
            // Call the service to load the latest icon
            mService.loadIcon(app, new ILoadIconCallback.Stub() {
                @Override
                public void callback(Bitmap icon) {
                    runOnUiThread(() -> addUnfreezeShortcut(app, linkedApps, icon));
                }
            });
        } catch (RemoteException | SecurityException e) {
            addUnfreezeShortcut(app, linkedApps, null);
        }
    }

    void addUnfreezeShortcut(ApplicationInfoWrapper app, List<ApplicationInfoWrapper> linkedApps, Bitmap icon) {
        if (getView() == null || !isAdded()) return;
        String id = "Haven-" + app.getPackageName();
        // First, create an Intent to be sent when clicking on the shortcut
        Intent launchIntent = new Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH);
        launchIntent.setComponent(new ComponentName(getContext(), DummyActivity.class));
        launchIntent.putExtra("packageName", app.getPackageName());
        if (linkedApps != null) {
            String appListStr = linkedApps.stream()
                    .map(ApplicationInfoWrapper::getPackageName).collect(Collectors.joining(","));
            id += appListStr.hashCode();
            // Multiple apps can be added so that
            // these "linked" apps are all unfrozen
            // before launching the main app
            // Note: PersistableBundle doesn't support String array lists inside them
            launchIntent.putExtra("linkedPackages", appListStr);
        }
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        // Then tell the launcher to add the shortcut
        Utility.createLauncherShortcut(getContext(), launchIntent,
                icon == null ? Icon.createWithResource(requireContext(), R.mipmap.ic_launcher_egg)
                        : Icon.createWithBitmap(icon), id,
                app.getLabel());
    }
}
