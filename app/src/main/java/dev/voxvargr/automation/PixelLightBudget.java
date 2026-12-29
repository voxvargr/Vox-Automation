package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Reserves worst-case light-on time before submission. A crash never refunds a reservation. */
final class PixelLightBudget {
    static final long WINDOW_MS = 600_000;
    static final long LIMIT_MS = 300_000;
    private static final int MAX_RECORDS = 2_048;
    private final List<long[]> reservations = new ArrayList<>();
    private long blockedUntil;
    private long lastAt;

    PixelLightBudget(long now, JSONObject snapshot) {
        lastAt = now;
        if (snapshot == null) return;
        try {
            if (snapshot.getInt("version") != 1 || snapshot.getLong("at") > now || now < 0)
                throw new IllegalArgumentException("Budget clock or format changed");
            blockedUntil = Math.max(0, snapshot.getLong("blockedUntil"));
            JSONArray records = snapshot.getJSONArray("reservations");
            if (records.length() > MAX_RECORDS) throw new IllegalArgumentException("Budget too large");
            long savedAt = snapshot.getLong("at");
            for (int i = 0; i < records.length(); i++) {
                JSONObject row = records.getJSONObject(i);
                long start = row.getLong("start"), end = row.getLong("end");
                if (start < 0 || end <= start || end - start > 60_000 || start > savedAt)
                    throw new IllegalArgumentException("Invalid budget reservation");
                if (safeAdd(end, WINDOW_MS) > now) reservations.add(new long[]{start, end});
            }
        } catch (Exception invalid) {
            reservations.clear();
            blockedUntil = safeAdd(now, WINDOW_MS);
        }
    }

    synchronized boolean reserve(long now, long durationMs) {
        advance(now);
        if (!validDuration(durationMs) || now < blockedUntil || reservations.size() >= MAX_RECORDS
                || usedAt(now) + durationMs > LIMIT_MS) return false;
        reservations.add(new long[]{now, safeAdd(now, durationMs)});
        return true;
    }

    synchronized long nextAvailableAt(long now, long durationMs) {
        advance(now);
        if (!validDuration(durationMs)) return Long.MAX_VALUE;
        long candidate = Math.max(now, blockedUntil);
        List<Long> changes = new ArrayList<>();
        changes.add(candidate);
        for (long[] reservation : reservations) changes.add(Math.max(candidate, safeAdd(reservation[1], WINDOW_MS)));
        changes.sort(Long::compare);
        for (long at : changes) {
            int count = 0;
            for (long[] reservation : reservations) if (safeAdd(reservation[1], WINDOW_MS) > at) count++;
            if (count < MAX_RECORDS && usedAt(at) + durationMs <= LIMIT_MS) return at;
        }
        return Long.MAX_VALUE;
    }

    synchronized long remainingMs(long now) {
        advance(now);
        if (now < blockedUntil || reservations.size() >= MAX_RECORDS) return 0;
        return Math.max(0, LIMIT_MS - usedAt(now));
    }

    synchronized JSONObject snapshot(long now) {
        advance(now);
        JSONObject result = new JSONObject(); JSONArray records = new JSONArray();
        try {
            result.put("version", 1); result.put("at", now); result.put("blockedUntil", blockedUntil);
            for (long[] reservation : reservations) {
                JSONObject row = new JSONObject(); row.put("start", reservation[0]); row.put("end", reservation[1]);
                records.put(row);
            }
            result.put("reservations", records);
        } catch (Exception invalid) { throw new IllegalStateException(invalid); }
        return result;
    }

    private void advance(long now) {
        if (now < lastAt) blockedUntil = safeAdd(now, WINDOW_MS);
        lastAt = now;
        for (Iterator<long[]> it = reservations.iterator(); it.hasNext(); )
            if (safeAdd(it.next()[1], WINDOW_MS) <= now) it.remove();
    }

    // Charging the full reservation until its end leaves the rolling window is deliberately conservative.
    private long usedAt(long now) {
        long total = 0;
        for (long[] reservation : reservations)
            if (safeAdd(reservation[1], WINDOW_MS) > now) total += reservation[1] - reservation[0];
        return total;
    }

    private static boolean validDuration(long duration) { return duration > 0 && duration <= 60_000; }
    private static long safeAdd(long a, long b) { return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b; }
}
