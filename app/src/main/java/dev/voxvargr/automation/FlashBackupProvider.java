package dev.voxvargr.automation;

import android.content.*;
import android.content.pm.ProviderInfo;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.*;

/** Only completed encrypted backups, with per-URI grants. No plaintext staging is shared. */
public final class FlashBackupProvider extends ContentProvider {
    static Uri uri(Context context, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + ".flashbackup")
                .appendPath(file.getName())
                .build();
    }

    @Override
    public void attachInfo(Context context, ProviderInfo info) {
        super.attachInfo(context, info);
        if (info.exported || !info.grantUriPermissions)
            throw new SecurityException("Private backup provider configuration invalid");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        try {
            if (!"content".equals(uri.getScheme())
                    || !(getContext().getPackageName() + ".flashbackup").equals(uri.getAuthority())
                    || uri.getPathSegments().size() != 1) throw new IOException();
            return new FlashStore(getContext()).backup(uri.getLastPathSegment());
        } catch (IOException e) {
            throw new FileNotFoundException("Completed backup unavailable");
        }
    }

    @Override
    public String getType(Uri uri) {
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!mode.equals("r")) throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(
            Uri uri, String[] projection, String selection, String[] args, String order) {
        try {
            File file = resolve(uri);
            String[] columns =
                    projection == null
                            ? new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
                            : projection;
            MatrixCursor cursor = new MatrixCursor(columns, 1);
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : columns)
                row.add(
                        OpenableColumns.DISPLAY_NAME.equals(column)
                                ? file.getName()
                                : OpenableColumns.SIZE.equals(column) ? file.length() : null);
            return cursor;
        } catch (IOException e) {
            throw new IllegalArgumentException("Backup unavailable", e);
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
