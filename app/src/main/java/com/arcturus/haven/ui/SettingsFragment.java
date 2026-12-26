package com.arcturus.haven.ui;

import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import androidx.preference.CheckBoxPreference;
import androidx.preference.DropDownPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.arcturus.haven.R;
import com.arcturus.haven.core.HavenExperienceMode;
import com.arcturus.haven.core.HavenModePreferences;
import com.arcturus.haven.services.IHavenService;
import com.arcturus.haven.util.LocalStorageManager;
import com.arcturus.haven.util.SettingsManager;
import com.arcturus.haven.util.Utility;

import java.util.Arrays;

public class SettingsFragment extends SettingsPageFragment implements Preference.OnPreferenceChangeListener {
    private static final String SETTINGS_EXPERIENCE_MODE = "settings_experience_mode";
    private static final String SETTINGS_CROSS_PROFILE_FILE_CHOOSER = "settings_cross_profile_file_chooser";
    private static final String SETTINGS_CROSS_PROFILE_PICKER = "settings_cross_profile_picker";
    private static final String SETTINGS_BLOCK_CONTACTS_SEARCHING = "settings_block_contacts_searching";
    private static final String SETTINGS_AUTO_FREEZE_SERVICE = "settings_auto_freeze_service";
    private static final String SETTINGS_AUTO_FREEZE_DELAY = "settings_auto_freeze_delay";
    private static final String SETTINGS_SKIP_FOREGROUND = "settings_dont_freeze_foreground";
    private static final String SETTINGS_PAYMENT_STUB = "settings_payment_stub";

    private static final int[] AUTO_FREEZE_DELAY_SECONDS = new int[]{0, 60, 2 * 60, 5 * 60};

    private SettingsManager mManager = SettingsManager.getInstance();
    private IHavenService mServiceWork = null;
    private boolean mSupportsFileShuttle;

    private CheckBoxPreference mPrefCrossProfileFileChooser = null;
    private CheckBoxPreference mPrefCrossProfilePicker = null;
    private CheckBoxPreference mPrefBlockContactsSearching = null;
    private CheckBoxPreference mPrefAutoFreezeService = null;
    private CheckBoxPreference mPrefSkipForeground = null;
    private CheckBoxPreference mPrefPaymentStub = null;
    private CheckBoxPreference mPrefWorkDebugging = null;

    private DropDownPreference mPrefAutoFreezeDelay = null;

    @Override
    protected boolean getHighlightFirstPreference() {
        return true;
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        SwitchPreferenceCompat monitor = findPreference("settings_work_monitor");
        WorkMonitoringControl.bind(this, monitor);
    }

    @Override
    public void onCreatePreferences(Bundle bundle, String s) {
        addPreferencesFromResource(R.xml.preferences_settings);
        mServiceWork = SettingsActivity.workService(requireActivity().getIntent());
        findPreference("settings_work_profile_policies").setOnPreferenceClickListener(ignored -> {
            ((SettingsActivity) requireActivity()).openPage(new WorkProfilePoliciesFragment());
            return true;
        });

        // Set experience mode switcher
        Preference modePref = findPreference(SETTINGS_EXPERIENCE_MODE);
        if (modePref != null) {
            modePref.setSummary(modeLabel(HavenModePreferences.getMode(requireContext())));
            modePref.setOnPreferenceClickListener(pref -> {
                Intent modeIntent = new Intent(requireContext(), WelcomeModeActivity.class);
                modeIntent.putExtra(WelcomeModeActivity.EXTRA_RECONFIGURE, true);
                startActivity(modeIntent);
                return true;
            });
        }

        findPreference("settings_freeze_groups").setOnPreferenceClickListener(ignored -> {
            ((SettingsActivity) requireActivity()).openPage(new FreezeGroupsFragment());
            return true;
        });
        Preference background = findPreference("settings_work_background");
        background.setOnPreferenceClickListener(ignored -> {
            ((SettingsActivity) requireActivity()).openPage(new WorkBackgroundFragment());
            return true;
        });

        findPreference("settings_work_cleanup_scope").setOnPreferenceClickListener(ignored -> {
            ((SettingsActivity) requireActivity()).openPage(WorkBackgroundFragment.forCleanupScope());
            return true;
        });

        // === Interactions ===
        mPrefCrossProfileFileChooser = (CheckBoxPreference) findPreference(SETTINGS_CROSS_PROFILE_FILE_CHOOSER);
        mPrefCrossProfileFileChooser.setChecked(mManager.getCrossProfileFileChooserEnabled());
        mPrefCrossProfileFileChooser.setOnPreferenceChangeListener(this);
        mPrefCrossProfilePicker = (CheckBoxPreference) findPreference(SETTINGS_CROSS_PROFILE_PICKER);
        mPrefCrossProfilePicker.setChecked(mManager.getCrossProfilePickerEnabled());
        mPrefCrossProfilePicker.setOnPreferenceChangeListener(this);
        mPrefBlockContactsSearching = (CheckBoxPreference) findPreference(SETTINGS_BLOCK_CONTACTS_SEARCHING);
        mPrefBlockContactsSearching.setChecked(mManager.getBlockContactsSearchingEnabled());
        mPrefBlockContactsSearching.setOnPreferenceChangeListener(this);
        mPrefPaymentStub = (CheckBoxPreference) findPreference(SETTINGS_PAYMENT_STUB);
        mPrefPaymentStub.setChecked(mManager.getPaymentStubEnabled());
        mPrefPaymentStub.setOnPreferenceChangeListener(this);
        Preference shizukuSetup = findPreference("settings_shizuku_setup");
        shizukuSetup.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S);
        shizukuSetup.setOnPreferenceClickListener(ignored -> {
            startActivity(new Intent(requireContext(), SetupWizardActivity.class)
                    .setAction(SetupWizardActivity.ACTION_SHIZUKU_SETUP));
            return true;
        });
        mPrefWorkDebugging = findPreference("settings_work_debugging");
        mPrefWorkDebugging.setOnPreferenceChangeListener(this);

        // === Services ===
        mPrefAutoFreezeService = (CheckBoxPreference) findPreference(SETTINGS_AUTO_FREEZE_SERVICE);
        mPrefAutoFreezeService.setChecked(mManager.getAutoFreezeServiceEnabled());
        mPrefAutoFreezeService.setOnPreferenceChangeListener(this);
        mPrefAutoFreezeDelay = findPreference(SETTINGS_AUTO_FREEZE_DELAY);
        mPrefAutoFreezeDelay.setOnPreferenceChangeListener(this);
        mPrefAutoFreezeDelay.setEntries(Arrays.stream(AUTO_FREEZE_DELAY_SECONDS).mapToObj((it) -> getString(R.string.format_minutes, it / 60)).toArray(String[]::new));
        mPrefAutoFreezeDelay.setEntryValues(Arrays.stream(AUTO_FREEZE_DELAY_SECONDS).mapToObj(String::valueOf).toArray(String[]::new));
        updateAutoFreezeDelay();
        mPrefSkipForeground = (CheckBoxPreference) findPreference(SETTINGS_SKIP_FOREGROUND);
        mPrefSkipForeground.setChecked(mManager.getSkipForegroundEnabled());
        mPrefSkipForeground.setOnPreferenceChangeListener(this);

        ActivityManager activityManager = requireContext().getSystemService(ActivityManager.class);
        mSupportsFileShuttle = Build.VERSION.SDK_INT != Build.VERSION_CODES.Q
                && activityManager != null && !activityManager.isLowRamDevice();
    }

    @Override
    public void onResume() {
        super.onResume();
        mServiceWork = SettingsActivity.workService(requireActivity().getIntent());
        refreshWorkDebugging();
        refreshProfilePreferences();
        Preference modePref = findPreference(SETTINGS_EXPERIENCE_MODE);
        if (modePref != null) {
            modePref.setSummary(modeLabel(HavenModePreferences.getMode(requireContext())));
        }
        findPreference("settings_work_cleanup_scope").setSummary(
                getString(WorkBackgroundFragment.getCleanupScopeSummary(requireContext())));
    }

    private void refreshProfilePreferences() {
        Bundle snapshot = null;
        try {
            if (mServiceWork != null) snapshot = mServiceWork.getWorkProfilePreferences();
        } catch (RemoteException | SecurityException | IllegalStateException ignored) {
            // Profiles running an earlier version or disconnected cannot acknowledge changes.
        }
        boolean connected = snapshot != null;
        mPrefCrossProfileFileChooser.setEnabled(connected && mSupportsFileShuttle);
        mPrefCrossProfilePicker.setEnabled(connected);
        mPrefBlockContactsSearching.setEnabled(connected);
        mPrefAutoFreezeService.setEnabled(connected);
        mPrefAutoFreezeDelay.setEnabled(connected);
        mPrefSkipForeground.setEnabled(connected);
        mPrefCrossProfileFileChooser.setSummary(connected
                ? R.string.settings_cross_profile_file_chooser_desc : R.string.settings_work_preference_failed);
        mPrefCrossProfilePicker.setSummary(connected
                ? R.string.settings_cross_profile_picker_desc : R.string.settings_work_preference_failed);
        mPrefBlockContactsSearching.setSummary(connected
                ? R.string.settings_block_contacts_searching_desc : R.string.settings_work_preference_failed);
        mPrefAutoFreezeService.setSummary(connected
                ? R.string.settings_auto_freeze_service_desc : R.string.settings_work_preference_failed);
        mPrefSkipForeground.setSummary(connected
                ? R.string.settings_dont_freeze_foreground_desc : R.string.settings_work_preference_failed);
        if (!connected) {
            mPrefAutoFreezeDelay.setSummary(R.string.settings_work_preference_failed);
            return;
        }

        boolean fileShuttle = snapshot.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER);
        if (fileShuttle != mManager.getCrossProfileFileChooserEnabled()) {
            mManager.setCrossProfileFileChooserEnabled(fileShuttle);
        }
        mManager.setCrossProfilePickerEnabled(snapshot.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_PICKER));
        mManager.setBlockContactsSearchingEnabled(snapshot.getBoolean(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING));
        mManager.setAutoFreezeServiceEnabled(snapshot.getBoolean(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE));
        mManager.setSkipForegroundEnabled(snapshot.getBoolean(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND));
        mManager.setAutoFreezeDelay(snapshot.getInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY));
        mPrefCrossProfileFileChooser.setChecked(mManager.getCrossProfileFileChooserEnabled());
        mPrefCrossProfilePicker.setChecked(mManager.getCrossProfilePickerEnabled());
        mPrefBlockContactsSearching.setChecked(mManager.getBlockContactsSearchingEnabled());
        mPrefAutoFreezeService.setChecked(mManager.getAutoFreezeServiceEnabled());
        mPrefSkipForeground.setChecked(mManager.getSkipForegroundEnabled());
        updateAutoFreezeDelay();
    }

    private int modeLabel(HavenExperienceMode mode) {
        if (mode == HavenExperienceMode.LAUNCHER_ONLY) return R.string.welcome_mode_launcher_title;
        if (mode == HavenExperienceMode.ISOLATION_ONLY) return R.string.welcome_mode_isolation_title;
        return R.string.welcome_mode_both_title;
    }

    private void updateAutoFreezeDelay() {
        int seconds = mManager.getAutoFreezeDelay();
        mPrefAutoFreezeDelay.setValue(String.valueOf(seconds));
        mPrefAutoFreezeDelay.setSummary(getString(R.string.format_minutes, seconds / 60));
    }

    private void refreshWorkDebugging() {
        mPrefWorkDebugging.setEnabled(false);
        if (mServiceWork != null) {
            try {
                mPrefWorkDebugging.setChecked(mServiceWork.isWorkProfileDebuggingAllowed());
                mPrefWorkDebugging.setSummary(R.string.settings_work_debugging_desc);
                mPrefWorkDebugging.setEnabled(true);
                return;
            } catch (RemoteException | SecurityException | IllegalStateException e) {
                // The profile can disconnect while Settings remains open.
            }
        }
        mPrefWorkDebugging.setChecked(false);
        mPrefWorkDebugging.setSummary(R.string.work_service_unavailable);
    }

    private void setWorkDebugging(boolean allowed) {
        boolean applied = false;
        try {
            applied = mServiceWork != null && mServiceWork.setWorkProfileDebuggingAllowed(allowed);
        } catch (RemoteException | SecurityException | IllegalStateException e) {
            // Refresh the displayed policy even if applying it failed.
        }
        refreshWorkDebugging();
        if (!applied) {
            Toast.makeText(requireContext(), R.string.settings_work_debugging_failed, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public boolean onPreferenceChange(Preference preference, Object newState) {
        if (preference == mPrefWorkDebugging) {
            if ((boolean) newState) {
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.settings_work_debugging)
                        .setMessage(R.string.settings_work_debugging_warning)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.first_run_alert_continue, (dialog, which) -> setWorkDebugging(true))
                        .show();
            } else {
                setWorkDebugging(false);
            }
            return false;
        }
        if (preference == mPrefCrossProfileFileChooser) {
            boolean enabled = (boolean) newState;
            if (!enabled) {
                if (!applyWorkSetting(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER, false ? 1 : 0)) return false;
                mManager.setCrossProfileFileChooserEnabled(false);
                return true;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Request all files permission on R and beyond
                boolean hasPermission = ensureSpecialAccessPermission(() -> {
                    try {
                        return mServiceWork.hasAllFileAccessPermission() && Utility.checkAllFileAccessPermission();
                    } catch (RemoteException | SecurityException | IllegalStateException e) {
                        return false;
                    }
                }, R.string.request_storage_manager, Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);

                if (!hasPermission) {
                    return false;
                }

                // Also needs system alert window permission
                // because File Shuttle needs to start activities in the background
                // We cannot do the same notification trick as in initial setup
                // because it would be too annoying having to click a notification
                // every time a user tries to use File Shuttle.
                // NOTE: Enabling this permission may mask some bugs with background
                // activities. Always test with this disabled.
                hasPermission = ensureSpecialAccessPermission(() -> {
                    try {
                        return mServiceWork.hasSystemAlertPermission() && Utility.checkSystemAlertPermission(getContext());
                    } catch (RemoteException | SecurityException | IllegalStateException e) {
                        return false;
                    }
                }, R.string.request_system_alert, Settings.ACTION_MANAGE_OVERLAY_PERMISSION);

                if (!hasPermission) {
                    return false;
                }
            }

            if (!applyWorkSetting(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER, true ? 1 : 0)) return false;
            mManager.setCrossProfileFileChooserEnabled(true);
            return true;
        } else if (preference == mPrefCrossProfilePicker) {
            if (!applyWorkSetting(LocalStorageManager.PREF_CROSS_PROFILE_PICKER, newState == Boolean.TRUE ? 1 : 0)) return false;
            mManager.setCrossProfilePickerEnabled((boolean) newState);
            return true;
        } else if (preference == mPrefBlockContactsSearching) {
            if (!applyWorkSetting(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING, newState == Boolean.TRUE ? 1 : 0)) return false;
            mManager.setBlockContactsSearchingEnabled((boolean) newState);
            return true;
        } else if (preference == mPrefAutoFreezeService) {
            if (!applyWorkSetting(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE, newState == Boolean.TRUE ? 1 : 0)) return false;
            mManager.setAutoFreezeServiceEnabled((boolean) newState);
            return true;
        } else if (preference == mPrefAutoFreezeDelay) {
            int delay = Integer.parseInt((String) newState);
            if (!applyWorkSetting(LocalStorageManager.PREF_AUTO_FREEZE_DELAY, delay)) return false;
            mManager.setAutoFreezeDelay(delay);
            updateAutoFreezeDelay();
            return true;
        } else if (preference == mPrefSkipForeground) {
            boolean enabled = (boolean) newState;
            if (!enabled) {
                if (!applyWorkSetting(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND, false ? 1 : 0)) return false;
                mManager.setSkipForegroundEnabled(false);
                return true;
            }

            boolean hasPermission = ensureSpecialAccessPermission(() -> {
                try {
                    return mServiceWork.hasUsageStatsPermission() && Utility.checkUsageStatsPermission(getContext());
                } catch (RemoteException | SecurityException | IllegalStateException e) {
                    return false;
                }
            }, R.string.request_usage_stats, Settings.ACTION_USAGE_ACCESS_SETTINGS);

            if (!hasPermission)
                return false;

            if (!applyWorkSetting(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND, true ? 1 : 0)) return false;
            mManager.setSkipForegroundEnabled(true);
            return true;
        } else if (preference == mPrefPaymentStub) {
            mManager.setPaymentStubEnabled((boolean) newState);
            return true;
        } else {
            return false;
        }
    }

    private boolean applyWorkSetting(String key, int value) {
        try {
            if (mServiceWork != null && mServiceWork.applyProfilePreference(key, value)) return true;
        } catch (RemoteException | SecurityException | IllegalStateException ignored) {
            // Keep the parent profile's saved preference when the work profile did not accept it.
        }
        Toast.makeText(requireContext(), R.string.settings_work_preference_failed, Toast.LENGTH_LONG).show();
        return false;
    }

    private interface CheckPermissionCallback {
        boolean check();
    }

    private boolean ensureSpecialAccessPermission(CheckPermissionCallback checkPermission, int alertRes, String settingsAction) {
        if (!checkPermission.check()) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(alertRes)
                    .setPositiveButton(android.R.string.ok,
                            (dialog, which) -> {
                                try {
                                    startActivity(new Intent(settingsAction));
                                } catch (ActivityNotFoundException | SecurityException e) {
                                    Toast.makeText(requireContext(), R.string.settings_system_page_unavailable,
                                            Toast.LENGTH_SHORT).show();
                                }
                            })
                    .setNegativeButton(android.R.string.cancel,
                            (dialog, which) -> dialog.dismiss())
                    .show();
            return false;
        } else {
            return true;
        }
    }
}
