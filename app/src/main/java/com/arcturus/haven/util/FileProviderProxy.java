package com.arcturus.haven.util;

import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import java.io.FileNotFoundException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Exposes a read-only URI for each in-flight APK transfer.
public class FileProviderProxy extends FileProvider {
    private static final String AUTHORITY_NAME = "com.arcturus.haven.files";
    private static final String FORWARD_PATH_PREFIX = "/forward/";
    private static final Map<Uri, UriForwardProxy> PROXIES = new ConcurrentHashMap<>();

    public static Uri setUriForwardProxy(UriForwardProxy proxy) {
        Uri uri = Uri.parse("content://" + AUTHORITY_NAME + FORWARD_PATH_PREFIX + UUID.randomUUID() + ".apk");
        PROXIES.put(uri, proxy);
        return uri;
    }

    public static void clearForwardProxy(Uri uri) {
        if (uri != null) {
            PROXIES.remove(uri);
        }
    }

    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        String path = uri.getPath();
        if (path == null || !path.startsWith(FORWARD_PATH_PREFIX)) {
            return super.openFile(uri, mode);
        }

        UriForwardProxy proxy = PROXIES.get(uri);
        if (!"r".equals(mode) || proxy == null) {
            throw new FileNotFoundException("APK transfer is unavailable");
        }
        ParcelFileDescriptor file = proxy.open(mode);
        if (file == null) {
            throw new FileNotFoundException("Could not open the transferred APK");
        }
        return file;
    }
}
