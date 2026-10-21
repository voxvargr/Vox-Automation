package dev.voxvargr.automation;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Read-only, URI-granted access to completed private files; no filesystem paths are accepted. */
public final class ReceivedFileProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public void attachInfo(android.content.Context context, android.content.pm.ProviderInfo info) {
        if (info.exported || !info.grantUriPermissions) throw new SecurityException("Received provider must be private with URI grants");
        super.attachInfo(context, info);
    }
    private org.json.JSONObject row(Uri uri) throws FileNotFoundException {
        if (getContext() == null || !(getContext().getPackageName() + ".received").equals(uri.getAuthority()) || uri.getPathSegments().size() != 1)
            throw new FileNotFoundException("Invalid received file URI");
        org.json.JSONObject row = FileTransfers.get(getContext()).find(uri.getLastPathSegment());
        if (row == null || !row.optString("direction").equals("in") || !row.has("local")) throw new FileNotFoundException("Completed received file unavailable");
        return row;
    }
    @Override public String getType(Uri uri) {
        try { return FileTransfers.mimeType(row(uri)); } catch (FileNotFoundException e) { return null; }
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Received files are read-only");
        org.json.JSONObject row = row(uri);
        File file = FileTransfers.get(getContext()).receivedFile(row.optString("id"));
        if (!file.isFile()) throw new FileNotFoundException("Received file is unavailable");
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] arguments, String sort) {
        try {
            org.json.JSONObject row = row(uri);
            String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
            MatrixCursor cursor = new MatrixCursor(columns, 1); MatrixCursor.RowBuilder result = cursor.newRow();
            for (String column : columns) result.add(column.equals(OpenableColumns.DISPLAY_NAME) ? row.optString("name") : column.equals(OpenableColumns.SIZE) ? row.optLong("size") : null);
            return cursor;
        } catch (FileNotFoundException e) { throw new IllegalArgumentException("Received file unavailable", e); }
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Read only"); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] arguments) { throw new UnsupportedOperationException("Read only"); }
    @Override public int delete(Uri uri, String where, String[] arguments) { throw new UnsupportedOperationException("Read only"); }
}
