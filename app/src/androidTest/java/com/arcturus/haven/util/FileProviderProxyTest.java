package com.arcturus.haven.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

@RunWith(AndroidJUnit4.class)
public class FileProviderProxyTest {
    @Test
    public void overlappingTransfersKeepTheirOwnApkAndCleanup() throws IOException {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ContentResolver resolver = context.getContentResolver();
        File firstFile = File.createTempFile("first-apk", ".apk", context.getCacheDir());
        File secondFile = File.createTempFile("second-apk", ".apk", context.getCacheDir());
        Uri first = null;
        Uri second = null;
        try {
            writeByte(firstFile, 42);
            writeByte(secondFile, 53);
            first = FileProviderProxy.setUriForwardProxy(new UriForwardProxy(context, Uri.fromFile(firstFile)));
            second = FileProviderProxy.setUriForwardProxy(new UriForwardProxy(context, Uri.fromFile(secondFile)));

            assertNotEquals(first, second);
            assertEquals(42, readByte(resolver, first));
            assertEquals(53, readByte(resolver, second));

            FileProviderProxy.clearForwardProxy(first);
            Uri expired = first;
            assertThrows(FileNotFoundException.class, () -> readByte(resolver, expired));
            assertEquals(53, readByte(resolver, second));
        } finally {
            FileProviderProxy.clearForwardProxy(first);
            FileProviderProxy.clearForwardProxy(second);
            firstFile.delete();
            secondFile.delete();
        }
    }

    private static void writeByte(File file, int value) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(value);
        }
    }

    private static int readByte(ContentResolver resolver, Uri uri) throws IOException {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) {
                throw new FileNotFoundException(uri.toString());
            }
            return input.read();
        }
    }
}
