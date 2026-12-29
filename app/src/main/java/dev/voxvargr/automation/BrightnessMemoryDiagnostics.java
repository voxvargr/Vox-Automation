package dev.voxvargr.automation;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bounded, read-only explanations of a legacy persistence comparison failure.
 * This report is diagnostic evidence only; it never grants write capability.
 * Raw dump lines, configuration values, and other users' attribution are omitted.
 */
final class BrightnessMemoryDiagnostics {
    private static final int MAX_DUMP = 2 * 1024 * 1024;
    private static final int MAX_TARGET_LINES = 256;
    private static final Pattern DISPLAY_HEADER = Pattern.compile("(?m)^([ \\t]*)[0-9]+: ([^\\r\\n]+)\\r?$");
    private static final Pattern USER_HEADER = Pattern.compile("(?m)^([ \\t]*)User ([0-9]+):[ \\t]*\\r?$");

    private BrightnessMemoryDiagnostics() { }

    static JSONObject describe(String dump, String display, long serial, JSONObject expected,
                               String expectedPackage, String expectedKind,
                               JSONObject global, String globalPackage) {
        JSONObject report = new JSONObject();
        try {
            report.put("schemaVersion", 1).put("diagnosticOnly", true);
            if (dump == null || dump.length() > MAX_DUMP || display == null || display.isEmpty()
                    || display.length() > 256 || serial < 0 || serial > Integer.MAX_VALUE)
                return code(report, "INVALID_DIAGNOSTIC_INPUT");

            String store;
            try { store = BrightnessProvenance.legacyMemoryBlock(dump); }
            catch (IllegalArgumentException invalid) { return code(report, "STORE_DUMP_STRUCTURE_UNSUPPORTED"); }
            report.put("storeCharacters", store.length());
            Flag loaded = flag(store, "mLoaded"), dirty = flag(store, "mDirty");
            report.put("loadedFlagCount", loaded.count).put("dirtyFlagCount", dirty.count)
                    .put("loaded", loaded.count == 1 ? loaded.value : JSONObject.NULL)
                    .put("dirty", dirty.count == 1 ? dirty.value : JSONObject.NULL);
            if (loaded.count != 1 || dirty.count != 1) return code(report, "STORE_FLAGS_UNRECOGNIZED");
            if (!loaded.value) return code(report, "STORE_NOT_LOADED");

            Section states = section(store, "DisplayStates"), stable = section(store, "StableDeviceValues"),
                    globals = section(store, "GlobalBrightnessConfigurations");
            Matcher last = Pattern.compile("(?m)^[ \\t]*mBrightnessNitsForDefaultDisplay=.*$").matcher(store);
            int lastStart = last.find() ? last.start() : -1;
            boolean lastDuplicated = lastStart >= 0 && last.find();
            report.put("displayStatesSectionCount", states.count).put("stableValuesSectionCount", stable.count)
                    .put("globalConfigurationSectionCount", globals.count).put("nitsTerminatorPresent", lastStart >= 0);
            if (states.count != 1 || stable.count != 1 || globals.count != 1 || lastStart < 0 || lastDuplicated)
                return code(report, "STORE_SECTIONS_UNRECOGNIZED");
            if (!(states.start < stable.start && stable.start < globals.start && globals.start < lastStart))
                return code(report, "STORE_SECTION_ORDER_UNSUPPORTED");

            String displayStates = store.substring(states.end, stable.start);
            Target target = target(displayStates, DISPLAY_HEADER, display, false);
            report.put("displayHeaderCount", target.headers).put("targetDisplayHeaderCount", target.matches)
                    .put("targetDisplayHeaderIndent", target.indent);
            if (target.matches > 1) return code(report, "DISPLAY_ID_AMBIGUOUS");
            // A genuinely absent display state is valid only for an original default.
            if (target.matches == 0 && !"DEFAULT".equals(expectedKind)) return code(report, "DISPLAY_MISSING");

            String configurations = "";
            if (target.matches == 1) {
                Section per = section(target.body, "DisplayBrightnessConfigurations");
                report.put("targetConfigurationSectionCount", per.count).put("targetConfigurationSectionIndent", per.indent);
                if (per.count != 1) return code(report, "DISPLAY_CONFIGURATION_SECTION_UNRECOGNIZED");
                Matcher scalar = Pattern.compile("(?m)^[ \\t]*(?:ConnectionPreference|HdrPreference|Resolution|RefreshRate)=.*$")
                        .matcher(target.body);
                int end = scalar.find(per.end) ? scalar.start() : target.body.length();
                configurations = target.body.substring(per.end, end);
            }

            Target perUser = target(configurations, USER_HEADER, Long.toString(serial), true);
            Target globalUser = target(store.substring(globals.end, lastStart), USER_HEADER, Long.toString(serial), true);
            report.put("perDisplayUserHeaderCount", perUser.headers).put("targetPerDisplayUserCount", perUser.matches)
                    .put("globalUserHeaderCount", globalUser.headers).put("targetGlobalUserCount", globalUser.matches);
            if (perUser.matches > 1 || globalUser.matches > 1) return code(report, "USER_ID_AMBIGUOUS");
            if (globalUser.matches == 0 && global != null || globalUser.matches == 1 && global == null)
                return code(report, "GLOBAL_PRESENCE_DIFFERS");
            if (global != null) {
                Comparison compared = compare(globalUser.body, global, globalPackage);
                report.put("global", compared.document);
                if (!compared.configurationMatched) return code(report, "GLOBAL_CONFIGURATION_TEXT_DIFFERS");
                if (!compared.packageMatched) return code(report, "GLOBAL_OWNER_DIFFERS");
            }
            if ("DEFAULT".equals(expectedKind)) {
                if (perUser.matches != 0 || globalUser.matches != 0) return code(report, "UNEXPECTED_OVERRIDE");
                return code(report, "EXPECTED_EVIDENCE_PRESENT");
            }
            if ("GLOBAL_FALLBACK".equals(expectedKind)) {
                if (perUser.matches != 0) return code(report, "UNEXPECTED_PER_DISPLAY_OVERRIDE");
                return code(report, "EXPECTED_EVIDENCE_PRESENT");
            }
            if (!"PER_DISPLAY_OVERRIDE".equals(expectedKind)) return code(report, "UNKNOWN_EXPECTED_PROVENANCE");
            if (perUser.matches == 0) return code(report, "USER_MISSING");
            Comparison compared = compare(perUser.body, expected, expectedPackage);
            report.put("perDisplay", compared.document);
            if (!compared.configurationMatched) return code(report, compared.configurationCount == 0
                    ? "CONFIGURATION_TEXT_MISSING" : "CONFIGURATION_TEXT_DIFFERS");
            if (!compared.packageMatched) return code(report, "OWNER_DIFFERS");
            return code(report, "EXPECTED_EVIDENCE_PRESENT");
        } catch (Exception unavailable) {
            try { report.put("failureType", unavailable.getClass().getSimpleName()); }
            catch (Exception ignored) { }
            return code(report, "DIAGNOSTIC_COMPARISON_UNAVAILABLE");
        }
    }

    private static Comparison compare(String body, JSONObject expected, String expectedPackage) throws Exception {
        JSONObject document = new JSONObject();
        if (expected == null) throw new IllegalArgumentException("Expected configuration is unavailable");
        String expectedText = BrightnessConfigurationCodec.rebuild(expected).toString();
        document.put("expectedTextCharacters", expectedText.length()).put("expectedTextSha256", sha256(expectedText));
        String observed = null, owner = null;
        int configurations = 0, owners = 0, lines = 0, unknown = 0;
        for (String raw : body.split("\\r?\\n")) {
            if (++lines > MAX_TARGET_LINES) throw new IllegalArgumentException("Current-user diagnostic line limit");
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("BrightnessConfiguration")) {
                configurations++;
                if (configurations == 1) observed = line;
            } else if (line.startsWith("set by:")) {
                owners++;
                if (owners == 1) owner = line.length() > 7 && line.charAt(7) == ' ' ? line.substring(8) : line.substring(7);
            } else if (!line.startsWith("set at:")) unknown++;
        }
        boolean configurationMatched = configurations == 1 && expectedText.equals(observed);
        boolean packageMatched = owners <= 1 && java.util.Objects.equals(expectedPackage, owner);
        document.put("configurationLineCount", configurations).put("ownerLineCount", owners).put("unrecognizedLineCount", unknown)
                .put("configurationTextMatches", configurationMatched).put("packageAttributionMatches", packageMatched)
                .put("expectedPackagePresent", expectedPackage != null).put("observedPackagePresent", owner != null);
        if (observed != null) {
            document.put("observedTextCharacters", observed.length()).put("observedTextSha256", sha256(observed))
                    .put("standardConfigurationPrefix", observed.startsWith("BrightnessConfiguration{"))
                    .put("expectedTextIsObservedSuffix", observed.endsWith(expectedText))
                    .put("firstTextDifference", firstDifference(expectedText, observed));
        }
        if (expectedPackage != null) document.put("expectedOwnerSha256", sha256(expectedPackage));
        if (owner != null) document.put("observedOwnerSha256", sha256(owner));
        return new Comparison(document, configurations, configurationMatched && unknown == 0, packageMatched);
    }

    private static int firstDifference(String a, String b) {
        int length = Math.min(a.length(), b.length());
        for (int i = 0; i < length; i++) if (a.charAt(i) != b.charAt(i)) return i;
        return a.length() == b.length() ? -1 : length;
    }

    private static Target target(String text, Pattern pattern, String expected, boolean numeric) {
        Matcher matcher = pattern.matcher(text);
        ArrayList<Integer> starts = new ArrayList<>(), ends = new ArrayList<>();
        int selected = -1, matches = 0, indent = -1;
        while (matcher.find()) {
            if (starts.size() >= 1024) throw new IllegalArgumentException("Diagnostic header limit");
            starts.add(matcher.start()); ends.add(matcher.end());
            String identity = matcher.group(2);
            if (numeric) {
                try { identity = Long.toString(Long.parseLong(identity)); }
                catch (NumberFormatException ignored) { continue; }
            }
            if (identity.equals(expected)) {
                matches++; selected = starts.size() - 1; indent = matcher.group(1).length();
            }
        }
        String body = selected < 0 ? "" : text.substring(ends.get(selected),
                selected + 1 < starts.size() ? starts.get(selected + 1) : text.length());
        return new Target(starts.size(), matches, indent, body);
    }

    private static Section section(String text, String name) {
        Matcher matcher = Pattern.compile("(?m)^([ \\t]*)" + Pattern.quote(name) + ":[ \\t]*\\r?$").matcher(text);
        int count = 0, start = -1, end = -1, indent = -1;
        while (matcher.find()) { count++; start = matcher.start(); end = matcher.end(); indent = matcher.group(1).length(); }
        return new Section(count, start, end, indent);
    }

    private static Flag flag(String text, String name) {
        Matcher matcher = Pattern.compile("(?m)^[ \\t]*" + Pattern.quote(name) + "=(true|false)[ \\t]*\\r?$").matcher(text);
        int count = 0; boolean value = false;
        while (matcher.find()) { count++; value = matcher.group(1).equals("true"); }
        return new Flag(count, value);
    }

    private static JSONObject code(JSONObject report, String code) {
        try { report.put("code", code); } catch (Exception ignored) { }
        return report;
    }

    private static String sha256(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte b : bytes) { hex.append(Character.forDigit((b >>> 4) & 15, 16)); hex.append(Character.forDigit(b & 15, 16)); }
        return hex.toString();
    }

    private static final class Flag {
        final int count; final boolean value;
        Flag(int count, boolean value) { this.count = count; this.value = value; }
    }
    private static final class Section {
        final int count, start, end, indent;
        Section(int count, int start, int end, int indent) { this.count = count; this.start = start; this.end = end; this.indent = indent; }
    }
    private static final class Target {
        final int headers, matches, indent; final String body;
        Target(int headers, int matches, int indent, String body) { this.headers = headers; this.matches = matches; this.indent = indent; this.body = body; }
    }
    private static final class Comparison {
        final JSONObject document; final int configurationCount; final boolean configurationMatched, packageMatched;
        Comparison(JSONObject document, int configurationCount, boolean configurationMatched, boolean packageMatched) {
            this.document = document; this.configurationCount = configurationCount;
            this.configurationMatched = configurationMatched; this.packageMatched = packageMatched;
        }
    }
}
