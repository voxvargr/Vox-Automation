package dev.voxvargr.automation;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.os.flagging.AconfigPackage;
import android.os.flagging.AconfigStorageReadException;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Checks the packaged icons with Android's own drawable renderer, without networking. */
@RunWith(AndroidJUnit4.class)
public final class NotificationIconTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void notificationDrawablesHaveWhiteOpenSilhouettesAtStatusBarSizes() {
        for (int size : new int[] {24, 48}) {
            for (int resource : new int[] {R.drawable.ic_stat_vox, R.drawable.ic_stat_vox_transfer}) {
                Bitmap bitmap = render(resource, size);
                int occupied = 0;
                int centralAlpha = 0;
                for (int y = 0; y < size; y++) {
                    for (int x = 0; x < size; x++) {
                        int pixel = bitmap.getPixel(x, y);
                        int alpha = Color.alpha(pixel);
                        if (alpha != 0) {
                            occupied++;
                            assertTrue("Notification pixels must remain monochrome white",
                                    Color.red(pixel) >= 250 && Color.green(pixel) >= 250
                                            && Color.blue(pixel) >= 250);
                        }
                        if (x == 0 || y == 0 || x == size - 1 || y == size - 1) {
                            assertEquals("The icon must leave transparent edge padding", 0, alpha);
                        }
                        if (x >= size / 3 && x < size * 2 / 3
                                && y >= size / 3 && y < size * 2 / 3) {
                            centralAlpha = Math.max(centralAlpha, alpha);
                        }
                    }
                }
                assertTrue("The icon must have a visible central shape", centralAlpha > 200);
                assertTrue("The icon must remain visible at status bar size", occupied > size * size / 10);
                assertTrue("Transparent negative space must prevent a solid square silhouette",
                        occupied < size * size * 0.70);
                bitmap.recycle();
            }
        }
    }

    @Test public void transferVariantHasDistinctLowerRightBadgeAtStatusBarSizes() {
        for (int size : new int[] {24, 48}) {
            Bitmap plain = render(R.drawable.ic_stat_vox, size);
            Bitmap transfer = render(R.drawable.ic_stat_vox_transfer, size);
            int differentLowerRightPixels = 0;
            for (int y = size / 2; y < size; y++) {
                for (int x = size / 2; x < size; x++) {
                    if (Math.abs(Color.alpha(plain.getPixel(x, y))
                            - Color.alpha(transfer.getPixel(x, y))) > 64) {
                        differentLowerRightPixels++;
                    }
                }
            }
            assertTrue("The transfer badge must survive real Android rasterization at " + size + "px",
                    differentLowerRightPixels >= size / 6);
            plain.recycle();
            transfer.recycle();
        }
    }

    @Test public void transcriptTransferBuilderUsesTransferIcon() {
        Notification notification = CallTranscriptWork.notification(context, "Synthetic icon check");
        assertNotNull(notification.getSmallIcon());
        assertEquals(R.drawable.ic_stat_vox_transfer, notification.getSmallIcon().getResId());
        assertEquals(Build.VERSION.SDK_INT >= 37,
                notification.extras.getBoolean(NotificationIcons.PREFER_SMALL_ICON));
        assertEquals(OngoingNotification.CHANNEL, notification.getChannelId());
    }

    @Test public void manifestLauncherUsesAdaptiveMipmapWithThemedMonochrome() {
        assertEquals(R.mipmap.ic_launcher, context.getApplicationInfo().icon);
        assertEquals("mipmap", context.getResources().getResourceTypeName(context.getApplicationInfo().icon));
        for (int resource : new int[] {R.mipmap.ic_launcher, R.mipmap.ic_launcher_round}) {
            Drawable drawable = context.getDrawable(resource);
            assertTrue("Both launcher entries must resolve to adaptive icons", drawable instanceof AdaptiveIconDrawable);
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) drawable;
            assertNotNull(adaptive.getBackground());
            assertNotNull(adaptive.getForeground());
            if (Build.VERSION.SDK_INT >= 33) assertNotNull(adaptive.getMonochrome());
        }
    }

    @Test public void formerApplicationIconReferenceResolvesToCurrentArtwork() {
        // Notifications cached before 0.9.4 can retain the old ApplicationInfo icon ID.
        assertEquals("Keep the old application icon ID valid", 0x7f030002, R.drawable.ic_launcher);
        Drawable legacy = context.getDrawable(R.drawable.ic_launcher);
        assertTrue("Legacy badge references must resolve to the current adaptive icon",
                legacy instanceof AdaptiveIconDrawable);
        Bitmap expected = render(R.mipmap.ic_launcher, 96);
        Bitmap actual = render(R.drawable.ic_launcher, 96);
        assertTrue("No old shield may remain behind the former app icon reference",
                expected.sameAs(actual));
        expected.recycle();
        actual.recycle();
    }

    @Test public void cardIconPreferenceKeepsBothStatusIconsAndExistingContent() {
        for (boolean transfer : new boolean[] {false, true}) {
            Notification.Builder builder = new Notification.Builder(context, OngoingNotification.CHANNEL)
                    .setContentText("Synthetic icon check").setProgress(10, 4, false);
            Notification notification = NotificationIcons.apply(builder, transfer).build();
            assertEquals(Build.VERSION.SDK_INT >= 37,
                    notification.extras.getBoolean(NotificationIcons.PREFER_SMALL_ICON));
            assertEquals(transfer ? R.drawable.ic_stat_vox_transfer : R.drawable.ic_stat_vox,
                    notification.getSmallIcon().getResId());
            assertEquals("Synthetic icon check", notification.extras.getCharSequence(Notification.EXTRA_TEXT));
            assertEquals(10, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX));
            assertEquals(4, notification.extras.getInt(Notification.EXTRA_PROGRESS));
        }
    }

    @Test public void supportedApi37RetainsSmallIconPreferenceAfterPosting() throws Exception {
        assumeTrue("The public card-icon preference requires API37", Build.VERSION.SDK_INT >= 37);
        assumeTrue("This fixture must run on an isolated emulator",
                Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.startsWith("Android/"));
        // Read the exported flag through the public API; aflags requires root on
        // some images. This is read-only and grants no privileged permission.
        boolean publicPreferenceEnabled = false;
        String flagDetail;
        try {
            publicPreferenceEnabled = AconfigPackage.load("android.app")
                    .getBooleanFlagValue("prefer_small_icon", false);
            flagDetail = "android.app.prefer_small_icon=" + publicPreferenceEnabled;
        } catch (AconfigStorageReadException unavailable) {
            flagDetail = unavailable.toString();
        }
        Log.i("VoxIconVerification", flagDetail);
        assumeTrue("Public small-icon preference is unavailable or disabled: " + flagDetail,
                publicPreferenceEnabled);
        assertEquals("", readShell("pm grant " + context.getPackageName() + " "
                + Manifest.permission.POST_NOTIFICATIONS).trim());
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        String channel = "vox_icon_api37_fixture";
        String tag = "vox-icon-api37-fixture";
        int id = 927394;
        manager.createNotificationChannel(new NotificationChannel(channel,
                "Synthetic icon verification", NotificationManager.IMPORTANCE_DEFAULT));
        try {
            Notification notification = NotificationIcons.apply(new Notification.Builder(context, channel), true)
                    .setContentTitle("Vox received a file")
                    .setContentText("Synthetic icon verification only. No file was transferred.")
                    .setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).build();
            manager.notify(tag, id, notification);
            Notification posted = null;
            long deadline = SystemClock.elapsedRealtime() + 5000L;
            while (posted == null && SystemClock.elapsedRealtime() < deadline) {
                for (StatusBarNotification active : manager.getActiveNotifications()) {
                    if (id == active.getId() && tag.equals(active.getTag())) {
                        posted = active.getNotification();
                        break;
                    }
                }
                if (posted == null) SystemClock.sleep(50L);
            }
            assertNotNull("The synthetic notification must actually be posted", posted);
            assertEquals(R.drawable.ic_stat_vox_transfer, posted.getSmallIcon().getResId());
            assertTrue("Supported API37 must preserve the card-icon preference after admission",
                    posted.extras.getBoolean(NotificationIcons.PREFER_SMALL_ICON));
            assertNull("Do not substitute a separate large icon", posted.getLargeIcon());
            readShell("cmd statusbar expand-notifications");
            SystemClock.sleep(1200L);
            Bitmap capture = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            assertNotNull("The isolated card preview must be capturable", capture);
            try (FileOutputStream output = new FileOutputStream(new File(context.getCacheDir(),
                    "notification-icon-api37-card.png"))) {
                assertTrue(capture.compress(Bitmap.CompressFormat.PNG, 100, output));
            } finally {
                capture.recycle();
            }
        } finally {
            manager.cancel(tag, id);
            readShell("cmd statusbar collapse");
            manager.deleteNotificationChannel(channel);
        }
    }

    private static String readShell(String command) throws Exception {
        try (ParcelFileDescriptor descriptor = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().executeShellCommand(command);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private Bitmap render(int resource, int size) {
        Drawable drawable = context.getDrawable(resource);
        assertNotNull(drawable);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, size, size);
        drawable.draw(new Canvas(bitmap));
        return bitmap;
    }
}
