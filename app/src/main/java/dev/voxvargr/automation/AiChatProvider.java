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

import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A narrow camera grant exposes one seekable temporary capture, never the attachment store. */
public final class AiChatProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public void attachInfo(Context context, ProviderInfo info) {
        if (info.exported || !info.grantUriPermissions) throw new SecurityException("Chat camera provider must be private with URI grants");
        super.attachInfo(context, info);
    }

    private String capture(Uri uri) throws FileNotFoundException {
        List<String> parts = uri.getPathSegments();
        if (!(getContext().getPackageName() + ".aichat").equals(uri.getAuthority()) || parts.size() != 2
                || !"capture".equals(parts.get(0)) || !AiChatProtocol.uuid(parts.get(1)))
            throw new FileNotFoundException("Unknown capture URI");
        try {
            AiChatStore store = new AiChatStore(getContext());
            if (!parts.get(1).equals(store.camera())) throw new FileNotFoundException("Capture expired");
        } catch (Exception failure) { throw new FileNotFoundException("Capture unavailable"); }
        return parts.get(1);
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String id = capture(uri);
        if (!("w".equals(mode) || "wt".equals(mode) || "rw".equals(mode) || "rwt".equals(mode)))
            throw new FileNotFoundException("Capture URI requires a camera write mode");
        try {
            AiChatStore store = new AiChatStore(getContext());
            return ParcelFileDescriptor.open(store.cameraFile(id), ParcelFileDescriptor.parseMode(mode));
        } catch (Exception failure) { throw new FileNotFoundException("Capture storage unavailable"); }
    }

    @Override public String getType(Uri uri) { return "image/jpeg"; }
    @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
        String[] projection = columns == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : columns;
        MatrixCursor result = new MatrixCursor(projection);
        Object[] row = new Object[projection.length];
        for (int i = 0; i < projection.length; i++) row[i] = OpenableColumns.DISPLAY_NAME.equals(projection[i]) ? "Vox photo.jpg" : null;
        result.addRow(row); return result;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
