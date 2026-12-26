// IHavenService.aidl
package com.arcturus.haven.services;

import android.os.Bundle;

import com.arcturus.haven.services.IAppInstallCallback;
import com.arcturus.haven.services.IGetAppsCallback;
import com.arcturus.haven.services.ILoadIconCallback;
import com.arcturus.haven.services.IStartActivityProxy;
import com.arcturus.haven.util.ApplicationInfoWrapper;
import com.arcturus.haven.util.UriForwardProxy;

interface IHavenService {
    // Preserve transaction IDs after removing unused endpoints.
    void ping() = 0;
    void stopHavenService(boolean kill) = 1;
    void getApps(IGetAppsCallback callback, boolean showAll) = 2;
    void loadIcon(in ApplicationInfoWrapper info, ILoadIconCallback callback) = 3;
    void installApp(in ApplicationInfoWrapper app, IAppInstallCallback callback) = 4;
    void installApk(in UriForwardProxy uri, IAppInstallCallback callback) = 5;
    void uninstallApp(in ApplicationInfoWrapper app, IAppInstallCallback callback) = 6;
    boolean freezeApp(in ApplicationInfoWrapper app) = 7;
    boolean unfreezeApp(in ApplicationInfoWrapper app) = 8;
    boolean hasUsageStatsPermission() = 9;
    boolean hasSystemAlertPermission() = 10;
    boolean hasAllFileAccessPermission() = 11;
    List<String> getCrossProfileWidgetProviders() = 12;
    boolean setCrossProfileWidgetProviderEnabled(String pkgName, boolean enabled) = 13;
    void setStartActivityProxy(in IStartActivityProxy proxy) = 14;
    List<String> getCrossProfilePackages() = 15;
    void setCrossProfilePackages(in List<String> packages) = 16;
    Bundle getManagedApplicationRestrictions(String packageName) = 17;
    void setManagedApplicationRestrictions(String packageName, in Bundle restrictions) = 18;
    boolean isWorkProfileDebuggingAllowed() = 19;
    boolean setWorkProfileDebuggingAllowed(boolean allowed) = 20;
    boolean setWorkProfilePolicyBlocked(String key, boolean blocked) = 22;
    Bundle getWorkProfilePermissions(String packageName) = 24;
    boolean setWorkProfilePermission(String packageName, String name, int state) = 25;
    Bundle getWorkProfilePolicyStates() = 26;
    int freezeWorkApps(in List<String> packageNames) = 27;
    void cancelPendingAutoFreeze(in List<String> packageNames) = 28;
    boolean suspendWorkApp(String packageName) = 29;
    boolean isWorkAppStopped(String packageName) = 30;
    boolean applyProfilePreference(String key, int value) = 31;
    void getWorkAutomationApps(IGetAppsCallback callback) = 32;
    Bundle getWorkProfilePreferences() = 33;
    boolean isWorkInventoryPartial() = 34;
}
