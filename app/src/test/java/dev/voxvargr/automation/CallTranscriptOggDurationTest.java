package dev.voxvargr.automation;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public final class CallTranscriptOggDurationTest {
    @Test public void generatedOpusFixturesHaveExactContainerDurationDespiteDifferentCompression()
            throws Exception {
        File silence = fixture("short.oga");
        File tone = fixture("short-tone.oga");
        assertNotEquals(silence.length(), tone.length());
        assertEquals(4_000, CallTranscriptOggDuration.readMillis(silence));
        assertEquals(4_000, CallTranscriptOggDuration.readMillis(tone));
        assertEquals(6_000, CallTranscriptOggDuration.readMillis(fixture("long.oga")));
    }

    @Test public void preskipAndFinalPageTrimmingPreserveExactThreshold() throws Exception {
        assertEquals(4_999, duration(stream(0, 4_999 * 48L + 312)));
        assertEquals(5_000, duration(stream(0, 5_000 * 48L + 312)));
    }

    @Test public void croppedNonzeroInitialGranuleDoesNotOverstateDuration() throws Exception {
        assertEquals(5_000, duration(stream(480_000, 480_000 + 5_000 * 48L + 312)));
    }

    @Test public void androidPacketStartGranulesAndEmptyEosUseContainerPlaybackDuration()
            throws Exception {
        assertEquals(5_000, duration(androidStream(251, 0)));
        assertEquals(4_997, duration(androidStream(251, 104)));
        assertEquals(4_980, duration(androidStream(250, 0)));
    }

    @Test public void androidTimingCompatibilityStillRequiresConsistentPagesAndEmptyEos()
            throws Exception {
        byte[] good = androidStream(251, 104);
        int[] offsets = pageOffsets(good);
        byte[] inconsistent = good.clone();
        ByteBuffer.wrap(inconsistent).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(offsets[5] + 6, 5_000);
        fixChecksum(inconsistent, offsets[5]);
        assertEquals(-1, duration(inconsistent));
        assertEquals(-1, duration(Arrays.copyOf(good, offsets[offsets.length - 1])));
        byte[] wrongEnd = good.clone();
        ByteBuffer.wrap(wrongEnd).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(offsets[offsets.length - 1] + 6, 240_960);
        fixChecksum(wrongEnd, offsets[offsets.length - 1]);
        assertEquals(-1, duration(wrongEnd));
    }

    @Test public void missingEosTruncationAndTrailingChainedStreamsStayUnknown() throws Exception {
        byte[] good = stream(0, 240_312);
        byte[] notEnded = Arrays.copyOf(good, good.length);
        int last = pageOffsets(notEnded)[pageOffsets(notEnded).length - 1];
        notEnded[last + 5] &= ~4;
        fixChecksum(notEnded, last);
        assertEquals(-1, duration(notEnded));
        assertEquals(-1, duration(Arrays.copyOf(good, good.length - 1)));
        assertEquals(-1, duration(join(good, good)));
    }

    @Test public void damagedChecksumWrongSerialSequenceOrContinuationStayUnknown() throws Exception {
        byte[] good = stream(0, 240_312);
        int last = pageOffsets(good)[pageOffsets(good).length - 1];
        byte[] corrupt = good.clone();
        corrupt[corrupt.length - 1] ^= 1;
        assertEquals(-1, duration(corrupt));
        for (int offset : new int[] {14, 18, 5}) {
            byte[] changed = good.clone();
            changed[last + offset] ^= 1;
            fixChecksum(changed, last);
            assertEquals(-1, duration(changed));
        }
    }

    @Test public void backwardsImpossibleOrUnsignedGranulesStayUnknown() throws Exception {
        byte[] good = stream(0, 240_312);
        int[] pages = pageOffsets(good);
        for (long bad : new long[] {-2, 1, 999_999}) {
            byte[] changed = good.clone();
            ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(pages[pages.length - 1] + 6, bad);
            fixChecksum(changed, pages[pages.length - 1]);
            assertEquals(-1, duration(changed));
        }
    }

    @Test public void invalidHeaderMappingOrTagsStayUnknown() throws Exception {
        byte[] good = stream(0, 240_312);
        byte[] mapped = good.clone();
        mapped[28 + 18] = 1;
        fixChecksum(mapped, 0);
        assertEquals(-1, duration(mapped));
        byte[] badTags = good.clone();
        int second = pageOffsets(good)[1];
        badTags[second + 28] = 'X';
        fixChecksum(badTags, second);
        assertEquals(-1, duration(badTags));
    }

    @Test public void tooManyFramesInAnOpusPacketStayUnknown() throws Exception {
        byte[] good = stream(0, 240_312);
        int firstAudio = pageOffsets(good)[2];
        int payload = firstAudio + 27 + (good[firstAudio + 26] & 255);
        good[payload] = (byte) 0xfb; // Code 3 needs a second count byte, absent in this packet.
        fixChecksum(good, firstAudio);
        assertEquals(-1, duration(good));
    }

    @Test public void nonOpusAndEmptyInputsStayUnknown() throws Exception {
        assertEquals(-1, duration(new byte[0]));
        assertEquals(-1, duration("OggS incomplete".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(-1, CallTranscriptOggDuration.readMillis(null));
    }

    @Test public void oversizedInputIsRejectedBeforeReadingItsPages() throws Exception {
        File file = File.createTempFile("vox-ogg-oversized-", ".audio");
        try {
            try (java.io.RandomAccessFile output = new java.io.RandomAccessFile(file, "rw")) {
                output.setLength(CallTranscriptProtocol.MAX_AUDIO_BYTES + 1);
            }
            assertEquals(-1, CallTranscriptOggDuration.readMillis(file));
        } finally {
            assertTrue(file.delete());
        }
    }

    private static File fixture(String name) {
        File fixture = new File("src/androidTest/assets/call-duration", name);
        if (!fixture.isFile()) fixture = new File("app/src/androidTest/assets/call-duration", name);
        assertTrue("Synthetic duration fixture must exist: " + name, fixture.isFile());
        return fixture;
    }

    private static long duration(byte[] bytes) throws Exception {
        File file = File.createTempFile("vox-ogg-duration-", ".audio");
        try {
            Files.write(file.toPath(), bytes);
            return CallTranscriptOggDuration.readMillis(file);
        } finally {
            assertTrue(file.delete());
        }
    }

    private static byte[] stream(long initial, long finalGranule) throws Exception {
        byte[] head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".getBytes(StandardCharsets.US_ASCII))
                .put((byte) 1).put((byte) 1).putShort((short) 312)
                .putInt(48_000).putShort((short) 0).put((byte) 0).array();
        byte[] tags = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusTags".getBytes(StandardCharsets.US_ASCII)).putInt(0).putInt(0).array();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(page(2, 0, 0, new byte[] {19}, head));
        output.write(page(0, 0, 1, new byte[] {16}, tags));
        byte[] laces = new byte[50];
        byte[] audio = new byte[50];
        Arrays.fill(laces, (byte) 1);
        Arrays.fill(audio, (byte) 0xf8); // One 20ms CELT frame, with zero-byte DTX payload.
        for (int second = 1; second <= 6; second++) {
            output.write(page(second == 6 ? 4 : 0,
                    second == 6 ? finalGranule : initial + second * 48_000L,
                    second + 1, second == 6 ? new byte[] {1} : laces,
                    second == 6 ? new byte[] {(byte) 0xf8} : audio));
        }
        return output.toByteArray();
    }

    private static byte[] androidStream(int audioPackets, int preSkip) throws Exception {
        byte[] head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".getBytes(StandardCharsets.US_ASCII))
                .put((byte) 1).put((byte) 1).putShort((short) preSkip)
                .putInt(16_000).putShort((short) 0).put((byte) 0).array();
        byte[] tags = ByteBuffer.allocate(23).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusTags".getBytes(StandardCharsets.US_ASCII)).putInt(7)
                .put("libopus".getBytes(StandardCharsets.US_ASCII)).putInt(0).array();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(page(2, 0, 0, new byte[] {19}, head));
        output.write(page(0, 0, 1, new byte[] {23}, tags));
        for (int index = 0; index < audioPackets; index++) {
            output.write(page(0, index * 960L, index + 2,
                    new byte[] {1}, new byte[] {(byte) 0xf8}));
        }
        output.write(page(4, (audioPackets - 1) * 960L, audioPackets + 2,
                new byte[] {0}, new byte[0]));
        return output.toByteArray();
    }

    private static byte[] page(int flags, long granule, int sequence, byte[] laces, byte[] body) {
        byte[] page = ByteBuffer.allocate(27 + laces.length + body.length)
                .order(ByteOrder.LITTLE_ENDIAN).put("OggS".getBytes(StandardCharsets.US_ASCII))
                .put((byte) 0).put((byte) flags).putLong(granule).putInt(123).putInt(sequence)
                .putInt(0).put((byte) laces.length).put(laces).put(body).array();
        fixChecksum(page, 0);
        return page;
    }

    private static void fixChecksum(byte[] bytes, int offset) {
        int segments = bytes[offset + 26] & 255;
        int length = 27 + segments;
        for (int index = 0; index < segments; index++) length += bytes[offset + 27 + index] & 255;
        Arrays.fill(bytes, offset + 22, offset + 26, (byte) 0);
        int crc = 0;
        for (int index = offset; index < offset + length; index++) {
            crc ^= (bytes[index] & 255) << 24;
            for (int bit = 0; bit < 8; bit++) crc = (crc << 1) ^ (crc < 0 ? 0x04c11db7 : 0);
        }
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(offset + 22, crc);
    }

    private static int[] pageOffsets(byte[] bytes) {
        java.util.ArrayList<Integer> result = new java.util.ArrayList<>();
        for (int offset = 0; offset < bytes.length;) {
            result.add(offset);
            int segments = bytes[offset + 26] & 255;
            int length = 27 + segments;
            for (int index = 0; index < segments; index++) length += bytes[offset + 27 + index] & 255;
            offset += length;
        }
        return result.stream().mapToInt(Integer::intValue).toArray();
    }

    private static byte[] join(byte[] first, byte[] second) {
        byte[] result = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }
}
