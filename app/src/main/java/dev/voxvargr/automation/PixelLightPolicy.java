package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Event-driven, Android-free arbitration. Notification contents are kept only in this volatile map. */
final class PixelLightPolicy {
    static final class Event {
        String id = "", pkg = "", personKey = "", contactKey = "", title = "", text = "";
        String kind = "notification", callState = "";
        int userId, iconColor, wallpaperColor;
        long postedAt;
        boolean alert, favourite, savedContact, allowedByDnd = true;
    }

    static final class Inputs {
        boolean screenOn, dnd, batterySaver, charging, faceDown, pocket, rearCamera, camera, microphone, normalBudgetBlocked;
        int batteryPercent = 100;
        String gemini = "";
    }

    static final class Decision {
        boolean active, announce, rainbowColors, ambient;
        String pattern = "pulse", reason = "idle", sourceEventId = "", matchedRule = "";
        int color = 0x80bfff, brightness = 90, periodMs;
        double speed = 1;
        int[] segmentColors;
        long nextAt, heartbeatGapMs, sourcePostedAt = -1;
    }

    private static final class Candidate {
        final Event event;
        final JSONObject look;
        final String rule;
        Candidate(Event event, JSONObject look, String rule) { this.event = event; this.look = look; this.rule = rule; }
    }

    private JSONObject config;
    private final Map<String, Event> events = new LinkedHashMap<>();
    private long chargingAt = -1, fullAt = -1, cameraAt = -1, microphoneAt = -1, dndAt = -1, lowUntil;
    private long dndTransitionAt = -1;
    private boolean dndSeen, previousDnd;
    private int previousBattery = -1;
    private long nextAt;

    PixelLightPolicy(JSONObject config) { setConfig(config); }
    void setConfig(JSONObject value) { config = PixelLightConfig.normalize(value); }

    void put(Event event) {
        if (event == null || event.id == null || event.id.isEmpty() || event.pkg == null || event.pkg.isEmpty()) return;
        Event copy = new Event(); copy.id = event.id; copy.pkg = event.pkg; copy.userId = event.userId;
        copy.personKey = safe(event.personKey); copy.contactKey = safe(event.contactKey);
        copy.title = bounded(event.title, 4_096); copy.text = bounded(event.text, 8_192);
        copy.kind = safe(event.kind); copy.callState = safe(event.callState); copy.postedAt = event.postedAt;
        copy.alert = event.alert; copy.favourite = event.favourite; copy.allowedByDnd = event.allowedByDnd;
        copy.savedContact = event.savedContact;
        copy.iconColor = event.iconColor; copy.wallpaperColor = event.wallpaperColor;
        if (!events.containsKey(copy.id) && events.size() >= 500) {
            String oldest = events.values().stream().min(Comparator.comparingLong(e -> e.postedAt)).map(e -> e.id).orElse(null);
            events.remove(oldest);
        }
        events.put(copy.id, copy);
    }

    void remove(String id) { events.remove(id); }
    void clear() { events.clear(); }
    boolean hasEvents() { return !events.isEmpty(); }
    int eventCount() { return events.size(); }

    Decision decide(long now, Inputs inputs) {
        Inputs in = inputs == null ? new Inputs() : inputs;
        nextAt = 0;
        if (!config.optBoolean("enabled")) return dark("disabled");
        updateConditions(now, in);
        Decision guarded = commonGuard(now, in, true);
        if (guarded != null) return guarded;
        if (in.normalBudgetBlocked) return ambientDecision(now, in, "lighting_budget");
        String cameraMode = config.optString("cameraMode");
        if (config.optBoolean("screenOffOnly") && in.screenOn) return ambientOrDark(now, in, "screen_on");

        boolean globalQuiet = quietNow(config.optJSONObject("quiet"), now);
        List<Candidate> notifications = new ArrayList<>(), calls = new ArrayList<>();
        long expirySeconds = config.optLong("autoDismissSeconds");
        for (Event event : events.values()) {
            if (event.postedAt < 0 || event.postedAt > now + 60_000) continue;
            boolean call = "call".equals(event.kind);
            if (call && !("ringing".equals(event.callState) || "incoming".equals(event.callState))) continue;
            if (call && !config.optJSONObject("calls").optBoolean("enabled")) continue;
            if (!call && expirySeconds > 0) {
                long expiry = add(event.postedAt, expirySeconds * 1_000);
                if (now >= expiry) continue;
                schedule(expiry);
            }
            Candidate candidate = resolve(event, call, now, globalQuiet, in);
            if (candidate == null) continue;
            if (candidate.look.optBoolean("respectDnd") && in.dnd && !event.allowedByDnd) continue;
            if (!call && in.batteryPercent < config.optInt("minBattery")) continue;
            (call ? calls : notifications).add(candidate);
        }
        Comparator<Candidate> order = Comparator.<Candidate>comparingLong(c -> c.event.postedAt).reversed()
                .thenComparing(c -> c.event.id).thenComparing(c -> c.event.pkg);
        calls.sort(order); notifications.sort(order);
        if (!paused("calls") && !calls.isEmpty()) return eventDecision(calls.get(0), "calls", now, in, true);
        if (!globalQuiet && !paused("gemini") && config.optBoolean("gemini") && !safe(in.gemini).isEmpty()) {
            String state = safe(in.gemini);
            if ("listening".equals(state) || "thinking".equals(state) || "replying".equals(state))
                return indicator("gemini", config.optString("geminiPattern").isEmpty() ? "gemini_" + state
                        : config.optString("geminiPattern"), config.optInt("geminiColor"), in);
        }
        if (!globalQuiet && !paused("camera") && (config.optBoolean("camera") || "indicator".equals(cameraMode)) && in.camera && now < add(cameraAt, 60_000)) {
            schedule(add(cameraAt, 60_000));
            return indicator("camera", config.optString("cameraPattern"), config.optInt("cameraColor"), in);
        }
        if (!globalQuiet && !paused("microphone") && config.optBoolean("microphone") && in.microphone && now < add(microphoneAt, 60_000)) {
            schedule(add(microphoneAt, 60_000));
            return indicator("microphone", config.optString("microphonePattern"), config.optInt("microphoneColor"), in);
        }

        JSONArray priority = config.optJSONArray("priority");
        for (int i = 0; i < priority.length(); i++) {
            String category = priority.optString(i);
            if (paused(category)) continue;
            if ("notifications".equals(category) && !notifications.isEmpty()) return notificationDecision(notifications, now, in);
            if (globalQuiet) continue;
            if ("low_battery".equals(category) && lowUntil > now) {
                schedule(lowUntil); return indicator(category, "flash", 0xff3333, in);
            }
            if ("dnd".equals(category)) {
                JSONObject dnd = config.optJSONObject("dndIndicator");
                long duration = dnd.optLong("durationSeconds") * 1_000;
                boolean sweep = dnd.optBoolean("sweeps") && dndTransitionAt >= 0 && now < add(dndTransitionAt, 1_000);
                if (dnd.optBoolean("enabled") && sweep) {
                    schedule(add(dndTransitionAt, 1_000));
                    return indicator(category, in.dnd ? "wave" : "orbit", dnd.optInt("color", 0x9966cc), in);
                }
                if (dnd.optBoolean("enabled") && in.dnd && (duration == 0 || now < add(dndAt, duration))) {
                    if (duration > 0) schedule(add(dndAt, duration));
                    return indicator(category, dnd.optString("pattern"), dnd.optInt("color", 0x9966cc), in);
                }
            }
            if ("charging".equals(category)) {
                Decision charging = chargingDecision(now, in); if (charging != null) return charging;
            }
        }
        return ambientOrDark(now, in, globalQuiet ? "quiet_hours" : in.dnd && config.optBoolean("respectDnd") ? "dnd" : "idle");
    }

    /** Independently prepares a queued baseline without advancing alert or indicator lifecycles. */
    Decision ambientDecision(long now, Inputs inputs) {
        return ambientDecision(now, inputs == null ? new Inputs() : inputs, "idle");
    }

    private Decision ambientDecision(long now, Inputs in, String fallbackReason) {
        long previousDeadline = nextAt;
        nextAt = 0;
        try {
            Decision guarded = commonGuard(now, in, config.optJSONObject("ambient").optBoolean("respectQuiet"));
            return guarded == null ? ambientOrDark(now, in, fallbackReason) : guarded;
        } finally { nextAt = previousDeadline; }
    }

    private Decision commonGuard(long now, Inputs in, boolean includeQuietBoundary) {
        if (!config.optBoolean("enabled")) return dark("disabled");
        if (includeQuietBoundary) schedule(nextQuietBoundary(config.optJSONObject("quiet"), now));
        long pause = config.optLong("pauseUntil");
        if (pause > now) { schedule(pause); return dark("paused"); }
        if (config.optBoolean("pauseBatterySaver") && in.batterySaver) return dark("battery_saver");
        String cameraMode = config.optString("cameraMode");
        if (("suppress_rear".equals(cameraMode) && in.rearCamera)
                || ("suppress_all".equals(cameraMode) && in.camera)) return dark("camera_guard");
        if (config.optBoolean("faceDownOnly") && !in.faceDown) return dark("face_up");
        if (config.optBoolean("pocket") && in.pocket) return dark("pocket");
        return null;
    }

    // Only called after all master, pause, saver, camera, pocket and orientation guards passed.
    private Decision ambientOrDark(long now, Inputs in, String fallbackReason) {
        JSONObject ambient = config.optJSONObject("ambient");
        if (!ambient.optBoolean("enabled") || ambient.optInt("brightness") == 0) return dark(fallbackReason);
        if (ambient.optBoolean("screenOffOnly") && in.screenOn) return dark("screen_on");
        if (ambient.optBoolean("respectQuiet") && quietNow(config.optJSONObject("quiet"), now)) return dark("quiet_hours");
        if (ambient.optBoolean("respectDnd") && in.dnd) return dark("dnd");
        if (!in.charging && in.batteryPercent < config.optInt("minBattery")) return dark("ambient_low_battery");
        Decision result = new Decision(); result.active = true; result.ambient = true; result.reason = "ambient";
        result.pattern = ambient.optString("pattern"); result.color = ambient.optInt("color") & 0xffffff;
        result.brightness = ambient.optInt("brightness"); result.speed = ambient.optDouble("speed");
        result.rainbowColors = "rainbow".equals(ambient.optString("colorMode")); result.nextAt = nextAt;
        return result;
    }

    private Candidate resolve(Event event, boolean call, long now, boolean globalQuiet, Inputs in) {
        JSONObject app = config.optJSONObject("apps").optJSONObject(event.pkg);
        if (!call && app != null && !app.optBoolean("enabled", true)) return null;
        JSONObject winning = null; int best = Integer.MAX_VALUE;
        JSONArray rules = config.optJSONArray("rules");
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (!rule.optBoolean("enabled", true) || !matches(rule, event, call)) continue;
            int rank = rank(rule.optString("kind"));
            if (rank < best) { best = rank; winning = rule; }
        }
        boolean missed = "missed_call".equals(event.kind) && config.optJSONObject("calls").optBoolean("enabled");
        if (!call && !missed && app == null && winning == null) return null;
        JSONObject look = new JSONObject();
        put(look, "pattern", config.optString("defaultPattern")); put(look, "color", config.optInt("defaultColor"));
        put(look, "colorMode", config.optString("defaultColorMode"));
        put(look, "brightness", config.optInt("brightness")); put(look, "speed", config.optDouble("speed"));
        put(look, "announce", config.optBoolean("announce")); put(look, "respectQuiet", true);
        put(look, "respectDnd", config.optBoolean("respectDnd")); put(look, "faceDownOnly", false);
        if (app != null) overlay(look, app);
        if (call || missed) { overlay(look, config.optJSONObject("calls")); put(look, "colorMode", "custom"); }
        if (call) {
            JSONObject calls = config.optJSONObject("calls");
            String prefix = event.savedContact ? "saved" : "unknown";
            put(look, "pattern", calls.optString(prefix + "Pattern", calls.optString("pattern")));
            put(look, "color", calls.optInt(prefix + "Color", calls.optInt("color")));
        }
        if (winning != null) overlay(look, winning);
        if (look.optBoolean("off") || (globalQuiet && look.optBoolean("respectQuiet", true))) return null;
        if (look.optBoolean("faceDownOnly") && !in.faceDown) return null;
        JSONObject ownQuiet = look.optJSONObject("quiet");
        schedule(nextQuietBoundary(ownQuiet, now)); if (quietNow(ownQuiet, now)) return null;
        if (winning != null && winning.has("color") && !winning.has("colorMode")) put(look, "colorMode", "custom");
        return new Candidate(event, look, winning == null ? "" : winning.optString("id"));
    }

    private static boolean matches(JSONObject rule, Event event, boolean call) {
        String pkg = rule.optString("pkg");
        if (!pkg.isEmpty() && !pkg.equals(event.pkg)) return false;
        if (rule.has("userId") && rule.optInt("userId") != event.userId) return false;
        String identity = rule.optString("identity");
        switch (rule.optString("kind")) {
            case "text":
                String text = "title".equals(rule.optString("match")) ? event.title : event.text;
                String needle = rule.optString("value").toLowerCase(Locale.ROOT);
                text = text.toLowerCase(Locale.ROOT);
                return "exact".equals(rule.optString("operator")) ? text.equals(needle) : text.contains(needle);
            case "person": return !identity.isEmpty() && identity.equals(event.personKey);
            case "contact": return !identity.isEmpty() && identity.equals(event.contactKey);
            case "favourite": return event.favourite;
            case "call_default": return call;
            default: return false;
        }
    }

    private static int rank(String kind) {
        switch (kind) { case "text": return 0; case "person": case "contact": return 1; case "favourite": return 2; default: return 3; }
    }

    private Decision notificationDecision(List<Candidate> source, long now, Inputs in) {
        Map<String, Candidate> byApp = new LinkedHashMap<>();
        for (Candidate candidate : source) byApp.putIfAbsent(candidate.event.userId + ":" + candidate.event.pkg, candidate);
        List<Candidate> list = new ArrayList<>(byApp.values());
        String mode = config.optString("notificationMode");
        Candidate selected = list.get(0);
        boolean fresh = selected.event.alert && now < add(selected.event.postedAt, config.optLong("alertSeconds") * 1_000);
        if ("cycle".equals(mode) && !fresh) {
            long interval = config.optLong("heartbeatSeconds") * 1_000;
            selected = list.get((int) Math.floorMod(now / interval, list.size()));
            schedule(add(now - Math.floorMod(now, interval), interval));
        }
        Decision result = eventDecision(selected, "notifications", now, in, false);
        boolean multi = "split".equals(mode) || "one_led".equals(mode);
        if (multi && (!result.announce || !selected.look.optBoolean("announce"))) {
            result.announce = false; result.heartbeatGapMs = 0;
            result.rainbowColors = false; // Per-app segment assignments retain their own colors.
            String split = config.optString("splitPattern");
            result.pattern = "spotlight".equals(split) ? "wave" : "rotate".equals(split) ? "orbit" : split;
            result.brightness = config.optInt("splitBrightness"); result.speed = config.optDouble("splitSpeed");
            result.active = result.brightness > 0;
            int count = Math.min(8, list.size()); result.segmentColors = new int[8];
            for (int led = 0; led < 8; led++) {
                int index = "split".equals(mode) ? led * count / 8 : led;
                if (index < count) result.segmentColors[led] = eventColor(list.get(index));
            }
        }
        return result;
    }

    private Decision eventDecision(Candidate candidate, String category, long now, Inputs in, boolean call) {
        Decision result = indicator(category, candidate.look.optString("pattern"), eventColor(candidate), in);
        result.sourceEventId = candidate.event.id; result.matchedRule = candidate.rule;
        result.sourcePostedAt = candidate.event.postedAt;
        result.brightness = candidate.look.optInt("brightness"); result.speed = candidate.look.optDouble("speed");
        if (config.optBoolean("batteryDim") && in.batteryPercent < 30) result.brightness = result.brightness * Math.max(10, in.batteryPercent) / 30;
        long burstEnd = add(candidate.event.postedAt, config.optLong("alertSeconds") * 1_000);
        result.announce = call || (candidate.event.alert && now < burstEnd);
        if (!call && !result.announce) {
            result.pattern = "heartbeat"; result.periodMs = config.optInt("heartbeatSeconds") * 1_000;
            result.heartbeatGapMs = config.optLong("heartbeatSeconds") * 1_000;
        } else if (!call) schedule(burstEnd);
        result.rainbowColors = "rainbow".equals(candidate.look.optString("colorMode"));
        result.active = result.brightness > 0; result.nextAt = nextAt;
        return result;
    }

    private int eventColor(Candidate candidate) {
        String mode = candidate.look.optString("colorMode");
        if ("wallpaper".equals(mode) && candidate.event.wallpaperColor != 0) return candidate.event.wallpaperColor & 0xffffff;
        if ("icon".equals(mode) && candidate.event.iconColor != 0) return candidate.event.iconColor & 0xffffff;
        return candidate.look.optInt("color") & 0xffffff;
    }

    private Decision chargingDecision(long now, Inputs in) {
        JSONObject battery = config.optJSONObject("battery");
        if (!in.charging || "off".equals(battery.optString("mode"))) return null;
        if ("plug".equals(battery.optString("mode"))) {
            long deadline = add(chargingAt, config.optLong("alertSeconds") * 1_000);
            if (now >= deadline) return null; schedule(deadline);
        }
        long fullTimeout = battery.optLong("fullTimeoutSeconds") * 1_000;
        if (fullAt >= 0 && fullTimeout > 0) { long end = add(fullAt, fullTimeout); if (now >= end) return null; schedule(end); }
        int color = in.batteryPercent >= 66 ? 0x33cc66 : in.batteryPercent >= 20 ? 0xffaa22 : 0xff3333;
        Decision result = indicator("charging", battery.optString("pattern"), color, in);
        result.segmentColors = new int[8];
        int lit = Math.max(1, Math.min(8, (in.batteryPercent * 8 + 99) / 100));
        boolean gradient = "gradient".equals(battery.optString("display"));
        for (int i = 0; i < lit; i++) result.segmentColors[i] = gradient ? PixelLightEffects.hue((i / 7.0) / 3) : color;
        return result;
    }

    private void updateConditions(long now, Inputs in) {
        chargingAt = in.charging ? chargingAt < 0 ? now : chargingAt : -1;
        fullAt = in.charging && in.batteryPercent >= 100 ? fullAt < 0 ? now : fullAt : -1;
        cameraAt = in.camera ? cameraAt < 0 ? now : cameraAt : -1;
        microphoneAt = in.microphone ? microphoneAt < 0 ? now : microphoneAt : -1;
        if ((!dndSeen && in.dnd) || (dndSeen && previousDnd != in.dnd)) dndTransitionAt = now;
        dndSeen = true; previousDnd = in.dnd;
        dndAt = in.dnd ? dndAt < 0 ? now : dndAt : -1;
        if (config.optJSONObject("dndIndicator").optBoolean("sweeps") && dndTransitionAt >= 0
                && now < add(dndTransitionAt, 1_000)) schedule(add(dndTransitionAt, 1_000));
        JSONObject battery = config.optJSONObject("battery"); int threshold = battery.optInt("lowThreshold");
        if (battery.optBoolean("lowEnabled") && previousBattery > threshold && in.batteryPercent <= threshold && !in.charging) lowUntil = add(now, 5_000);
        previousBattery = in.batteryPercent;
        if (lowUntil > now) schedule(lowUntil);
    }

    private Decision indicator(String category, String pattern, int color, Inputs in) {
        Decision result = new Decision(); result.active = config.optInt("brightness") > 0;
        result.pattern = pattern; result.color = color & 0xffffff; result.brightness = config.optInt("brightness");
        result.speed = config.optDouble("speed"); result.reason = category; result.nextAt = nextAt;
        return result;
    }
    private Decision dark(String reason) { Decision result = new Decision(); result.reason = reason; result.nextAt = nextAt; return result; }
    private boolean paused(String category) {
        JSONArray paused = config.optJSONArray("pausedCategories");
        for (int i = 0; i < paused.length(); i++) if (category.equals(paused.optString(i))) return true;
        return false;
    }
    private void schedule(long at) { if (at > 0 && (nextAt == 0 || at < nextAt)) nextAt = at; }

    static boolean quietNow(JSONObject quiet, long now) {
        if (quiet == null || !quiet.optBoolean("enabled")) return false;
        ZonedDateTime time = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault());
        int start = minutes(quiet.optString("start", "22:00")), end = minutes(quiet.optString("end", "07:00"));
        int minute = time.getHour() * 60 + time.getMinute();
        if (start < end) return day(quiet, time.getDayOfWeek().getValue()) && minute >= start && minute < end;
        return (minute >= start && day(quiet, time.getDayOfWeek().getValue()))
                || (minute < end && day(quiet, time.minusDays(1).getDayOfWeek().getValue()));
    }

    private static long nextQuietBoundary(JSONObject quiet, long now) {
        if (quiet == null || !quiet.optBoolean("enabled")) return 0;
        ZoneId zone = ZoneId.systemDefault(); LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        int start = minutes(quiet.optString("start", "22:00")), end = minutes(quiet.optString("end", "07:00"));
        long next = 0;
        for (int offset = -1; offset <= 8; offset++) {
            LocalDate date = today.plusDays(offset); if (!day(quiet, date.getDayOfWeek().getValue())) continue;
            long from = date.atTime(LocalTime.of(start / 60, start % 60)).atZone(zone).toInstant().toEpochMilli();
            LocalDate endDate = start > end ? date.plusDays(1) : date;
            long to = endDate.atTime(LocalTime.of(end / 60, end % 60)).atZone(zone).toInstant().toEpochMilli();
            if (from > now && (next == 0 || from < next)) next = from;
            if (to > now && (next == 0 || to < next)) next = to;
        }
        return next;
    }
    private static boolean day(JSONObject quiet, int day) {
        JSONArray days = quiet.optJSONArray("days"); if (days == null) return true;
        for (int i = 0; i < days.length(); i++) if (days.optInt(i) == day) return true;
        return false;
    }
    private static int minutes(String time) { return Integer.parseInt(time.substring(0, 2)) * 60 + Integer.parseInt(time.substring(3)); }
    private static String safe(String value) { return value == null ? "" : value; }
    private static String bounded(String value, int max) { String text = safe(value); return text.length() > max ? text.substring(0, max) : text; }
    private static long add(long a, long b) { return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b; }
    private static void overlay(JSONObject target, JSONObject source) {
        for (String key : new String[]{"pattern", "color", "colorMode", "brightness", "speed", "announce", "off",
                "respectQuiet", "respectDnd", "faceDownOnly", "quiet"})
            if (source.has(key)) put(target, key, source.opt(key));
    }
    private static void put(JSONObject object, String key, Object value) { try { object.put(key, value); } catch (Exception e) { throw new IllegalArgumentException(e); } }
}
