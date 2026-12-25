package com.arcturus.haven.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;

import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.test.core.app.ActivityScenario;
import androidx.test.runner.AndroidJUnit4;

import com.arcturus.haven.R;
import com.arcturus.haven.util.Utility;

import org.junit.Test;
import org.junit.runner.RunWith;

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

        CheckBoxPreference screenCapture = fragment.findPreference("work_policy_screen_capture");
        assertNotNull(screenCapture);
        assertFalse(screenCapture.isEnabled());
        assertFalse(screenCapture.isPersistent());

        Preference appPermissions = fragment.findPreference("work_policy_app_permissions");
        assertNotNull(appPermissions);
        assertFalse(appPermissions.isEnabled());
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
