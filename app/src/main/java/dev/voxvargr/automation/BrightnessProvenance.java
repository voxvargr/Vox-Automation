package dev.voxvargr.automation;

import android.util.Xml;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;

/** Read-only relevant-entry inspection. Never opens the system store for writing. */
final class BrightnessProvenance {
    static final int MAX_STORE = 2 * 1024 * 1024;
    private static final java.util.Set<String> STORE_SECTIONS = new java.util.HashSet<>(java.util.Arrays.asList(
            "remembered-wifi-displays", "display-states", "stable-device-values",
            "brightness-configurations", "brightness-nits-for-default-display"));
    private static final java.util.Set<String> DISPLAY_SETTINGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "color-mode", "brightness-value", "brightness-configurations", "resolution-width",
            "resolution-height", "refresh-rate", "display-mode", "connection-preference", "hdr-preference"));
    private static final java.util.Set<String> DISPLAY_SCALARS = new java.util.HashSet<>(java.util.Arrays.asList(
            "color-mode", "brightness-value", "resolution-width", "resolution-height", "refresh-rate",
            "connection-preference", "hdr-preference"));
    final String kind;
    final JSONObject configuration;
    final String packageName;
    final String token;
    final boolean hasGlobal;
    final JSONObject globalConfiguration;
    final String globalPackage;

    BrightnessProvenance(String kind, JSONObject config, String packageName, JSONObject globalConfiguration, String globalPackage) throws Exception {
        this.kind = kind; this.configuration = config; this.packageName = packageName;
        this.globalConfiguration = globalConfiguration; this.globalPackage = globalPackage;
        this.hasGlobal = globalConfiguration != null;
        token = BrightnessConfigurationCodec.fingerprint(new JSONObject().put("kind", kind)
                .put("configuration", config == null ? JSONObject.NULL : config)
                .put("package", packageName == null ? JSONObject.NULL : packageName)
                .put("globalConfiguration", globalConfiguration == null ? JSONObject.NULL : globalConfiguration)
                .put("globalPackage", globalPackage == null ? JSONObject.NULL : globalPackage));
    }

    static BrightnessProvenance read(String display, long serial, JSONObject effective) throws Exception {
        // AtomicFile backup means an interrupted write may need framework recovery. Do not guess.
        File file = new File("/data/system/display-manager-state.xml");
        if (new File(file + ".bak").exists()) throw new IllegalStateException("Display store recovery pending");
        if (!file.isFile() || file.length() < 1 || file.length() > MAX_STORE)
            throw new IllegalStateException("Display store unavailable or exceeds limit");
        byte[] bytes;
        try (InputStream in = new FileInputStream(file)) {
            bytes = readBounded(in, MAX_STORE);
        }
        return parse(bytes, display, serial, effective);
    }

    static BrightnessProvenance readV2(String display, long serial, JSONObject effective, String dump) throws Exception {
        File file = new File("/data/system/display-manager-state-v2.xml");
        if (new File(file + ".bak").exists() || !file.isFile() || file.length() < 1 || file.length() > MAX_STORE)
            throw new IllegalStateException("Version-2 display store is unavailable or recovering");
        byte[] bytes;
        try (InputStream in = new FileInputStream(file)) { bytes = readBounded(in, MAX_STORE); }
        BrightnessProvenanceV2.Result parsed = BrightnessProvenanceV2.parse(bytes, display, serial, effective);
        if (!BrightnessProvenanceV2.memoryMatches(dump, display, serial, parsed))
            throw new IllegalStateException("Version-2 brightness persistence has not settled against the native service");
        return new BrightnessProvenance(parsed.kind, parsed.configuration, parsed.packageName,
                parsed.globalConfiguration, parsed.globalPackage);
    }

    static BrightnessProvenance parse(byte[] bytes, String display, long serial, JSONObject effective) throws Exception {
        checkSchema(bytes, display);
        Method resolve = Xml.class.getMethod("resolvePullParser", InputStream.class);
        XmlPullParser parser = (XmlPullParser) resolve.invoke(null, new ByteArrayInputStream(bytes));
        ArrayList<String> stack = new ArrayList<>();
        String currentDisplay = null;
        JSONObject perDisplay = null, global = null;
        String perPackage = null, globalPackage = null;
        int events = 0;
        boolean rootSeen = false;
        java.util.Set<String> displayIds = new java.util.HashSet<>();
        boolean perContainerSeen = false, globalContainerSeen = false;
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (++events > 100000) throw new IllegalArgumentException("Display store event limit");
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                stack.add(name);
                if (stack.size() > 24) throw schemaFailure("Display store nesting limit", stack);
                if (stack.size() == 1) {
                    if (!name.equals("display-manager-state")) throw schemaFailure("Unknown display store schema", stack);
                    rootSeen = true;
                }
                if (stack.size() == 2 && !STORE_SECTIONS.contains(name))
                    throw schemaFailure("Unsupported display store section", stack);
                if (stack.size() == 2 && name.equals("brightness-configurations")) {
                    if (globalContainerSeen) throw schemaFailure("Duplicate global brightness container", stack);
                    globalContainerSeen = true;
                }
                if (stack.size() == 3 && stack.get(1).equals("display-states")) {
                    if (!name.equals("display")) throw schemaFailure("Unsupported display identity structure", stack);
                    currentDisplay = parser.getAttributeValue(null, "unique-id");
                    if (currentDisplay == null || currentDisplay.isEmpty() || currentDisplay.length() > 256
                            || !displayIds.add(currentDisplay))
                        throw schemaFailure("Missing or duplicate display identity", stack);
                }
                if (stack.size() == 3 && stack.get(1).equals("brightness-configurations") && !name.equals("brightness-configuration"))
                    throw schemaFailure("Unsupported global brightness store schema", stack);
                // Known independent scalars in AOSP's QPR2 and Android 17 legacy
                // store. HDR/connection preferences are read only, never curve owners.
                if (display.equals(currentDisplay) && stack.size() == 4 && !DISPLAY_SETTINGS.contains(name))
                    throw schemaFailure("Unsupported internal display store schema", stack);
                if (display.equals(currentDisplay) && stack.size() == 4 && name.equals("brightness-configurations")) {
                    if (perContainerSeen) throw schemaFailure("Duplicate per-display brightness container", stack);
                    perContainerSeen = true;
                }
                if (display.equals(currentDisplay) && stack.size() == 4
                        && DISPLAY_SCALARS.contains(name)) {
                    try {
                        // These native scalar settings cannot contain a nested curve/owner.
                        String value = parser.nextText();
                        if (name.equals("brightness-value") || name.equals("refresh-rate")) Float.parseFloat(value);
                        else Integer.parseInt(value);
                    } catch (Exception invalidScalar) {
                        throw schemaFailure("Unsupported scalar display setting", stack);
                    }
                    stack.remove(stack.size() - 1); // nextText consumed this scalar's END_TAG.
                    continue;
                }
                if (display.equals(currentDisplay) && stack.size() == 5 && stack.get(3).equals("brightness-configurations") && !name.equals("brightness-configuration"))
                    throw schemaFailure("Unsupported per-display brightness store schema", stack);
                boolean relevantPer = display.equals(currentDisplay) && path(stack, "display-manager-state", "display-states", "display", "brightness-configurations", "brightness-configuration");
                boolean relevantGlobal = path(stack, "display-manager-state", "brightness-configurations", "brightness-configuration");
                long storedSerial = -1;
                if (relevantPer || relevantGlobal) {
                    String value = parser.getAttributeValue(null, "user-serial");
                    try {
                        if (value == null || value.length() > 10 || !value.matches("[0-9]+")) throw new NumberFormatException();
                        storedSerial = Long.parseLong(value);
                        if (storedSerial > Integer.MAX_VALUE) throw new NumberFormatException();
                    } catch (NumberFormatException malformed) {
                        throw schemaFailure("Invalid brightness user identity", stack);
                    }
                }
                if ((relevantPer || relevantGlobal) && storedSerial == serial) {
                    String pkg = parser.getAttributeValue(null, "package-name");
                    Class<?> c = Class.forName("android.hardware.display.BrightnessConfiguration");
                    Class<?> typed = Class.forName("com.android.modules.utils.TypedXmlPullParser");
                    int configurationDepth = parser.getDepth();
                    Object config = c.getMethod("loadFromXml", typed).invoke(null, parser);
                    if (parser.getEventType() != XmlPullParser.END_TAG
                            || !"brightness-configuration".equals(parser.getName())
                            || parser.getDepth() != configurationDepth)
                        throw schemaFailure("Native brightness XML reader ended at an unsupported boundary", stack);
                    JSONObject captured = BrightnessConfigurationCodec.capture(config);
                    if (relevantPer) {
                        if (perDisplay != null) throw new IllegalArgumentException("Duplicate stored per-display configuration");
                        perDisplay = captured; perPackage = pkg;
                    } else {
                        if (global != null) throw new IllegalArgumentException("Duplicate stored global configuration");
                        global = captured; globalPackage = pkg;
                    }
                    // Native loader consumes through this element's END_TAG.
                    stack.remove(stack.size() - 1);
                }
            } else if (event == XmlPullParser.END_TAG) {
                if (stack.isEmpty() || !stack.get(stack.size() - 1).equals(parser.getName())) throw new IllegalArgumentException("Malformed display store nesting");
                if (path(stack, "display-manager-state", "display-states", "display")) currentDisplay = null;
                stack.remove(stack.size() - 1);
            }
        }
        if (!rootSeen || !stack.isEmpty()) throw new IllegalArgumentException("Incomplete display store");
        JSONObject selected = perDisplay != null ? perDisplay : global;
        if (selected != null && !BrightnessConfigurationCodec.fingerprint(selected).equals(BrightnessConfigurationCodec.fingerprint(effective)))
            throw new IllegalStateException("Stored and effective configuration disagree; storage may still be pending");
        return new BrightnessProvenance(perDisplay != null ? "PER_DISPLAY_OVERRIDE" : global != null ? "GLOBAL_FALLBACK" : "DEFAULT",
                selected, perDisplay != null ? perPackage : globalPackage, global, globalPackage);
    }

    private static boolean path(ArrayList<String> stack, String... parts) {
        if (stack.size() != parts.length) return false;
        for (int i = 0; i < parts.length; i++) if (!stack.get(i).equals(parts[i])) return false;
        return true;
    }

    private static void checkSchema(byte[] bytes, String display) throws Exception {
        // Scan names only before interpreting ownership. Report all unsupported sibling
        // paths together (bounded), while still refusing the operation as a whole.
        XmlPullParser parser = (XmlPullParser) Xml.class.getMethod("resolvePullParser", InputStream.class)
                .invoke(null, new ByteArrayInputStream(bytes));
        ArrayList<String> stack = new ArrayList<>();
        java.util.Set<String> issues = new java.util.LinkedHashSet<>();
        String currentDisplay = null;
        int events = 0;
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (++events > 100000) throw new IllegalArgumentException("Display store event limit");
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                stack.add(name);
                if (stack.size() > 24) throw schemaFailure("Display store nesting limit", stack);
                if (path(stack, "display-manager-state", "display-states", "display"))
                    currentDisplay = parser.getAttributeValue(null, "unique-id");
                boolean unknown = stack.size() == 2 && !STORE_SECTIONS.contains(name)
                        || display.equals(currentDisplay) && stack.size() == 4 && !DISPLAY_SETTINGS.contains(name)
                        || stack.size() == 3 && stack.get(1).equals("brightness-configurations") && !name.equals("brightness-configuration")
                        || display.equals(currentDisplay) && stack.size() == 5 && stack.get(3).equals("brightness-configurations") && !name.equals("brightness-configuration");
                if (unknown && issues.size() < 8) issues.add(schemaPath(stack));
            } else if (event == XmlPullParser.END_TAG) {
                if (path(stack, "display-manager-state", "display-states", "display")) currentDisplay = null;
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            }
        }
        if (!issues.isEmpty()) throw new StoreSchemaException(issues);
    }

    static final class StoreSchemaException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        final org.json.JSONArray paths;
        StoreSchemaException(java.util.Set<String> issues) {
            super("Unsupported display store schema at " + issues);
            paths = new org.json.JSONArray(issues);
        }
    }

    private static IllegalArgumentException schemaFailure(String message, ArrayList<String> stack) {
        return new IllegalArgumentException(message + " at " + schemaPath(stack));
    }

    private static String schemaPath(ArrayList<String> stack) {
        // Only bounded tag names are reported, never attributes, text, or other users' data.
        StringBuilder path = new StringBuilder();
        for (String tag : stack) {
            path.append('/');
            int count = Math.min(tag.length(), 64);
            for (int i = 0; i < count; i++) {
                char c = tag.charAt(i);
                path.append(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                        || c >= '0' && c <= '9' || c == '-' || c == '_' || c == ':' || c == '.' ? c : '?');
            }
            if (path.length() > 320) { path.setLength(320); path.append("..."); break; }
        }
        return path.toString();
    }

    static byte[] readBounded(InputStream in, int max) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096]; int count;
        while ((count = in.read(buffer)) != -1) { if (out.size() + count > max) throw new IllegalArgumentException("Input exceeds limit"); out.write(buffer, 0, count); }
        return out.toByteArray();
    }

    /** Corroborate the asynchronous XML state with the same service's in-memory store dump. */
    boolean matchesMemory(String dump, String display, long serial) throws Exception {
        String store = legacyMemoryBlock(dump);
        if (!memoryFlag(store, "mLoaded")) return false;
        // mDirty covers unrelated scalars and is cleared before asynchronous disk I/O.
        // It cannot establish curve ownership or durability. Require its known shape,
        // then compare the actual XML/Binder/memory configuration and owner below.
        memoryFlag(store, "mDirty");
        int states = store.indexOf("  DisplayStates:");
        int stable = store.indexOf("  StableDeviceValues:");
        int globals = store.indexOf("  GlobalBrightnessConfigurations:");
        int last = store.indexOf("  mBrightnessNitsForDefaultDisplay=");
        if (!(states >= 0 && stable > states && globals > stable && last > globals)) return false;
        String displayBody = store.substring(states, stable);
        java.util.regex.Pattern headers = java.util.regex.Pattern.compile("(?m)^    [0-9]+: (.+)\\r?$", java.util.regex.Pattern.MULTILINE);
        java.util.regex.Matcher matcher = headers.matcher(displayBody);
        String selected = "";
        int targetStart = -1;
        while (matcher.find()) {
            if (targetStart >= 0) { selected = displayBody.substring(targetStart, matcher.start()); break; }
            if (matcher.group(1).equals(display)) targetStart = matcher.end();
        }
        if (targetStart >= 0 && selected.isEmpty()) selected = displayBody.substring(targetStart);
        String perUser = userBlock(displayConfigurations(selected), serial);
        String globalUser = userBlock(store.substring(globals + "  GlobalBrightnessConfigurations:".length(), last), serial);
        if (hasGlobal != (globalUser != null)) return false;
        if (globalUser != null && !userMatches(globalUser, globalConfiguration, globalPackage)) return false;
        if (kind.equals("DEFAULT")) return perUser == null && globalUser == null;
        String relevant = kind.equals("PER_DISPLAY_OVERRIDE") ? perUser : globalUser;
        if (relevant == null || (kind.equals("GLOBAL_FALLBACK") && perUser != null)) return false;
        return userMatches(relevant, configuration, packageName);
    }

    static String legacyMemoryBlock(String dump) {
        java.util.regex.Matcher headers = java.util.regex.Pattern.compile(
                "(?m)^[ \\t]*(LegacyPersistentDataStore|PersistentDataStore):[ \\t]*\\r?$").matcher(dump);
        int legacy = -1, original = -1;
        while (headers.find()) {
            if (headers.group(1).equals("LegacyPersistentDataStore")) {
                if (legacy >= 0) throw new IllegalArgumentException("Ambiguous legacy display persistence dump");
                legacy = headers.start();
            } else {
                if (original >= 0) throw new IllegalArgumentException("Ambiguous display persistence dump");
                original = headers.start();
            }
        }
        if (legacy >= 0 && original > legacy) throw new IllegalArgumentException("Unsupported display persistence dump ordering");
        int start = legacy >= 0 ? legacy : original;
        if (start < 0) throw new IllegalArgumentException("Display persistence dump is unavailable");
        java.util.regex.Matcher end = java.util.regex.Pattern.compile(
                "(?m)^[ \\t]*Display Window Policy Controllers:.*$").matcher(dump);
        if (!end.find(start)) throw new IllegalArgumentException("Unbounded display persistence dump");
        return dump.substring(start, end.start());
    }

    static boolean hasActiveV2(String dump) {
        legacyMemoryBlock(dump); // Validate unique headers and their recognized ordering.
        return java.util.regex.Pattern.compile("(?m)^[ \\t]*LegacyPersistentDataStore:[ \\t]*\\r?$").matcher(dump).find()
                && java.util.regex.Pattern.compile("(?m)^[ \\t]*PersistentDataStore:[ \\t]*\\r?$").matcher(dump).find();
    }

    static boolean memoryDirty(String dump) {
        return memoryFlag(legacyMemoryBlock(dump), "mDirty");
    }

    private static boolean memoryFlag(String store, String name) {
        java.util.regex.Matcher flag = java.util.regex.Pattern.compile("(?m)^[ \\t]*"
                + java.util.regex.Pattern.quote(name) + "=(true|false)[ \\t]*\\r?$").matcher(store);
        if (!flag.find()) throw new IllegalArgumentException("Missing display persistence state flag");
        boolean value = flag.group(1).equals("true");
        if (flag.find()) throw new IllegalArgumentException("Ambiguous display persistence state flag");
        return value;
    }

    private static boolean userMatches(String relevant, JSONObject configuration, String packageName) throws Exception {
        String expectedText = BrightnessConfigurationCodec.rebuild(configuration).toString();
        boolean configFound = false;
        for (String line : relevant.split("\\r?\\n")) if (line.trim().equals(expectedText)) configFound = true;
        String setBy = null;
        for (String line : relevant.split("\\r?\\n")) if (line.trim().startsWith("set by: ")) setBy = line.trim().substring(8);
        return configFound && java.util.Objects.equals(packageName, setBy);
    }

    private static String displayConfigurations(String display) {
        if (display.isEmpty()) return ""; // This physical display has no stored state.
        java.util.regex.Matcher section = java.util.regex.Pattern.compile(
                "(?m)^[ \\t]*DisplayBrightnessConfigurations:[ \\t]*\\r?$").matcher(display);
        if (!section.find()) throw new IllegalArgumentException("Unverified per-display brightness dump structure");
        int start = section.end();
        if (section.find()) throw new IllegalArgumentException("Duplicate per-display brightness dump section");
        java.util.regex.Matcher scalar = java.util.regex.Pattern.compile(
                "(?m)^[ \\t]*(?:ConnectionPreference|HdrPreference|Resolution|RefreshRate)=.*$").matcher(display);
        return display.substring(start, scalar.find(start) ? scalar.start() : display.length());
    }

    private static String userBlock(String text, long serial) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        boolean inUser = false;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.matches("User [0-9]+:")) {
                String identity = line.substring(5, line.length() - 1);
                try { identity = Integer.toString(Integer.parseInt(identity)); }
                catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid brightness dump user identity"); }
                if (!seen.add(identity)) throw new IllegalArgumentException("Duplicate brightness dump user identity");
                inUser = true;
            } else if (!(inUser && (line.startsWith("set by: ") || line.startsWith("set at: ")
                    || line.startsWith("BrightnessConfiguration{")))) {
                throw new IllegalArgumentException("Unsupported brightness ownership dump structure");
            }
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(?m)^\\s*User ([0-9]+):\\s*$").matcher(text);
        int start = -1;
        while (matcher.find()) {
            if (start >= 0) return text.substring(start, matcher.start());
            if (Long.toString(serial).equals(matcher.group(1))) start = matcher.end();
        }
        return start < 0 ? null : text.substring(start);
    }
}
