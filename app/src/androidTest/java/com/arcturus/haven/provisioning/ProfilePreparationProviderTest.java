package com.arcturus.haven.provisioning;

import android.content.Context;
import android.net.Uri;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class ProfilePreparationProviderTest {
    @Test
    public void rejectsPreparationFromAnOrdinaryAppCaller() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Uri uri = Uri.parse("content://" + context.getPackageName() + ".work_profile_preparation");

        assertThrows(SecurityException.class,
                () -> context.getContentResolver().call(uri, "prepare", null, null));
    }
}
