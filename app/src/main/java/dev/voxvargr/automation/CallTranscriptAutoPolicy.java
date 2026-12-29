package dev.voxvargr.automation;

/** Platform-independent call-end and retry rules for the optional automatic pipeline. */
final class CallTranscriptAutoPolicy {
    static final long CALL_END_DELAY_MS = 5_000L;
    static final long FIRST_RETRY_MS = 30_000L;
    static final long MAX_RETRY_MS = 15L * 60L * 1_000L;
    static final int SETTLE_PASSES = 3;
    static final int IDLE = 0;
    static final int RINGING = 1;
    static final int OFFHOOK = 2;
    static final int UNKNOWN = -1;

    private CallTranscriptAutoPolicy() { }

    static final class Transition {
        final boolean sawOffhook;
        final boolean callEnded;
        final boolean pause;

        Transition(boolean sawOffhook, boolean callEnded, boolean pause) {
            this.sawOffhook = sawOffhook;
            this.callEnded = callEnded;
            this.pause = pause;
        }
    }

    static Transition observe(boolean sawOffhook, int announced, int aggregate) {
        if (announced == OFFHOOK) return new Transition(true, false, true);
        if (announced == RINGING) return new Transition(sawOffhook, false, true);
        // An idle broadcast for one SIM cannot finish another SIM's active call.
        // Unknown aggregate state also fails closed until a later idle/reconcile.
        if (announced == IDLE && aggregate == IDLE) {
            return new Transition(false, sawOffhook, false);
        }
        return new Transition(sawOffhook, false, aggregate != IDLE);
    }

    static long retryDelay(int completedPendingPasses, int settleRemaining) {
        if (settleRemaining > 0) return FIRST_RETRY_MS;
        int exponent = Math.min(5, Math.max(0, completedPendingPasses - 1));
        return Math.min(MAX_RETRY_MS, FIRST_RETRY_MS << exponent);
    }

    static long remainingDelay(long now, long due) {
        if (due <= now) return 0L;
        long difference = due - now;
        // A backwards clock correction must not postpone durable work indefinitely.
        if (difference < 0L || difference > MAX_RETRY_MS) return CALL_END_DELAY_MS;
        return difference;
    }

    static long remainingDelay(long nowWall, long dueWall, long nowElapsed,
                               long dueElapsed, int bootCount, int deadlineBootCount) {
        long wallDelay = remainingDelay(nowWall, dueWall);
        if (bootCount < 0 || bootCount != deadlineBootCount || dueElapsed <= nowElapsed) {
            return wallDelay;
        }
        // Wall-clock corrections cannot shorten a post-call delay within the same boot.
        return Math.max(wallDelay, dueElapsed - nowElapsed);
    }
}
