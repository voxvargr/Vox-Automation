package dev.voxvargr.automation;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public final class CallTranscriptDurationIntegrationTest {
    @Test public void actualOggOpusDurationsWorkWithPrivateAudioExtension() throws Exception {
        assertFixture("short.oga", CallTranscriptDuration.Decision.TOO_SHORT);
        assertFixture("short-tone.oga", CallTranscriptDuration.Decision.TOO_SHORT);
        assertFixture("long.oga", CallTranscriptDuration.Decision.KEEP);
    }

    @Test public void actualWavPreservesTheExactFiveSecondBoundary() throws Exception {
        File recording = privateStage();
        try {
            writeWav(recording, 4);
            assertEquals(4_000, CallTranscriptDuration.readMillis(recording));
            writeWav(recording, 5);
            assertEquals(5_000, CallTranscriptDuration.readMillis(recording));
            assertEquals(CallTranscriptDuration.Decision.KEEP,
                    CallTranscriptDuration.classify(CallTranscriptDuration.readMillis(recording), true));
        } finally {
            assertTrue(recording.delete());
        }
    }

    @Test public void corruptEmptyAndMissingFilesRemainUnknown() throws Exception {
        File recording = privateStage();
        try {
            assertEquals(CallTranscriptDuration.UNKNOWN_MILLIS,
                    CallTranscriptDuration.readMillis(recording));
            try (FileOutputStream output = new FileOutputStream(recording)) {
                output.write("not an audio container".getBytes(StandardCharsets.UTF_8));
            }
            assertEquals(CallTranscriptDuration.UNKNOWN_MILLIS,
                    CallTranscriptDuration.readMillis(recording));
        } finally {
            assertTrue(recording.delete());
        }
        assertEquals(CallTranscriptDuration.UNKNOWN_MILLIS,
                CallTranscriptDuration.readMillis(recording));
    }

    private static void assertFixture(String asset, CallTranscriptDuration.Decision expected)
            throws Exception {
        File recording = privateStage();
        try {
            Context testContext = InstrumentationRegistry.getInstrumentation().getContext();
            try (InputStream input = testContext.getAssets().open("call-duration/" + asset);
                 FileOutputStream output = new FileOutputStream(recording)) {
                byte[] buffer = new byte[8_192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            long duration = CallTranscriptDuration.readMillis(recording);
            assertTrue("Platform must read the generated Ogg/Opus fixture", duration > 0);
            assertEquals(expected, CallTranscriptDuration.classify(duration, true));
            long containerDuration = CallTranscriptOggDuration.readMillis(recording);
            assertEquals(asset.equals("long.oga") ? 6_000 : 4_000, containerDuration);
            assertEquals(expected, CallTranscriptDuration.classify(containerDuration, true));
        } finally {
            assertTrue(recording.delete());
        }
    }

    private static File privateStage() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        // The production staging filename also ends .audio, without the source's .oga/.wav suffix.
        return File.createTempFile("duration-fixture-", ".audio", context.getCacheDir());
    }

    private static void writeWav(File target, int seconds) throws Exception {
        int bytes = seconds * 8_000 * 2;
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes);
        header.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        header.putShort((short) 1).putShort((short) 1).putInt(8_000).putInt(16_000);
        header.putShort((short) 2).putShort((short) 16);
        header.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        try (FileOutputStream output = new FileOutputStream(target)) {
            output.write(header.array());
            output.write(new byte[bytes]);
        }
    }
}
