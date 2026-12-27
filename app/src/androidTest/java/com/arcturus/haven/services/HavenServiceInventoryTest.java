package com.arcturus.haven.services;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import androidx.test.runner.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class HavenServiceInventoryTest {
    @Test
    public void packageFallbackRequiresCompleteApplicationData() {
        PackageInfo available = new PackageInfo();
        available.applicationInfo = new ApplicationInfo();
        List<ApplicationInfo> applications = HavenService.applicationsFromPackages(
                Collections.singletonList(available));
        assertEquals(1, applications.size());
        assertSame(available.applicationInfo, applications.get(0));

        PackageInfo incomplete = new PackageInfo();
        assertThrows(IllegalStateException.class,
                () -> HavenService.applicationsFromPackages(Arrays.asList(available, incomplete)));
        assertThrows(IllegalStateException.class,
                () -> HavenService.applicationsFromPackages(Arrays.asList(available, null)));
        assertEquals(Collections.emptyList(),
                HavenService.applicationsFromPackages(Collections.emptyList()));
    }
}
