package com.arcturus.haven.util;

import android.content.Context;
import android.content.SharedPreferences;

public class LocalStorageManager {
    public static final String PREF_IS_SETTING_UP = "is_setting_up";
    public static final String PREF_HAS_SETUP = "has_setup";
    public static final String PREF_CROSS_PROFILE_FILE_CHOOSER = "cross_profile_file_chooser";
    public static final String PREF_CROSS_PROFILE_PICKER = "cross_profile_picker";
    public static final String PREF_AUTH_KEY = "auth_key";
    public static final String PREF_AUTH_NONCES = "auth_nonces";
    public static final String PREF_AUTO_FREEZE_SERVICE = "auto_freeze_service";
    public static final String PREF_DONT_FREEZE_FOREGROUND = "dont_freeze_foreground";
    public static final String PREF_AUTO_FREEZE_DELAY = "auto_freeze_delay";
    public static final String PREF_BLOCK_CONTACTS_SEARCHING = "block_contacts_searching";
    public static final String PREF_PAYMENT_STUB = "payment_stub";

    private static LocalStorageManager sInstance = null;
    private SharedPreferences mPrefs = null;

    private LocalStorageManager(Context context) {
        mPrefs = context.getSharedPreferences("prefs", Context.MODE_PRIVATE);
    }

    // Should be called in Application class
    public static void initialize(Context context) {
        sInstance = new LocalStorageManager(context);
    }

    public static LocalStorageManager getInstance() {
        if (sInstance == null) {
            throw new IllegalStateException("LocalStorageManager must be initialized at start-up");
        }
        return sInstance;
    }

    // === Wrapper methods from SharedPreferences ===
    public void remove(String pref) {
        mPrefs.edit().remove(pref).apply();
    }

    public boolean getBoolean(String pref) {
        return mPrefs.getBoolean(pref, false);
    }

    public void setBoolean(String pref, boolean value) {
        mPrefs.edit().putBoolean(pref, value).apply();
    }

    public int getInt(String pref) {
        return mPrefs.getInt(pref, Integer.MIN_VALUE);
    }

    public void setInt(String pref, int value) {
        mPrefs.edit().putInt(pref, value).apply();
    }

    public String getString(String pref) {
        return mPrefs.getString(pref, null);
    }

    public void setString(String pref, String value) {
        mPrefs.edit().putString(pref, value).apply();
    }

}
