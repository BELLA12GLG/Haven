package com.arcturus.haven.services;

import static org.junit.Assert.assertEquals;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.runner.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class HavenServiceIconTest {
    @Test
    public void scalesLargeIconsAndPreservesTheirAspectRatioAndPixels() {
        Bitmap original = Bitmap.createBitmap(640, 320, Bitmap.Config.ARGB_8888);
        original.eraseColor(Color.BLUE);
        BitmapDrawable icon = new BitmapDrawable(
                ApplicationProvider.getApplicationContext().getResources(), original);

        Bitmap resized = HavenService.renderAppIcon(icon);

        assertEquals(192, resized.getWidth());
        assertEquals(96, resized.getHeight());
        assertEquals(Color.BLUE, resized.getPixel(96, 48));
    }
}
