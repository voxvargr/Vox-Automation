package dev.voxvargr.automation;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class AiChatStorageTest {
    @Test public void configDraftAndAttachmentsAreEncryptedOutsideBackup() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatstoretest"); store.clearForTest();
        try {
            byte[] connection = new JSONObject().put("kind", "vox-chat").put("schema", 1).put("port", 8767)
                    .put("peer_id", "n-private-pc").put("token", "t".repeat(43)).toString().getBytes(StandardCharsets.UTF_8);
            store.saveConnection(connection);
            store.saveState(new JSONObject().put("schema", 1).put("draft", "PRIVATE DRAFT TEST"));
            byte[] plaintext = "PRIVATE ATTACHMENT TEST".repeat(4000).getBytes(StandardCharsets.UTF_8);
            String id = AiChatProtocol.id(); JSONObject row = store.writeBlob(id, new ByteArrayInputStream(plaintext), AiChatProtocol.MAX_FILE);
            store.verify(row);
            try (InputStream input = store.openBlob(id)) { assertArrayEquals(plaintext, AiChatStore.readSmall(input, plaintext.length)); }
            File encrypted = new File(context.getNoBackupFilesDir(), "ai-chat-chatstoretest/" + id + ".enc");
            try (InputStream input = new FileInputStream(encrypted)) {
                assertFalse(new String(AiChatStore.readSmall(input, plaintext.length + 2000), StandardCharsets.ISO_8859_1).contains("PRIVATE ATTACHMENT TEST"));
            }
            assertEquals("PRIVATE DRAFT TEST", new AiChatStore(context, "-chatstoretest").state().getString("draft"));
            assertEquals("n-private-pc", store.connection().peerId);
        } finally { store.clearForTest(); }
    }

    @Test public void tamperingAndTruncationDoNotYieldAnAcceptedAttachment() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chattampertest"); store.clearForTest();
        try {
            String id = AiChatProtocol.id(); JSONObject row = store.writeBlob(id, new ByteArrayInputStream(new byte[500]), 500);
            File file = new File(context.getNoBackupFilesDir(), "ai-chat-chattampertest/" + id + ".enc");
            byte[] sealed;
            try (InputStream input = new FileInputStream(file)) { sealed = AiChatStore.readSmall(input, 2000); }
            sealed[25] ^= 1;
            try (FileOutputStream output = new FileOutputStream(file)) { output.write(sealed); }
            try { store.verify(row); fail("tampering accepted"); } catch (Exception expected) { }
            store.writeBlob(id, new ByteArrayInputStream(new byte[500]), 500);
            try (InputStream input = new FileInputStream(file)) { sealed = AiChatStore.readSmall(input, 2000); }
            try (FileOutputStream output = new FileOutputStream(file)) { output.write(Arrays.copyOf(sealed, sealed.length - 4)); }
            try { store.verify(row); fail("truncation accepted"); } catch (Exception expected) { }
        } finally { store.clearForTest(); }
    }

    @Test public void cameraIdentifierSurvivesRecreationAndImageDerivativeIsJpeg() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatimagetest"); store.clearForTest();
        Bitmap image = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888);
        try {
            String id = AiChatProtocol.id(); store.saveCamera(id);
            assertEquals(id, new AiChatStore(context, "-chatimagetest").camera());
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); image.compress(Bitmap.CompressFormat.PNG, 100, bytes);
            store.writeBlob(id, new ByteArrayInputStream(bytes.toByteArray()), 1024 * 1024);
            JSONObject normalized = store.normalizeImage(id, "image.png", 1024 * 1024);
            assertEquals("image/jpeg", normalized.getString("mime")); store.verify(normalized);
            try (InputStream input = store.openBlob(normalized.getString("id"))) {
                Bitmap decoded = BitmapFactory.decodeStream(input); assertEquals(100, decoded.getWidth()); decoded.recycle();
            }
        } finally { image.recycle(); store.clearForTest(); }
    }

    @Test public void cameraProviderRejectsExportedConfigurationAndUnknownUris() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        ProviderInfo bad = new ProviderInfo(); bad.authority = context.getPackageName() + ".aichat"; bad.exported = true; bad.grantUriPermissions = true;
        try { new AiChatProvider().attachInfo(context, bad); fail("exported provider accepted"); } catch (SecurityException expected) { }
        for (String path : new String[]{"/capture/../../private", "/attachments/" + AiChatProtocol.id(), "/capture/" + AiChatProtocol.id()}) {
            try (android.os.ParcelFileDescriptor ignored = context.getContentResolver().openFileDescriptor(
                    Uri.parse("content://" + context.getPackageName() + ".aichat" + path), "rw")) { fail("unowned URI accepted"); }
            catch (Exception expected) { }
        }
    }

    @Test public void externalFileUriCannotReadUnderVoxPrivateUid() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chaturitest");
        try {
            try {
                store.importUri(Uri.parse("file:///data/data/dev.voxvargr.automation/private-secret.txt"), false, 1024);
                fail("external private file URI accepted");
            } catch (java.io.IOException expected) { }
        } finally { store.clearForTest(); }
    }
}
