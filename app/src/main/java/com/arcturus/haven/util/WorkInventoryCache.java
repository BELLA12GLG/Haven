package com.arcturus.haven.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class WorkInventoryCache {
    private static final String PREFERENCES = "work_inventory_cache";
    private static final String PACKAGES = "packages";

    private WorkInventoryCache() {}

    public static synchronized Set<String> read(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        return new HashSet<>(preferences.getStringSet(PACKAGES, Collections.emptySet()));
    }

    public static synchronized boolean remember(Context context, String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        Set<String> packages = new HashSet<>(preferences.getStringSet(PACKAGES, Collections.emptySet()));
        packages.add(packageName);
        return preferences.edit().putStringSet(PACKAGES, packages).commit();
    }

    public static synchronized void rememberAll(Context context, List<ApplicationInfo> applications) {
        SharedPreferences preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        Set<String> packages = new HashSet<>(preferences.getStringSet(PACKAGES, Collections.emptySet()));
        for (ApplicationInfo app : applications) packages.add(app.packageName);
        preferences.edit().putStringSet(PACKAGES, packages).apply();
    }
}
