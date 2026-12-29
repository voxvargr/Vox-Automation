package dev.voxvargr.automation;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;

import java.io.File;

/** Reads the staged recording itself; phone call elapsed time is not audio duration. */
final class CallTranscriptDuration {
    static final long MINIMUM_MILLIS = 5_000L;
    static final long UNKNOWN_MILLIS = -1L;

    enum Decision { KEEP, TOO_SHORT, UNKNOWN }

    private CallTranscriptDuration() { }

    static Decision classify(long durationMillis, boolean ignoreShort) {
        if (!ignoreShort) return Decision.KEEP;
        if (durationMillis < 0) return Decision.UNKNOWN;
        return durationMillis < MINIMUM_MILLIS ? Decision.TOO_SHORT : Decision.KEEP;
    }

    /** Call off the UI thread, after a bounded stable private copy has been staged. */
    static long readMillis(File stagedAudio) {
        if (stagedAudio == null || !stagedAudio.isFile() || stagedAudio.length() <= 0
                || stagedAudio.length() > CallTranscriptProtocol.MAX_AUDIO_BYTES) {
            return UNKNOWN_MILLIS;
        }
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(stagedAudio.getAbsolutePath());
            long value = parseMillis(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (value >= 0) return value;
        } catch (Exception unavailable) {
            // Some firmware/container combinations omit duration; try the audio track metadata.
        }
        long extractedDuration = UNKNOWN_MILLIS;
        MediaExtractor extractor = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(stagedAudio.getAbsolutePath());
            long durationMicros = -1;
            int audioTracks = 0;
            for (int index = 0; index < extractor.getTrackCount(); index++) {
                MediaFormat format = extractor.getTrackFormat(index);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                audioTracks++;
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationMicros = format.getLong(MediaFormat.KEY_DURATION);
                }
            }
            // Ambiguous multi-audio files cannot be classified from one track's duration.
            if (audioTracks == 1 && durationMicros >= 0) {
                extractedDuration = durationMicros / 1_000L;
            }
        } catch (Exception unavailable) {
            // The independent Ogg/Opus timing fallback does not use a platform media service.
        } finally {
            try { if (extractor != null) extractor.release(); }
            catch (RuntimeException ignored) { /* An unavailable native parser stays unavailable. */ }
        }
        return extractedDuration >= 0 ? extractedDuration
                : CallTranscriptOggDuration.readMillis(stagedAudio);
    }

    static long parseMillis(String value) {
        if (value == null || !value.matches("[0-9]{1,19}")) return UNKNOWN_MILLIS;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException unavailable) {
            return UNKNOWN_MILLIS;
        }
    }
}
