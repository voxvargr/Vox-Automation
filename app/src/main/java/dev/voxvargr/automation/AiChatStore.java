package dev.voxvargr.automation;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

/** Chat secrets, drafts, history and staged attachment bytes stay encrypted and outside backups. */
final class AiChatStore {
    private static final int MAGIC = 0x56414331;
    private static final int CHUNK = 32 * 1024;
    private final Context context;
    private final SecureVault vault;
    private final File blobs;
    private final String suffix;
    private final DesktopConnection desktop;

    AiChatStore(Context context) { this(context, ""); }
    AiChatStore(Context context, String suffix) {
        if (!suffix.matches("(?:|-[a-z0-9]{1,20})")) throw new IllegalArgumentException("Invalid chat storage suffix");
        this.context = context.getApplicationContext();
        this.suffix = suffix;
        desktop = new DesktopConnection(this.context, suffix);
        vault = new SecureVault(this.context);
        blobs = new File(this.context.getNoBackupFilesDir(), "ai-chat" + suffix);
        if (!blobs.isDirectory() && !blobs.mkdirs()) throw new IllegalStateException("Private chat storage unavailable");
    }

    synchronized AiChatProtocol.Connection connection() throws Exception {
        DesktopConnection.Selection selected = desktop.selected();
        if (selected != null) return new AiChatProtocol.Connection(selected.peerId, "");
        return legacyConnection();
    }
    synchronized void selectDesktop(String peer, String name) throws Exception {
        DesktopConnection.peerId(peer);
        // Only the first explicit selection may adopt a draft made before any PC connection.
        // Unknown-owner server work remains in its original record and is never retried on this PC.
        if (desktop.selected() == null && legacyConnection() == null
                && vault.read(stateRecord(peer)) == null) {
            byte[] unbound = vault.read("ai-chat-state" + suffix);
            if (unbound != null) {
                JSONObject old = new JSONObject(new String(unbound, StandardCharsets.UTF_8));
                if (old.optInt("schema") == 1 && localDraftOnly(old, true)) {
                    JSONObject claimed = new JSONObject(old.toString()).put("connection_peer", peer);
                    saveStateForPeer(claimed, peer);
                }
            }
        }
        desktop.select(peer, name);
    }
    private static boolean localDraftOnly(JSONObject value, boolean includeArchives) {
        if (!value.optString("connection_peer").isEmpty() || value.has("run") || value.has("submission")
                || value.has("submission_accepted") || !value.optString("last_accepted").isEmpty()
                || (value.has("created") && !Boolean.FALSE.equals(value.opt("created")))) return false;
        for (String key : new String[]{"messages", "sessions"}) {
            if (value.has(key) && (value.optJSONArray(key) == null || value.optJSONArray(key).length() != 0)) return false;
        }
        if (value.has("drafts")) {
            JSONObject drafts = value.optJSONObject("drafts");
            if (!includeArchives || drafts == null) return false;
            java.util.Iterator<String> ids = drafts.keys();
            while (ids.hasNext()) {
                JSONObject draft = drafts.optJSONObject(ids.next());
                if (draft == null || !localDraftOnly(draft, false)) return false;
            }
        }
        return true;
    }
    private AiChatProtocol.Connection legacyConnection() throws Exception {
        byte[] value = vault.read("ai-chat-connection" + suffix);
        return value == null ? null : AiChatProtocol.connection(value);
    }
    synchronized void saveConnection(byte[] value) throws Exception {
        AiChatProtocol.Connection checked = AiChatProtocol.connection(value);
        vault.write("ai-chat-connection" + suffix, checked.json().toString().getBytes(StandardCharsets.UTF_8));
    }
    synchronized JSONObject state() throws Exception {
        AiChatProtocol.Connection current = connection();
        return stateForPeer(current == null ? "" : current.peerId);
    }
    synchronized JSONObject stateForPeer(String peer) throws Exception {
        byte[] value = vault.read(stateRecord(peer));
        if (value == null && !peer.isEmpty()) {
            byte[] legacy = vault.read("ai-chat-state" + suffix);
            if (legacy != null) {
                JSONObject old = new JSONObject(new String(legacy, StandardCharsets.UTF_8));
                AiChatProtocol.Connection imported = legacyConnection();
                String owner = old.optString("connection_peer", imported == null ? "" : imported.peerId);
                if (peer.equals(owner)) value = legacy;
            }
        }
        JSONObject state = value == null ? new JSONObject().put("schema", 1) : new JSONObject(new String(value, StandardCharsets.UTF_8));
        if (state.optInt("schema") != 1) throw new IOException("Private chat history needs recovery");
        if (!peer.isEmpty()) {
            String owner = state.optString("connection_peer", peer);
            if (!owner.equals(peer)) throw new IOException("Saved chat belongs to a different desktop");
            state.put("connection_peer", peer);
        }
        return state;
    }
    synchronized void saveState(JSONObject value) throws Exception {
        AiChatProtocol.Connection current = connection();
        saveStateForPeer(value, current == null ? "" : current.peerId);
    }
    synchronized void saveStateForPeer(JSONObject value, String peer) throws Exception {
        if (!peer.isEmpty() && value.has("connection_peer") && !peer.equals(value.optString("connection_peer")))
            throw new IOException("Saved chat belongs to a different desktop");
        byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        if (value.optInt("schema") != 1 || bytes.length > AiChatProtocol.MAX_JSON)
            throw new IOException("Private chat history reached its limit");
        vault.write(stateRecord(peer), bytes);
    }
    private String stateRecord(String peer) throws Exception {
        if (peer.isEmpty()) return "ai-chat-state" + suffix;
        DesktopConnection.peerId(peer);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(peer.getBytes(StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder("ai-chat-state" + suffix + ".");
        for (byte item : hash) name.append(String.format(Locale.ROOT, "%02x", item & 255));
        return name.toString();
    }

    synchronized void saveCamera(String id) throws Exception {
        if (!AiChatProtocol.uuid(id)) throw new IOException("Invalid camera identifier");
        vault.write("ai-chat-camera" + suffix, id.getBytes(StandardCharsets.UTF_8));
        vault.write("ai-chat-capture" + suffix, new JSONObject().put("id", id).put("status", "pending").toString().getBytes(StandardCharsets.UTF_8));
    }
    synchronized String camera() throws Exception {
        byte[] value = vault.read("ai-chat-camera" + suffix);
        String id = value == null ? "" : new String(value, StandardCharsets.UTF_8);
        if (!id.isEmpty() && !AiChatProtocol.uuid(id)) throw new IOException("Invalid camera state");
        return id;
    }
    synchronized void clearCamera() { vault.delete("ai-chat-camera" + suffix); vault.delete("ai-chat-capture" + suffix); }
    synchronized void cameraFinished(String id, JSONObject value) throws Exception {
        if (!id.equals(camera())) return;
        vault.write("ai-chat-capture" + suffix, value.put("id", id).toString().getBytes(StandardCharsets.UTF_8));
    }
    synchronized JSONObject cameraResult() throws Exception {
        byte[] value = vault.read("ai-chat-capture" + suffix);
        return value == null ? new JSONObject() : new JSONObject(new String(value, StandardCharsets.UTF_8));
    }

    static byte[] readSmall(InputStream input, int limit) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        AiChatProtocol.copyBounded(input, bytes, limit);
        return bytes.toByteArray();
    }

    JSONObject importUri(Uri uri, boolean image, long remaining) throws Exception {
        if (uri == null || !"content".equals(uri.getScheme())) throw new IOException("Choose an attachment through Android's content picker");
        if (remaining <= 0) throw new IOException("Attachment total limit reached");
        String name = "attachment", mime = context.getContentResolver().getType(uri);
        long reported = -1;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) name = cursor.getString(column);
                column = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (column >= 0 && !cursor.isNull(column)) reported = cursor.getLong(column);
            }
        }
        if (name == null || name.isBlank()) name = "attachment";
        name = name.replaceAll("[\\p{Cntrl}/\\\\]", "_");
        if (name.length() > 180) name = name.substring(0, 180);
        if (mime == null || mime.length() > 100) mime = "application/octet-stream";
        long ceiling = Math.min(AiChatProtocol.MAX_FILE, remaining);
        if (reported > ceiling) throw new IOException("Attachment exceeds its byte limit");
        String id = AiChatProtocol.id();
        try {
            JSONObject row;
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Attachment is unreadable");
                row = writeBlob(id, input, ceiling);
            }
            row.put("name", name).put("mime", mime);
            if (image || mime.startsWith("image/")) {
                JSONObject normalized = normalizeImage(id, name, ceiling);
                deleteBlob(id);
                return normalized;
            }
            return row;
        } catch (Exception failure) { deleteBlob(id); throw failure; }
    }

    JSONObject normalizeImage(String inputId, String name, long ceiling) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream input = openBlob(inputId)) { BitmapFactory.decodeStream(input, null, bounds); }
        long pixels = (long) bounds.outWidth * bounds.outHeight;
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || pixels > 150_000_000L)
            throw new IOException("This image is unsupported or too large to decode safely");
        int orientation;
        try (InputStream input = openBlob(inputId)) {
            orientation = new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException unsupportedExif) { orientation = ExifInterface.ORIENTATION_NORMAL; }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 4096) options.inSampleSize *= 2;
        Bitmap decoded;
        try (InputStream input = openBlob(inputId)) { decoded = BitmapFactory.decodeStream(input, null, options); }
        if (decoded == null) throw new IOException("This image could not be decoded");
        Bitmap resized = decoded, rotated = null;
        String id = AiChatProtocol.id();
        try {
            float scale = Math.min(1f, 2048f / Math.max(decoded.getWidth(), decoded.getHeight()));
            if (scale < 1f) resized = Bitmap.createScaledBitmap(decoded, Math.max(1, Math.round(decoded.getWidth() * scale)),
                    Math.max(1, Math.round(decoded.getHeight() * scale)), true);
            Matrix matrix = orientation(orientation);
            rotated = Bitmap.createBitmap(resized, 0, 0, resized.getWidth(), resized.getHeight(), matrix, true);
            Bitmap output = rotated;
            JSONObject row = writeBlob(id, stream -> {
                if (!output.compress(Bitmap.CompressFormat.JPEG, 90, stream)) throw new IOException("Image encoding failed");
            }, ceiling);
            String stem = name.replaceFirst("\\.[^.]*$", "");
            return row.put("name", stem + ".jpg").put("mime", "image/jpeg")
                    .put("image", true).put("width", output.getWidth()).put("height", output.getHeight());
        } catch (Exception failure) { deleteBlob(id); throw failure; }
        finally {
            if (rotated != null && rotated != resized && rotated != decoded) rotated.recycle();
            if (resized != decoded) resized.recycle();
            decoded.recycle();
        }
    }

    private static Matrix orientation(int value) {
        Matrix m = new Matrix();
        switch (value) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: m.setRotate(90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: m.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: m.setRotate(270); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.setRotate(270); break;
            default: break;
        }
        return m;
    }

    interface Writer { void write(OutputStream stream) throws Exception; }
    JSONObject writeBlob(String id, InputStream input, long limit) throws Exception {
        return writeBlob(id, output -> AiChatProtocol.copyBounded(input, output, limit), limit);
    }
    private JSONObject writeBlob(String id, Writer writer, long limit) throws Exception {
        AtomicFile target = new AtomicFile(blob(id));
        FileOutputStream file = null;
        try {
            file = target.startWrite();
            ChunkOutput output = new ChunkOutput(file, Math.min(AiChatProtocol.MAX_FILE, limit));
            writer.write(output);
            output.finish();
            if (output.count == 0) throw new IOException("Attachment is empty");
            target.finishWrite(file);
            return new JSONObject().put("id", id).put("size", output.count).put("sha256", output.hash());
        } catch (Exception failure) {
            if (file != null) target.failWrite(file);
            throw failure;
        }
    }

    /** Each chunk authenticates before release; the final marker rejects a truncated encrypted file. */
    InputStream openBlob(String id) throws Exception {
        DataInputStream file = new DataInputStream(new AtomicFile(blob(id)).openRead());
        if (file.readInt() != MAGIC) { file.close(); throw new IOException("Invalid private attachment"); }
        return new InputStream() {
            byte[] chunk = new byte[0]; int position; long count; boolean ended;
            private boolean fill() throws IOException {
                if (position < chunk.length) return true;
                if (ended) return false;
                int length = file.readInt();
                if (length == 0) {
                    ended = true;
                    if (file.read() != -1) throw new IOException("Unexpected attachment trailing bytes");
                    return false;
                }
                if (length < 30 || length > CHUNK + 64) throw new IOException("Invalid private attachment chunk");
                byte[] record = new byte[length]; file.readFully(record);
                try { chunk = vault.open(record); }
                catch (Exception failure) { throw new IOException("Private attachment authentication failed", failure); }
                if (chunk.length == 0 || chunk.length > CHUNK || count > AiChatProtocol.MAX_FILE - chunk.length)
                    throw new IOException("Private attachment exceeds its limit");
                count += chunk.length; position = 0; return true;
            }
            @Override public int read() throws IOException { return fill() ? chunk[position++] & 255 : -1; }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) return 0;
                if (!fill()) return -1;
                int result = Math.min(length, chunk.length - position);
                System.arraycopy(chunk, position, bytes, offset, result); position += result; return result;
            }
            @Override public void close() throws IOException { Arrays.fill(chunk, (byte) 0); file.close(); }
        };
    }

    void verify(JSONObject row) throws Exception {
        try (InputStream input = openBlob(row.getString("id"))) {
            if (!row.getString("sha256").equals(AiChatProtocol.hash(input))) throw new IOException("Private attachment hash mismatch");
        }
    }
    boolean hasBlob(String id) { return AiChatProtocol.uuid(id) && blob(id).isFile(); }
    File cameraFile(String id) throws IOException {
        if (!AiChatProtocol.uuid(id)) throw new IOException("Invalid camera identifier");
        File captures = new File(blobs, "camera");
        if (!captures.isDirectory() && !captures.mkdirs()) throw new IOException("Camera storage unavailable");
        return new File(captures, id + ".jpg");
    }
    void deleteBlob(String id) { if (AiChatProtocol.uuid(id)) new AtomicFile(blob(id)).delete(); }
    void clearLocal() {
        vault.delete("ai-chat-state" + suffix); vault.delete("ai-chat-connection" + suffix); clearCamera();
        File[] states = new File(context.getNoBackupFilesDir(), "secure").listFiles();
        String prefix = "ai-chat-state" + suffix + ".";
        if (states != null) for (File file : states) {
            String name = file.getName();
            if (name.startsWith(prefix) && name.substring(prefix.length()).matches("[a-f0-9]{64}")) vault.delete(name);
        }
        File[] files = blobs.listFiles();
        if (files != null) for (File file : files) {
            if (file.isDirectory() && "camera".equals(file.getName())) {
                File[] captures = file.listFiles(); if (captures != null) for (File capture : captures) capture.delete();
            } else file.delete();
        }
    }
    void clearForTest() { clearLocal(); }
    private File blob(String id) {
        if (!AiChatProtocol.uuid(id)) throw new IllegalArgumentException("Invalid private attachment identifier");
        return new File(blobs, id + ".enc");
    }

    private final class ChunkOutput extends OutputStream {
        final DataOutputStream output;
        final byte[] buffer = new byte[CHUNK];
        final MessageDigest digest;
        final long limit;
        int used; long count;
        ChunkOutput(OutputStream file, long limit) throws Exception {
            output = new DataOutputStream(file); output.writeInt(MAGIC);
            digest = MessageDigest.getInstance("SHA-256"); this.limit = limit;
        }
        @Override public void write(int value) throws IOException { write(new byte[]{(byte) value}, 0, 1); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            if (length > limit - count) throw new IOException("Attachment exceeds its byte limit");
            digest.update(bytes, offset, length); count += length;
            while (length > 0) {
                int piece = Math.min(length, CHUNK - used);
                System.arraycopy(bytes, offset, buffer, used, piece); used += piece; offset += piece; length -= piece;
                if (used == CHUNK) flushChunk();
            }
        }
        private void flushChunk() throws IOException {
            if (used == 0) return;
            try { byte[] record = vault.seal(Arrays.copyOf(buffer, used)); output.writeInt(record.length); output.write(record); }
            catch (Exception failure) { throw new IOException("Could not encrypt attachment", failure); }
            Arrays.fill(buffer, (byte) 0); used = 0;
        }
        void finish() throws IOException { flushChunk(); output.writeInt(0); output.flush(); }
        String hash() {
            StringBuilder result = new StringBuilder();
            for (byte item : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", item & 255));
            return result.toString();
        }
    }
}
