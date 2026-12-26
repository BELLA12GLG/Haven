package com.arcturus.haven.ui;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.closeSoftKeyboard;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.isEnabled;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;

import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.runner.AndroidJUnit4;

import com.arcturus.haven.R;
import com.arcturus.haven.services.IGetAppsCallback;
import com.arcturus.haven.services.IHavenService;
import com.arcturus.haven.util.ApplicationInfoWrapper;
import com.arcturus.haven.util.LocalStorageManager;
import com.arcturus.haven.util.SettingsManager;
import com.arcturus.haven.util.Utility;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(AndroidJUnit4.class)
public class SettingsActivityTest {
    @Test
    public void settingsOpensAndRecreatesWithoutProfileBinder() {
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            scenario.onActivity(SettingsActivityTest::assertOfflineSettings);
            scenario.recreate();
            scenario.onActivity(SettingsActivityTest::assertOfflineSettings);
        }
    }

    private static void assertOfflineSettings(SettingsActivity activity) {
        SettingsFragment fragment = (SettingsFragment) activity.getSupportFragmentManager()
                .findFragmentById(R.id.settings_fragment_container);
        assertNotNull(fragment);

        CheckBoxPreference debugging = fragment.findPreference("settings_work_debugging");
        assertNotNull(debugging);
        assertFalse(debugging.isEnabled());
        assertFalse(debugging.isPersistent());

        Preference profilePolicies = fragment.findPreference("settings_work_profile_policies");
        assertNotNull(profilePolicies);
        assertNotNull(fragment.findPreference("settings_freeze_groups"));
        assertNotNull(fragment.findPreference("settings_work_background"));
        assertNotNull(fragment.findPreference("settings_work_cleanup_scope"));
        assertFalse(fragment.findPreference("settings_cross_profile_picker").isEnabled());
        assertNull(fragment.findPreference("settings_version"));
        assertNull(fragment.findPreference("work_policy_app_permissions"));
        assertNull(fragment.findPreference("work_policy_screen_capture"));
    }

    @Test
    public void freezeGroupsPageSurvivesRecreationAndNavigatesBack() {
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            scenario.onActivity(activity -> {
                SettingsFragment settings = (SettingsFragment) activity.getSupportFragmentManager()
                        .findFragmentById(R.id.settings_fragment_container);
                Preference groups = settings.findPreference("settings_freeze_groups");
                assertNotNull(groups);
                groups.performClick();
                activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals(activity.getString(R.string.freeze_groups), activity.getTitle().toString());
            });
            scenario.recreate();
            scenario.onActivity(activity -> {
                assertEquals(activity.getString(R.string.freeze_groups), activity.getTitle().toString());
                assertEquals(FreezeGroupsFragment.class, activity.getSupportFragmentManager()
                        .findFragmentById(R.id.settings_fragment_container).getClass());
                activity.onSupportNavigateUp();
                activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals(activity.getString(R.string.settings_work_profile_title), activity.getTitle().toString());
            });
        }
    }

    @Test
    public void cleanupScopeAndDelayOpenAndPersistAcrossRecreation() {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences rules = context.getSharedPreferences("work_background", Context.MODE_PRIVATE);
        boolean hadScope = rules.contains("all");
        boolean hadLock = rules.contains("lock");
        boolean hadDelay = rules.contains("delay");
        boolean oldScope = rules.getBoolean("all", false);
        boolean oldLock = rules.getBoolean("lock", false);
        int oldDelay = rules.getInt("delay", 30);
        rules.edit().putBoolean("lock", true).putBoolean("all", false).putInt("delay", 30).commit();
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            clickPreference(scenario, "settings_work_cleanup_scope");
            clickPreference(scenario, "work_background_scope");
            onView(withText(R.string.work_background_all_except)).inRoot(isDialog()).perform(click());
            assertFalse(rules.getBoolean("all", false));
            onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click());
            assertFalse(rules.getBoolean("all", false));
            clickPreference(scenario, "work_background_scope");
            onView(withText(R.string.work_background_all_except)).inRoot(isDialog()).perform(click());
            onView(withText(R.string.work_background_apply_scope)).inRoot(isDialog()).perform(click());
            assertTrue(rules.getBoolean("all", false));
            clickPreference(scenario, "work_background_delay");
            onView(withText(context.getString(R.string.work_background_seconds, 60))).inRoot(isDialog()).perform(click());
            assertEquals(60, rules.getInt("delay", 30));
            scenario.recreate();
            scenario.onActivity(activity -> {
                WorkBackgroundFragment page = (WorkBackgroundFragment) activity.getSupportFragmentManager()
                        .findFragmentById(R.id.settings_fragment_container);
                assertNotNull(page);
                assertTrue(page.findPreference("allow").isEnabled());
                assertTrue(page.findPreference("deny").isEnabled());
                assertEquals(activity.getString(R.string.work_background_deny_inactive,
                                rules.getStringSet("deny", Collections.emptySet()).size()),
                        page.findPreference("deny").getSummary());
                assertEquals(activity.getString(R.string.work_background_all_except),
                        page.findPreference("work_background_scope").getSummary());
            });
        } finally {
            SharedPreferences.Editor restore = rules.edit();
            if (hadScope) restore.putBoolean("all", oldScope);
            else restore.remove("all");
            if (hadLock) restore.putBoolean("lock", oldLock);
            else restore.remove("lock");
            if (hadDelay) restore.putInt("delay", oldDelay);
            else restore.remove("delay");
            restore.commit();
        }
    }

    @Test
    public void appPickerShowsUnavailableStateAndReturnsToBackgroundRules() {
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            openBackground(scenario);
            clickPreference(scenario, "background");
            scenario.recreate();
            onView(withText(R.string.work_service_unavailable)).check(matches(isDisplayed()));
            onView(withId(R.id.work_app_picker_save)).check(matches(not(isEnabled())));
            scenario.onActivity(activity -> {
                activity.onSupportNavigateUp();
                activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals(activity.getString(R.string.work_background), activity.getTitle().toString());
            });
        }
    }

    @Test
    public void appPickerKeepsSelectionWhenSearchAndRotationChangeTheVisibleList() {
        verifyPickerSave("background");
    }

    @Test
    public void allowlistCanBeEditedBeforeTurningOnLockCleanup() {
        verifyPickerSave("allow");
    }

    @Test
    public void denylistCanBeEditedBeforeTurningOnLockCleanup() {
        verifyPickerSave("deny");
    }

    private static void verifyPickerSave(String key) {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences rules = context.getSharedPreferences("work_background", Context.MODE_PRIVATE);
        Set<String> oldSelection = rules.getStringSet(key, null);
        boolean hadLock = rules.contains("lock");
        boolean oldLock = rules.getBoolean("lock", false);
        rules.edit().remove(key).putBoolean("lock", false).commit();

        String packageName = "com.haven.test.calendar";
        String label = "Test Calendar";
        ApplicationInfo app = new ApplicationInfo();
        app.packageName = packageName;
        app.nonLocalizedLabel = label;
        app.flags = ApplicationInfo.FLAG_INSTALLED;
        ApplicationInfoWrapper candidate = new ApplicationInfoWrapper(app).loadLabel(context.getPackageManager());
        Binder binder = new Binder();
        IHavenService work = (IHavenService) Proxy.newProxyInstance(
                IHavenService.class.getClassLoader(), new Class<?>[] { IHavenService.class },
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "asBinder": return binder;
                        case "isWorkProfileDebuggingAllowed": return false;
                        case "getWorkProfilePreferences": return null;
                        case "getWorkAutomationApps":
                            ((IGetAppsCallback) args[0]).callback(Collections.singletonList(candidate));
                            return null;
                        case "loadIcon": return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
        binder.attachInterface(work, IHavenService.class.getName());

        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(
                SettingsActivity.createIntent(context, work, false))) {
            openBackground(scenario);
            clickPreference(scenario, key);
            onView(withText(label)).perform(click());
            onView(withId(R.id.work_app_picker_search)).perform(replaceText("missing-app"), closeSoftKeyboard());
            onView(withText(R.string.work_app_picker_no_matches)).check(matches(isDisplayed()));
            scenario.recreate();
            onView(withText(R.string.work_app_picker_no_matches)).check(matches(isDisplayed()));
            onView(withText(context.getString(R.string.work_app_picker_count, 1))).check(matches(isDisplayed()));
            onView(withId(R.id.work_app_picker_save)).perform(click());
            assertEquals(Collections.singleton(packageName), rules.getStringSet(key, Collections.emptySet()));
        } finally {
            SharedPreferences.Editor editor = rules.edit().putStringSet(key, oldSelection);
            if (hadLock) editor.putBoolean("lock", oldLock);
            else editor.remove("lock");
            editor.commit();
        }
    }

    @Test
    public void parentSwitchChangesOnlyAfterWorkProfileAcknowledges() {
        Context context = ApplicationProvider.getApplicationContext();
        SettingsManager manager = SettingsManager.getInstance();
        boolean original = manager.getCrossProfilePickerEnabled();
        AtomicBoolean accepting = new AtomicBoolean(false);
        AtomicBoolean applied = new AtomicBoolean(false);
        String key = LocalStorageManager.PREF_CROSS_PROFILE_PICKER;
        Binder binder = new Binder();
        IHavenService work = (IHavenService) Proxy.newProxyInstance(
                IHavenService.class.getClassLoader(), new Class<?>[] { IHavenService.class },
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "asBinder": return binder;
                        case "isWorkProfileDebuggingAllowed": return false;
                        case "getWorkProfilePreferences":
                            Bundle snapshot = manager.workProfilePreferences();
                            snapshot.putBoolean(key, applied.get());
                            return snapshot;
                        case "applyProfilePreference":
                            assertEquals(key, args[0]);
                            if (!accepting.get()) return false;
                            applied.set((Integer) args[1] == 1);
                            return true;
                        default: throw new AssertionError(method.getName());
                    }
                });
        binder.attachInterface(work, IHavenService.class.getName());

        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(
                SettingsActivity.createIntent(context, work, false))) {
            clickPreference(scenario, "settings_cross_profile_picker");
            assertFalse(manager.getCrossProfilePickerEnabled());
            assertFalse(applied.get());
            accepting.set(true);
            clickPreference(scenario, "settings_cross_profile_picker");
            assertTrue(manager.getCrossProfilePickerEnabled());
            assertTrue(applied.get());
        } finally {
            manager.setCrossProfilePickerEnabled(original);
        }
    }

    private static void openBackground(ActivityScenario<SettingsActivity> scenario) {
        clickPreference(scenario, "settings_work_background");
    }

    private static void clickPreference(ActivityScenario<SettingsActivity> scenario, String key) {
        scenario.onActivity(activity -> {
            PreferenceFragmentCompat page = (PreferenceFragmentCompat) activity.getSupportFragmentManager()
                    .findFragmentById(R.id.settings_fragment_container);
            assertNotNull(page);
            Preference preference = page.findPreference(key);
            assertNotNull(preference);
            preference.performClick();
            activity.getSupportFragmentManager().executePendingTransactions();
        });
    }

    @Test
    public void policyPageDisablesControlsWithoutProfileBinder() {
        Context context = ApplicationProvider.getApplicationContext();
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(
                SettingsActivity.createIntent(context, null, true))) {
            scenario.onActivity(activity -> {
                WorkProfilePoliciesFragment fragment = (WorkProfilePoliciesFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.settings_fragment_container);
                assertNotNull(fragment);
                CheckBoxPreference screenCapture = fragment.findPreference("work_policy_screen_capture");
                assertNotNull(screenCapture);
                assertFalse(screenCapture.isEnabled());
                assertFalse(screenCapture.isPersistent());
            });
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    public void readinessProbeUsesResultCompatibleLaunchModeAndProfilePermission() {
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            scenario.onActivity(activity -> {
                try {
                    ActivityInfo probe = activity.getPackageManager().getActivityInfo(
                            new ComponentName(activity, WorkProfileProbeActivity.class), 0);
                    ActivityInfo bridge = activity.getPackageManager().getActivityInfo(
                            new ComponentName(activity, DummyActivity.class), 0);
                    assertEquals(ActivityInfo.LAUNCH_MULTIPLE, probe.launchMode);
                    assertNotNull(probe.permission);
                    assertEquals(bridge.permission, probe.permission);
                } catch (PackageManager.NameNotFoundException e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    @Test
    public void protectsHavenAndAndroidPackages() {
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            scenario.onActivity(activity -> {
                assertFalse(Utility.isRemovableApp(activity, activity.getPackageName()));
                assertFalse(Utility.isRemovableApp(activity, "android"));
                assertFalse(Utility.setWorkAppHidden(activity, activity.getPackageName(), true));
            });
        }
    }
}
