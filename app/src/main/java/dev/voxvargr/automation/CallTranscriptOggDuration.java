package dev.voxvargr.automation;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Original bounded Ogg/Opus timing reader. No decoded audio or bitrate estimate is needed.
 * Container timing follows RFC 7845 sections 4.2-4.5; packet timing follows RFC 6716 section 3.1.
 * Android packet-start granules plus an empty EOS packet are accepted only when
 * that timing pattern is consistent throughout. See AOSP OggWriter/OggExtractor
 * and https://github.com/chenxiaolong/BCR/pull/922 for Android's EOS workaround.
 * This checks container timing, not whether the compressed speech is decodable.
 */
final class CallTranscriptOggDuration {
    private static final int MAX_PACKET_BYTES = 1_048_576;
    private static final int MAX_PAGES = 5_000_000;
    private static final int[] CRC_TABLE = crcTable();

    private CallTranscriptOggDuration() { }

    static long readMillis(File file) {
        if (file == null || !file.isFile() || file.length() <= 0
                || file.length() > CallTranscriptProtocol.MAX_AUDIO_BYTES) return -1;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long length = input.length();
            if (length <= 0 || length > CallTranscriptProtocol.MAX_AUDIO_BYTES) return -1;
            int serial = 0, sequence = 0, packets = 0, preSkip = -1;
            boolean continued = false, sawAudio = false, ended = false, packetStartTiming = false;
            long initialGranule = -1, priorGranule = -1, finalGranule = -1;
            long priorPageSamples = 0;
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
            for (int page = 0; input.getFilePointer() < length; page++) {
                if (page >= MAX_PAGES || ended || Thread.currentThread().isInterrupted()) return -1;
                byte[] header = new byte[27];
                input.readFully(header);
                if (header[0] != 'O' || header[1] != 'g' || header[2] != 'g'
                        || header[3] != 'S' || header[4] != 0) return -1;
                int flags = header[5] & 255;
                boolean eos = (flags & 4) != 0;
                if ((flags & ~7) != 0 || ((flags & 1) != 0) != continued) return -1;
                int pageSerial = littleInt(header, 14);
                if (page == 0) {
                    if (flags != 2) return -1;
                    serial = pageSerial;
                } else if ((flags & 2) != 0 || pageSerial != serial) return -1;
                if (littleInt(header, 18) != sequence++) return -1;
                long granule = littleLong(header, 6);
                if (granule < -1) return -1;
                byte[] laces = new byte[header[26] & 255];
                input.readFully(laces);
                int bodyBytes = 0;
                for (byte lace : laces) bodyBytes += lace & 255;
                if (input.getFilePointer() + bodyBytes > length) return -1;
                byte[] body = new byte[bodyBytes];
                input.readFully(body);
                int checksum = littleInt(header, 22);
                Arrays.fill(header, 22, 26, (byte) 0);
                if (crc(crc(crc(0, header), laces), body) != checksum) return -1;
                boolean headerPage = packets < 2;
                int offset = 0, completedAudio = 0;
                long pageSamples = 0;
                boolean containedHeader = false, emptyTerminator = false;
                for (byte laceByte : laces) {
                    int lace = laceByte & 255;
                    if (packet.size() + lace > MAX_PACKET_BYTES) return -1;
                    packet.write(body, offset, lace);
                    offset += lace;
                    continued = lace == 255;
                    if (continued) continue;
                    byte[] bytes = packet.toByteArray();
                    packet.reset();
                    if (packets == 0) {
                        if (page != 0 || laces.length != 1 || !isMagic(bytes, "OpusHead")
                                || bytes.length != 19 || bytes[8] != 1
                                || (bytes[9] != 1 && bytes[9] != 2) || bytes[18] != 0) return -1;
                        preSkip = (bytes[10] & 255) | (bytes[11] & 255) << 8;
                        containedHeader = true;
                    } else if (packets == 1) {
                        if (!validTags(bytes)) return -1;
                        containedHeader = true;
                    } else {
                        if (containedHeader) return -1;
                        if (bytes.length == 0) {
                            if (!eos || !sawAudio || laces.length != 1 || bodyBytes != 0) return -1;
                            emptyTerminator = true;
                            continue;
                        }
                        int samples = packetSamples(bytes);
                        if (samples < 0) return -1;
                        pageSamples += samples;
                        completedAudio++;
                    }
                    packets++;
                }
                if ((containedHeader || headerPage) && (granule != 0 || eos)) return -1;
                if (completedAudio > 0) {
                    if (granule < 0) return -1;
                    if (!sawAudio) {
                        if (!eos && granule < pageSamples) {
                            if (granule != 0 || completedAudio != 1 || continued) return -1;
                            packetStartTiming = true;
                        }
                        initialGranule = Math.max(0, granule - pageSamples);
                        sawAudio = true;
                    } else if (packetStartTiming) {
                        long expected = priorGranule + priorPageSamples;
                        if (eos || completedAudio != 1 || continued || expected < priorGranule
                                || granule != expected) return -1;
                    } else {
                        long expected = priorGranule + pageSamples;
                        if (expected < priorGranule || granule < priorGranule
                                || (eos ? granule > expected : granule != expected)) return -1;
                    }
                    priorGranule = granule;
                    priorPageSamples = pageSamples;
                } else if (emptyTerminator) {
                    if (granule != priorGranule) return -1;
                } else if (!containedHeader && !headerPage && granule != -1) {
                    return -1;
                }
                if (eos) {
                    if (!sawAudio || (completedAudio == 0 && !emptyTerminator)
                            || (packetStartTiming && !emptyTerminator)
                            || continued || packet.size() != 0) return -1;
                    ended = true;
                    finalGranule = granule;
                }
            }
            long samples = finalGranule - initialGranule - preSkip;
            return ended && preSkip >= 0 && samples >= 0 ? samples / 48L : -1;
        } catch (Exception invalidOrUnavailable) {
            return -1;
        }
    }

    private static boolean validTags(byte[] bytes) {
        if (bytes.length < 16 || !isMagic(bytes, "OpusTags")) return false;
        long vendor = Integer.toUnsignedLong(littleInt(bytes, 8));
        if (vendor > bytes.length - 16L) return false;
        int offset = 12 + (int) vendor;
        long comments = Integer.toUnsignedLong(littleInt(bytes, offset));
        offset += 4;
        if (comments > (bytes.length - offset) / 4L) return false;
        for (long index = 0; index < comments; index++) {
            if (offset > bytes.length - 4) return false;
            long size = Integer.toUnsignedLong(littleInt(bytes, offset));
            offset += 4;
            if (size > bytes.length - offset) return false;
            offset += (int) size;
        }
        return true;
    }

    private static int packetSamples(byte[] packet) {
        if (packet.length < 1) return -1;
        int toc = packet[0] & 255;
        int config = toc >>> 3;
        int perFrame = config >= 16 ? 120 << (config & 3)
                : config >= 12 ? 480 << (config & 1)
                : (config & 3) == 3 ? 2_880 : 480 << (config & 3);
        int code = toc & 3;
        if ((code == 2 || code == 3) && packet.length < 2) return -1;
        int frames = code == 0 ? 1 : code != 3 ? 2 : packet[1] & 63;
        int samples = frames * perFrame;
        return samples > 0 && samples <= 5_760 ? samples : -1;
    }

    private static boolean isMagic(byte[] bytes, String magic) {
        byte[] expected = magic.getBytes(StandardCharsets.US_ASCII);
        if (bytes.length < expected.length) return false;
        for (int index = 0; index < expected.length; index++) {
            if (bytes[index] != expected[index]) return false;
        }
        return true;
    }

    private static int littleInt(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | (bytes[offset + 1] & 255) << 8
                | (bytes[offset + 2] & 255) << 16 | bytes[offset + 3] << 24;
    }

    private static long littleLong(byte[] bytes, int offset) {
        return Integer.toUnsignedLong(littleInt(bytes, offset))
                | (long) littleInt(bytes, offset + 4) << 32;
    }

    private static int crc(int value, byte[] bytes) {
        for (byte item : bytes) value = (value << 8) ^ CRC_TABLE[(value >>> 24) ^ (item & 255)];
        return value;
    }

    private static int[] crcTable() {
        int[] table = new int[256];
        for (int index = 0; index < table.length; index++) {
            int value = index << 24;
            for (int bit = 0; bit < 8; bit++) {
                value = (value << 1) ^ (value < 0 ? 0x04c11db7 : 0);
            }
            table[index] = value;
        }
        return table;
    }
}
