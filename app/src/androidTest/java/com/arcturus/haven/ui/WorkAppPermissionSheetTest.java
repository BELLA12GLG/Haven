package com.arcturus.haven.ui;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.arcturus.haven.R;
import com.arcturus.haven.services.IHavenService;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public class WorkAppPermissionSheetTest {
    @Test
    public void openingWorkAppMeasuringItsPermissionSheetKeepsFrameLayoutParams() {
        AtomicReference<BottomSheetDialog> sheet = new AtomicReference<>();
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(SettingsActivity.class)) {
            scenario.onActivity(activity -> sheet.set(WorkAppPermissionSheet.show(activity,
                    new IHavenService.Default() {
                        @Override
                        public Bundle getWorkProfilePermissions(String packageName) {
                            return new Bundle();
                        }
                    }, "com.example.work", "Work app", () -> {}, R.string.freeze_app,
                    () -> {}, anchor -> {}, null)));

            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                BottomSheetDialog dialog = sheet.get();
                assertNotNull(dialog);
                try {
                    assertTrue(dialog.isShowing());
                    FrameLayout bottomSheet = dialog.findViewById(
                            com.google.android.material.R.id.design_bottom_sheet);
                    assertNotNull(bottomSheet);
                    int width = activity.getResources().getDisplayMetrics().widthPixels;
                    int height = activity.getResources().getDisplayMetrics().heightPixels;
                    bottomSheet.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST));
                    bottomSheet.layout(0, 0, bottomSheet.getMeasuredWidth(), bottomSheet.getMeasuredHeight());
                    View content = bottomSheet.getChildAt(0);
                    assertTrue(content.getLayoutParams() instanceof FrameLayout.LayoutParams);
                    assertTrue(content.getHeight() > 0);
                } finally {
                    dialog.dismiss();
                }
            });
        }
    }
}
