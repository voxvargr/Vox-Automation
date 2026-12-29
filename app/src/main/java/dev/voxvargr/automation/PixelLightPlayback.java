package dev.voxvargr.automation;

/** Tracks finite hardware playback independently from noisy Android condition callbacks. */
final class PixelLightPlayback {
    private String signature;
    private long submittedAt;
    private long expiresAt;
    private long renewAt;

    boolean shouldSubmit(String appearance, long now, long nextPolicyDeadline) {
        requireSignature(appearance);
        if (signature == null || !signature.equals(appearance) || now < submittedAt) return true;
        // A new earlier quiet/expiry boundary must also bound output already sent to the controller.
        if (hasActiveLease(now) && nextPolicyDeadline > now && nextPolicyDeadline < expiresAt) return true;
        return now >= renewAt;
    }

    void submitted(String appearance, long now, long durationMs, long renewDelayMs) {
        requireSignature(appearance);
        if (now < 0 || durationMs < 1 || durationMs > 60_000 || renewDelayMs < 0 || renewDelayMs > 60_000)
            throw new IllegalArgumentException("Invalid finite playback lease");
        signature = appearance;
        submittedAt = now;
        expiresAt = add(now, durationMs);
        renewAt = add(now, Math.max(durationMs, renewDelayMs));
    }

    long nextEvaluationAt(long now, long policyDeadline) {
        long next = policyDeadline > now ? policyDeadline : 0;
        if (signature == null) return next;
        long renewal = now < submittedAt || renewAt <= now ? now : renewAt;
        return next == 0 ? renewal : Math.min(next, renewal);
    }

    boolean hasActiveLease(long now) {
        return signature != null && now >= submittedAt && now < expiresAt;
    }

    void clear() { signature = null; submittedAt = 0; expiresAt = 0; renewAt = 0; }

    private static void requireSignature(String value) {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("Missing playback appearance");
    }

    private static long add(long a, long b) { return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b; }
}
