package com.arcturus.haven.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.runner.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

@RunWith(AndroidJUnit4.class)
public class WorkInventoryCacheTest {
    @Test
    public void concurrentUpdatesPreservePackagesNeededForUnfreezing() throws Exception {
        Context base = ApplicationProvider.getApplicationContext();
        String name = "inventory-test-" + System.nanoTime();
        Context isolated = new ContextWrapper(base) {
            @Override public SharedPreferences getSharedPreferences(String ignored, int mode) {
                return base.getSharedPreferences(name, mode);
            }
        };
        CountDownLatch start = new CountDownLatch(1);
        Thread first = new Thread(() -> {
            try {
                start.await();
                assertTrue(WorkInventoryCache.remember(isolated, "test.one"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });
        ApplicationInfo app = new ApplicationInfo();
        app.packageName = "test.two";
        Thread second = new Thread(() -> {
            try {
                start.await();
                WorkInventoryCache.rememberAll(isolated, Arrays.asList(app));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });
        first.start();
        second.start();
        start.countDown();
        first.join();
        second.join();
        assertEquals(Set.of("test.one", "test.two"), WorkInventoryCache.read(isolated));
        base.deleteSharedPreferences(name);
    }
}
