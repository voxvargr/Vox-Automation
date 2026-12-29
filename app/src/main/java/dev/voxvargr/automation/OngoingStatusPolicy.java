package dev.voxvargr.automation;

import java.util.ArrayList;
import java.util.List;

/** Tracks successfully submitted plain status content, under OngoingNotification's lock. */
final class OngoingStatusPolicy {
    private List<String> published;

    // null means a transfer is present: always publish its progress/actions conservatively.
    boolean shouldPublish(List<String> current) {
        return current == null || published == null || !published.equals(current);
    }

    boolean hasPublishedStatus() { return published != null; }

    void published(List<String> current) {
        published = current == null ? null : new ArrayList<>(current);
    }

    void invalidate() { published = null; }
}
