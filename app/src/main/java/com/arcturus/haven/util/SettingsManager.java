package com.arcturus.haven.util;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

import com.arcturus.haven.services.FreezeService;
import com.arcturus.haven.services.PaymentStubService;


public class SettingsManager {
    private static SettingsManager sInstance = null;

    public static void initialize(Application application) {
        sInstance = new SettingsManager(application);
    }

    public static SettingsManager getInstance() {
        return sInstance;
    }

    private final LocalStorageManager mStorage = LocalStorageManager.getInstance();
    private final Application mContext;

    private SettingsManager(Application application) {
        mContext = application;
    }

    public synchronized boolean applyWorkProfilePreference(String name, int value) {
        if (!Utility.isHavenManagedProfile(mContext)) return false;
        if (LocalStorageManager.PREF_AUTO_FREEZE_DELAY.equals(name)) {
            if (value != 0 && value != 60 && value != 120 && value != 300) return false;
            mStorage.setInt(name, value);
            return true;
        }
        if (name == null || (value != 0 && value != 1)) return false;
        boolean enabled = value == 1;
        switch (name) {
            case LocalStorageManager.PREF_AUTO_FREEZE_SERVICE:
                mStorage.setBoolean(name, enabled);
                if (!enabled) {
                    FreezeService.clearQueue();
                    mContext.stopService(new Intent(mContext, FreezeService.class));
                }
                return true;
            case LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND:
                mStorage.setBoolean(name, enabled);
                return true;
            case LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER:
            case LocalStorageManager.PREF_CROSS_PROFILE_PICKER:
            case LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING:
                boolean previous = mStorage.getBoolean(name);
                mStorage.setBoolean(name, enabled);
                try {
                    applyProfileSharing(name);
                    return true;
                } catch (RuntimeException rejected) {
                    mStorage.setBoolean(name, previous);
                    try {
                        applyProfileSharing(name);
                    } catch (RuntimeException rollbackFailed) {
                        android.util.Log.w("Haven", "Could not restore work profile sharing policy", rollbackFailed);
                    }
                    return false;
                }
            default:
                return false;
        }
    }

    public synchronized Bundle workProfilePreferences() {
        Bundle snapshot = new Bundle();
        snapshot.putBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER, getCrossProfileFileChooserEnabled());
        snapshot.putBoolean(LocalStorageManager.PREF_CROSS_PROFILE_PICKER, getCrossProfilePickerEnabled());
        snapshot.putBoolean(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING, getBlockContactsSearchingEnabled());
        snapshot.putBoolean(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE, getAutoFreezeServiceEnabled());
        snapshot.putBoolean(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND, getSkipForegroundEnabled());
        snapshot.putInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY, getAutoFreezeDelay());
        return snapshot;
    }

    private void applyProfileSharing(String name) {
        if (LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER.equals(name)) applyCrossProfileFileChooser();
        else Utility.enforceWorkProfilePolicies(mContext);
    }

    // Enforce all settings
    public void applyAll() {
        applyCrossProfileFileChooser();
        applyPaymentStub();
    }

    // Read and apply the enabled state of the cross profile file chooser
    public void applyCrossProfileFileChooser() {
        boolean enabled = mStorage.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER);
        mContext.getPackageManager().setComponentEnabledSetting(
                new ComponentName(mContext, CrossProfileDocumentsProvider.class),
                enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }

    // Set the enabled state of the cross profile file chooser
    public void setCrossProfileFileChooserEnabled(boolean enabled) {
        mStorage.setBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER, enabled);
        applyCrossProfileFileChooser();
    }

    // Get the enabled state of the cross profile file chooser
    public boolean getCrossProfileFileChooserEnabled() {
        return mStorage.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_FILE_CHOOSER);
    }

    public void setCrossProfilePickerEnabled(boolean enabled) {
        mStorage.setBoolean(LocalStorageManager.PREF_CROSS_PROFILE_PICKER, enabled);
    }

    public boolean getCrossProfilePickerEnabled() {
        return mStorage.getBoolean(LocalStorageManager.PREF_CROSS_PROFILE_PICKER);
    }

    // Set the blocked state of cross-profile contacts searching
    public void setBlockContactsSearchingEnabled(boolean enabled) {
        mStorage.setBoolean(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING, enabled);
    }

    // Get the blocked state of cross-profile contacts searching
    public boolean getBlockContactsSearchingEnabled() {
        return mStorage.getBoolean(LocalStorageManager.PREF_BLOCK_CONTACTS_SEARCHING);
    }

    // Set the enabled state of the auto freeze service
    public void setAutoFreezeServiceEnabled(boolean enabled) {
        mStorage.setBoolean(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE, enabled);
    }

    public boolean getAutoFreezeServiceEnabled() {
        return mStorage.getBoolean(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE);
    }

    // Set the delay for auto freeze service (in seconds)
    public void setAutoFreezeDelay(int seconds) {
        mStorage.setInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY, seconds);
    }

    // Get the delay for auto freeze service
    public int getAutoFreezeDelay() {
        int ret = mStorage.getInt(LocalStorageManager.PREF_AUTO_FREEZE_DELAY);
        if (ret == Integer.MIN_VALUE) {
            // Default delay is 0 seconds
            ret = 0;
        }
        return ret;
    }

    // Set the enabled state of "skip foreground"
    public void setSkipForegroundEnabled(boolean enabled) {
        mStorage.setBoolean(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND, enabled);
    }

    // Get the enabled state of "skip foreground"
    public boolean getSkipForegroundEnabled() {
        return mStorage.getBoolean(LocalStorageManager.PREF_DONT_FREEZE_FOREGROUND);
    }

    public boolean getPaymentStubEnabled() {
        return mStorage.getBoolean(LocalStorageManager.PREF_PAYMENT_STUB);
    }

    public void setPaymentStubEnabled(boolean enabled) {
        mStorage.setBoolean(LocalStorageManager.PREF_PAYMENT_STUB, enabled);
        applyPaymentStub();
    }

    // Enable / disable the payment stub component based on settings in local storage
    public void applyPaymentStub() {
        boolean enabled = mStorage.getBoolean(LocalStorageManager.PREF_PAYMENT_STUB);
        mContext.getPackageManager().setComponentEnabledSetting(
                new ComponentName(mContext, PaymentStubService.class),
                enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }
}
