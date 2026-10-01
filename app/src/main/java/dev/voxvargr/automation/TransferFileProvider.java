package dev.voxvargr.automation;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/**
 * Read-only content provider for transfer artifacts created in this app's cache directory.
 *
 * <p>The provider deliberately exposes only direct child files of {@code cache/transfer} with
 * one of the two transfer extensions. Every request is canonicalized before it is served.</p>
 */
public final class TransferFileProvider extends ContentProvider {
    private static final String[] DEFAULT_PROJECTION = {
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE
    };

    @Override
    public void attachInfo(Context context, ProviderInfo info) {
        super.attachInfo(context, info);
        if (info.exported) {
            throw new SecurityException("TransferFileProvider must not be exported");
        }
        if (!info.grantUriPermissions) {
            throw new SecurityException("TransferFileProvider must grant URI permissions");
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        File file;
        try {
            file = resolveFile(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String name = file.getName();
        if (name.endsWith(SettingsTransfer.APK_SUFFIX)) {
            return SettingsTransfer.MIME_APK;
        }
        if (name.endsWith(SettingsTransfer.SETTINGS_SUFFIX)) {
            return SettingsTransfer.MIME_SETTINGS;
        }
        return null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolveFile(uri);
        } catch (FileNotFoundException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        String[] requested = projection == null ? DEFAULT_PROJECTION : projection;
        MatrixCursor cursor = new MatrixCursor(requested, 1);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : requested) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) {
                row.add(file.getName());
            } else if (OpenableColumns.SIZE.equals(column)) {
                row.add(file.length());
            } else {
                row.add(null);
            }
        }
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new FileNotFoundException("Transfer files are read-only");
        }
        return ParcelFileDescriptor.open(resolveFile(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Transfer files are read-only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Transfer files are read-only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        throw new UnsupportedOperationException("Transfer files are read-only");
    }

    private File resolveFile(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException("Provider is not attached");
        }
        if (!SettingsTransfer.providerAuthority(context).equals(uri.getAuthority())) {
            throw new FileNotFoundException("Unknown transfer authority");
        }
        List<String> segments = uri.getPathSegments();
        if (segments.size() != 1) {
            throw new FileNotFoundException("Invalid transfer path");
        }
        String displayName = segments.get(0);
        if (!isAllowedName(displayName)) {
            throw new FileNotFoundException("Unsupported transfer file");
        }
        try {
            File transferRoot = new File(context.getCacheDir(), SettingsTransfer.TRANSFER_DIRECTORY)
                    .getCanonicalFile();
            File file = new File(transferRoot, displayName).getCanonicalFile();
            File parent = file.getParentFile();
            if (parent == null || !transferRoot.equals(parent.getCanonicalFile())) {
                throw new FileNotFoundException("Transfer path escaped its cache directory");
            }
            if (!file.isFile() || !file.canRead()) {
                throw new FileNotFoundException("Transfer file is unavailable");
            }
            return file;
        } catch (IOException e) {
            FileNotFoundException wrapped = new FileNotFoundException("Transfer path is invalid");
            wrapped.initCause(e);
            throw wrapped;
        }
    }

    private boolean isAllowedName(String name) {
        if (name == null || name.length() == 0 || name.length() > 180) {
            return false;
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        return name.endsWith(SettingsTransfer.APK_SUFFIX)
                || name.endsWith(SettingsTransfer.SETTINGS_SUFFIX);
    }
}
