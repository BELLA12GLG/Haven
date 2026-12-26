package com.arcturus.haven.ui;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import androidx.test.InstrumentationRegistry;
import androidx.test.core.app.ActivityScenario;
import androidx.test.runner.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;

@RunWith(AndroidJUnit4.class)
public class MainActivityIntentTest {
    @Test
    public void installedNameChangesWithoutChangingAndroidIdentity() throws PackageManager.NameNotFoundException {
        Context context = InstrumentationRegistry.getTargetContext();
        PackageManager packages = context.getPackageManager();

        assertEquals("com.arcturus.haven", context.getPackageName());
        assertEquals("HaveS", packages.getApplicationLabel(context.getApplicationInfo()).toString());
        ComponentName admin = new ComponentName("com.arcturus.haven",
                "com.arcturus.haven.receivers.HavenDeviceAdminReceiver");
        assertEquals("HaveS", packages.getReceiverInfo(admin, 0).loadLabel(packages).toString());
    }

    @Test
    public void restartIntentIsExplicitAndContainsNoForwardedInput() {
        Context context = InstrumentationRegistry.getTargetContext();
        Intent restartIntent = MainActivity.createRestartIntent(context);

        assertEquals(new ComponentName(context, MainActivity.class), restartIntent.getComponent());
        assertNull(restartIntent.getAction());
        assertNull(restartIntent.getData());
        assertFalse(restartIntent.hasExtra("untrusted"));
    }
    @Test
    public void serviceStartResolvesOnlyToTheResultActivity() {
        Context context = InstrumentationRegistry.getTargetContext();
        Intent request = new Intent(WorkProfileProbeActivity.START_SERVICE).setPackage(context.getPackageName());
        var matches = context.getPackageManager().queryIntentActivities(request, 0);

        assertEquals(1, matches.size());
        assertEquals(WorkProfileProbeActivity.class.getName(), matches.get(0).activityInfo.name);
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_MULTIPLE, matches.get(0).activityInfo.launchMode);
        assertEquals(context.getPackageName() + ".permission.INTERNAL_PROFILE_IPC", matches.get(0).activityInfo.permission);
    }

    @Test
    public void workServiceEntryReturnsExplicitFailureOutsideAnOwnedProfile() {
        Context context = InstrumentationRegistry.getTargetContext();
        Intent intent = new Intent(context, WorkProfileProbeActivity.class)
                .setAction(WorkProfileProbeActivity.START_SERVICE);
        try (ActivityScenario<WorkProfileProbeActivity> scenario = ActivityScenario.launchActivityForResult(intent)) {
            Instrumentation.ActivityResult result = scenario.getResult();
            assertEquals(Activity.RESULT_CANCELED, result.getResultCode());
            assertNotNull(result.getResultData());
            assertEquals("not_profile_owner", result.getResultData().getStringExtra(WorkProfileProbeActivity.EXTRA_FAILURE));
            assertFalse(result.getResultData().hasExtra("extra"));
        }
    }
}
