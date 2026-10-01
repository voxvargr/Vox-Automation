package dev.voxvargr.automation;

import java.util.BitSet;

/**
 * Privacy-safe durable state for one multipart carrier-SMS send.
 *
 * <p>The encoded form intentionally contains no destination or message content. It stores only
 * an opaque batch ID, generic event kind, timestamps, part progress, an existing dedupe hash, and
 * (for battery alerts) the reported percentage.</p>
 */
final class WorkPhoneSmsBatch {
    static final long MAX_AGE_MS = 30L * 60L * 1000L;
    static final int MAX_PARTS = 64;

    static final String KIND_MISSED_CALL = "m";
    static final String KIND_SMS = "s";
    static final String KIND_RCS = "r";
    static final String KIND_NOTIFICATION = "n";
    static final String KIND_BATTERY = "b";
    static final String KIND_TEST = "t";

    private static final String VERSION = "1";

    final String id;
    final long createdMs;
    final String kind;
    final int partCount;
    final String eventHash;
    final int batteryPercent;
    private final BitSet successfulParts;

    private WorkPhoneSmsBatch(
            String id,
            long createdMs,
            String kind,
            int partCount,
            BitSet successfulParts,
            String eventHash,
            int batteryPercent
    ) {
        this.id = id;
        this.createdMs = createdMs;
        this.kind = kind;
        this.partCount = partCount;
        this.successfulParts = (BitSet) successfulParts.clone();
        this.eventHash = eventHash;
        this.batteryPercent = batteryPercent;
    }

    static WorkPhoneSmsBatch create(
            String id,
            long createdMs,
            String kind,
            int partCount,
            String eventHash,
            int batteryPercent
    ) {
        if (!validId(id)
                || createdMs <= 0L
                || !validKind(kind)
                || partCount <= 0
                || partCount > MAX_PARTS
                || !validHash(eventHash)
                || (KIND_BATTERY.equals(kind)
                ? batteryPercent < 0 || batteryPercent > 100
                : batteryPercent != -1)
                || (isAutomaticKind(kind) && eventHash.length() == 0)
                || (!isAutomaticKind(kind) && eventHash.length() != 0)) {
            throw new IllegalArgumentException("Invalid SMS batch metadata");
        }
        return new WorkPhoneSmsBatch(
                id,
                createdMs,
                kind,
                partCount,
                new BitSet(partCount),
                eventHash,
                batteryPercent
        );
    }

    static WorkPhoneSmsBatch parse(String encoded) {
        if (encoded == null || encoded.length() == 0) {
            return null;
        }
        String[] fields = encoded.split("\\|", -1);
        if (fields.length != 8 || !VERSION.equals(fields[0])) {
            return null;
        }
        try {
            String id = fields[1];
            long createdMs = Long.parseLong(fields[2]);
            String kind = fields[3];
            int partCount = Integer.parseInt(fields[4]);
            String eventHash = fields[6];
            int batteryPercent = Integer.parseInt(fields[7]);
            WorkPhoneSmsBatch batch = create(
                    id,
                    createdMs,
                    kind,
                    partCount,
                    eventHash,
                    batteryPercent
            );
            if (fields[5].length() == 0) {
                return batch;
            }
            for (String rawIndex : fields[5].split(",")) {
                int index = Integer.parseInt(rawIndex);
                if (!batch.markPartSucceeded(index)) {
                    return null;
                }
            }
            return batch;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    String encode() {
        StringBuilder successful = new StringBuilder();
        for (int index = successfulParts.nextSetBit(0);
             index >= 0;
             index = successfulParts.nextSetBit(index + 1)) {
            if (successful.length() > 0) {
                successful.append(',');
            }
            successful.append(index);
        }
        return VERSION + "|" + id
                + "|" + createdMs
                + "|" + kind
                + "|" + partCount
                + "|" + successful
                + "|" + eventHash
                + "|" + batteryPercent;
    }

    boolean isFresh(long nowMs) {
        return createdMs > 0L
                && createdMs <= nowMs + 60_000L
                && nowMs - createdMs <= MAX_AGE_MS;
    }

    boolean markPartSucceeded(int partIndex) {
        if (partIndex < 0 || partIndex >= partCount || successfulParts.get(partIndex)) {
            return false;
        }
        successfulParts.set(partIndex);
        return true;
    }

    boolean isComplete() {
        return successfulParts.cardinality() == partCount;
    }

    boolean isAutomatic() {
        return isAutomaticKind(kind);
    }

    boolean isBattery() {
        return KIND_BATTERY.equals(kind);
    }

    String eventLabel() {
        if (KIND_MISSED_CALL.equals(kind)) {
            return "missed call";
        }
        if (KIND_SMS.equals(kind)) {
            return "SMS";
        }
        if (KIND_NOTIFICATION.equals(kind)) {
            return "notification";
        }
        if (KIND_RCS.equals(kind)) {
            return "RCS";
        }
        if (KIND_BATTERY.equals(kind)) {
            return "battery";
        }
        return "test";
    }

    static String kindForEventLabel(String eventLabel) {
        if ("missed call".equals(eventLabel)) {
            return KIND_MISSED_CALL;
        }
        if ("SMS".equals(eventLabel)) {
            return KIND_SMS;
        }
        if ("notification".equals(eventLabel)) {
            return KIND_NOTIFICATION;
        }
        if ("RCS".equals(eventLabel)) {
            return KIND_RCS;
        }
        if ("battery".equals(eventLabel)) {
            return KIND_BATTERY;
        }
        if ("test".equals(eventLabel)) {
            return KIND_TEST;
        }
        throw new IllegalArgumentException("Unknown SMS event kind");
    }

    private static boolean isAutomaticKind(String kind) {
        return KIND_MISSED_CALL.equals(kind)
                || KIND_SMS.equals(kind)
                || KIND_RCS.equals(kind)
                || KIND_NOTIFICATION.equals(kind);
    }

    private static boolean validKind(String kind) {
        return isAutomaticKind(kind)
                || KIND_BATTERY.equals(kind)
                || KIND_TEST.equals(kind);
    }

    private static boolean validId(String id) {
        if (id == null || id.length() < 16 || id.length() > 64) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char character = id.charAt(i);
            if (!((character >= 'a' && character <= 'z')
                    || (character >= 'A' && character <= 'Z')
                    || (character >= '0' && character <= '9')
                    || character == '-'
                    || character == '_')) {
                return false;
            }
        }
        return true;
    }

    private static boolean validHash(String hash) {
        if (hash == null || hash.length() > 64) {
            return false;
        }
        for (int i = 0; i < hash.length(); i++) {
            char character = hash.charAt(i);
            if (!((character >= '0' && character <= '9')
                    || (character >= 'a' && character <= 'f'))) {
                return false;
            }
        }
        return true;
    }
}
