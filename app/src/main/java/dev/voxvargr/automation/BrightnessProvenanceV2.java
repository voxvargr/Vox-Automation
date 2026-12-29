package dev.voxvargr.automation;

import android.util.Xml;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only projection of Android 17's version-2 display persistence format. */
final class BrightnessProvenanceV2 {
    private BrightnessProvenanceV2() { }

    static final class Result {
        final String kind, packageName, globalPackage;
        final JSONObject configuration, globalConfiguration;
        Result(JSONObject per, String perPackage, JSONObject global, String globalPackage) {
            kind = per != null ? "PER_DISPLAY_OVERRIDE" : global != null ? "GLOBAL_FALLBACK" : "DEFAULT";
            configuration = per != null ? per : global;
            packageName = per != null ? perPackage : globalPackage;
            globalConfiguration = global;
            this.globalPackage = globalPackage;
        }
    }

    static Result parse(byte[] bytes, String display, long serial, JSONObject effective) throws Exception {
        if (bytes == null || bytes.length == 0 || bytes.length > BrightnessProvenance.MAX_STORE
                || display == null || display.isEmpty() || display.length() > 256 || serial < 0 || serial > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid version-2 display snapshot identity or size");
        XmlPullParser parser = (XmlPullParser) Xml.class.getMethod("resolvePullParser", InputStream.class)
                .invoke(null, new ByteArrayInputStream(bytes));
        Reader reader = new Reader(parser, display, serial);
        while (parser.getEventType() != XmlPullParser.START_TAG && parser.getEventType() != XmlPullParser.END_DOCUMENT) reader.next();
        if (!"display-manager-state".equals(parser.getName())) throw reader.failure("Unknown version-2 display root");
        String version = parser.getAttributeValue(null, "version");
        // The reviewed Android 17 serializer omits the documented version attribute.
        if (version != null && !version.equals("2")) throw reader.failure("Unsupported display-store version");
        Set<String> keys = new HashSet<>();
        int depth = parser.getDepth();
        while (reader.child(depth)) {
            String key = reader.key(keys);
            if (key.equals("user-states")) reader.users();
            else if (key.equals("remembered-wifi-displays") || key.equals("stable-device-values")) reader.skip();
            else if (key.equals("brightness-nits-for-default-display")) reader.scalar(true);
            else throw reader.failure("Unsupported version-2 root property");
        }
        while (parser.getEventType() != XmlPullParser.END_DOCUMENT) {
            if (reader.next() == XmlPullParser.START_TAG) throw reader.failure("Additional display-store root");
        }
        Result result = new Result(reader.per, reader.perPackage, reader.global, reader.globalPackage);
        if (result.configuration != null && (effective == null || !BrightnessConfigurationCodec.fingerprint(result.configuration)
                .equals(BrightnessConfigurationCodec.fingerprint(effective))))
            throw new IllegalStateException("Version-2 stored and effective brightness configurations disagree");
        return result;
    }

    private static final class Reader {
        final XmlPullParser parser;
        final String display;
        final long serial;
        int events;
        JSONObject per, global;
        String perPackage, globalPackage;
        Reader(XmlPullParser parser, String display, long serial) { this.parser = parser; this.display = display; this.serial = serial; }
        int next() throws Exception {
            if (++events > 100000) throw failure("Version-2 display event limit");
            int event = parser.next();
            if (parser.getDepth() > 24) throw failure("Version-2 display nesting limit");
            return event;
        }
        boolean child(int parentDepth) throws Exception {
            for (int event = next(); event != XmlPullParser.END_DOCUMENT; event = next()) {
                if (event == XmlPullParser.END_TAG && parser.getDepth() == parentDepth) return false;
                if (event == XmlPullParser.START_TAG) {
                    if (parser.getDepth() != parentDepth + 1) throw failure("Unexpected version-2 nesting");
                    return true;
                }
            }
            throw failure("Incomplete version-2 display store");
        }
        String key(Set<String> seen) {
            String name = parser.getName();
            if (!seen.add(name)) throw failure("Duplicate version-2 property");
            return name;
        }
        long userSerial() {
            String raw = parser.getAttributeValue(null, "user-serial");
            try {
                if (raw == null || raw.length() > 10 || !raw.matches("[0-9]+")) throw new NumberFormatException();
                long value = Long.parseLong(raw);
                if (value > Integer.MAX_VALUE) throw new NumberFormatException();
                return value;
            } catch (NumberFormatException bad) { throw failure("Invalid version-2 user identity"); }
        }
        void users() throws Exception {
            int depth = parser.getDepth();
            Set<Long> seen = new HashSet<>();
            while (child(depth)) {
                if (!parser.getName().equals("user")) throw failure("Unsupported version-2 user structure");
                long user = userSerial();
                if (!seen.add(user)) throw failure("Duplicate version-2 user identity");
                if (user == serial) user(); else skip();
            }
        }
        void user() throws Exception {
            int depth = parser.getDepth();
            Set<String> keys = new HashSet<>();
            while (child(depth)) {
                String key = key(keys);
                if (key.equals("display-states")) displays();
                else if (key.equals("brightness-configuration")) {
                    globalPackage = attribution();
                    global = configuration();
                } else throw failure("Unsupported version-2 user property");
            }
        }
        void displays() throws Exception {
            int depth = parser.getDepth();
            Set<String> ids = new HashSet<>();
            while (child(depth)) {
                if (!parser.getName().equals("display")) throw failure("Unsupported version-2 display structure");
                String id = parser.getAttributeValue(null, "unique-id");
                if (id == null || id.isEmpty() || id.length() > 256 || !ids.add(id)) throw failure("Invalid or duplicate version-2 display identity");
                if (id.equals(display)) display(); else skip();
            }
        }
        void display() throws Exception {
            int depth = parser.getDepth();
            Set<String> keys = new HashSet<>();
            while (child(depth)) {
                String key = key(keys);
                if (key.equals("brightness-configuration")) {
                    perPackage = attribution();
                    per = configuration();
                } else if (key.equals("color-mode") || key.equals("connection-preference") || key.equals("hdr-preference")) scalar(false);
                else if (key.equals("brightness")) scalar(true);
                else if (key.equals("display-mode")) mode();
                else throw failure("Unsupported version-2 display property");
            }
        }
        void mode() throws Exception {
            int depth = parser.getDepth();
            Set<String> keys = new HashSet<>();
            while (child(depth)) {
                String key = key(keys);
                if (key.equals("resolution-width") || key.equals("resolution-height")) scalar(false);
                else if (key.equals("refresh-rate")) scalar(true);
                else throw failure("Unsupported version-2 display mode property");
            }
        }
        void scalar(boolean decimal) throws Exception {
            try {
                String value = parser.nextText();
                if (decimal) Float.parseFloat(value); else Integer.parseInt(value);
            } catch (Exception bad) { throw failure("Invalid version-2 scalar property"); }
        }
        void skip() throws Exception {
            int depth = parser.getDepth();
            while (next() != XmlPullParser.END_DOCUMENT) if (parser.getEventType() == XmlPullParser.END_TAG && parser.getDepth() == depth) return;
            throw failure("Incomplete version-2 property");
        }
        String attribution() {
            String value = parser.getAttributeValue(null, "package-name");
            if (value != null && (value.length() > 512 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)) throw failure("Invalid version-2 attribution");
            return value;
        }
        JSONObject configuration() throws Exception {
            int depth = parser.getDepth();
            Class<?> nativeType = Class.forName("android.hardware.display.BrightnessConfiguration");
            Class<?> typed = Class.forName("com.android.modules.utils.TypedXmlPullParser");
            Object nativeConfig = nativeType.getMethod("loadFromXml", typed).invoke(null, parser);
            if (nativeConfig == null || parser.getEventType() != XmlPullParser.END_TAG || parser.getDepth() != depth
                    || !parser.getName().equals("brightness-configuration")) throw failure("Unsupported version-2 native configuration boundary");
            return BrightnessConfigurationCodec.capture(nativeConfig);
        }
        IllegalArgumentException failure(String message) {
            String tag = parser.getName();
            if (tag == null) tag = "document";
            tag = tag.substring(0, Math.min(tag.length(), 64)).replaceAll("[^A-Za-z0-9_.:-]", "?");
            return new IllegalArgumentException(message + " at " + tag);
        }
    }

    /** Corroborates only the separately anchored, authoritative version-2 memory block. */
    static boolean memoryMatches(String dump, String display, long serial, Result expected) throws Exception {
        if (dump == null || dump.length() > 2 * 1024 * 1024) return false;
        Matcher header = Pattern.compile("(?m)^PersistentDataStore:\\r?$").matcher(dump);
        if (!header.find()) return false;
        int start = header.end();
        if (header.find()) return false;
        Matcher legacy = Pattern.compile("(?m)^LegacyPersistentDataStore:\\r?$").matcher(dump);
        if (!legacy.find(start)) return false;
        String block = dump.substring(start, legacy.start());
        boolean loaded = false, clean = false, sawLoaded = false, sawDirty = false;
        boolean globalFound = false, perFound = false, wifi = false;
        Long currentUser = null;
        String currentDisplay = null;
        Set<Long> users = new HashSet<>();
        Set<String> displays = new HashSet<>(), userKeys = new HashSet<>(), displayKeys = new HashSet<>(), rootKeys = new HashSet<>();
        for (String line : block.split("\\r?\\n")) {
            if (line.trim().isEmpty() || line.equals("--------------------")) continue;
            if (line.startsWith("  ") && !line.startsWith("   ")) {
                String value = line.substring(2);
                currentDisplay = null;
                wifi = false;
                if (value.startsWith("UserState serial=")) {
                    Matcher user = Pattern.compile("UserState serial=([0-9]+):").matcher(value);
                    if (!user.matches()) return false;
                    try { currentUser = Long.parseLong(user.group(1)); } catch (NumberFormatException invalid) { return false; }
                    if (currentUser > Integer.MAX_VALUE || !users.add(currentUser)) return false;
                    displays.clear(); userKeys.clear();
                } else {
                    currentUser = null;
                    if (value.startsWith("mLoaded=")) {
                        if (sawLoaded) return false;
                        sawLoaded = true; loaded = value.equals("mLoaded=true");
                    } else if (value.startsWith("mDirty=")) {
                        if (sawDirty) return false;
                        sawDirty = true; clean = value.equals("mDirty=false");
                    } else if (value.startsWith("brightness-nits-for-default-display=")) {
                        if (!rootKeys.add("nits")) return false;
                        try { Float.parseFloat(value.substring("brightness-nits-for-default-display=".length())); } catch (NumberFormatException invalid) { return false; }
                    } else if (value.matches("StableDeviceValues\\{mWidth=-?[0-9]+, mHeight=-?[0-9]+\\}")) {
                        if (!rootKeys.add("stable")) return false;
                    } else if (value.equals("remembered-wifi-displays:")) {
                        if (!rootKeys.add("wifi")) return false;
                        wifi = true;
                    } else return false;
                }
            } else if (line.startsWith("    ") && !line.startsWith("     ")) {
                String value = line.substring(4);
                if (wifi) continue;
                if (currentUser == null) return false;
                if (value.startsWith("DisplayState uniqueId=")) {
                    if (!value.endsWith(":")) return false;
                    currentDisplay = value.substring("DisplayState uniqueId=".length(), value.length() - 1);
                    if (currentDisplay.isEmpty() || currentDisplay.length() > 256 || !displays.add(currentDisplay)) return false;
                    displayKeys.clear();
                } else if (value.startsWith("BrightnessConfiguration{")) {
                    currentDisplay = null;
                    if (!userKeys.add("brightness")) return false;
                    if (currentUser == serial) {
                        if (!configMatches(value, expected.globalConfiguration, expected.globalPackage)) return false;
                        globalFound = true;
                    }
                } else return false;
            } else if (line.startsWith("      ") && !line.startsWith("       ")) {
                if (currentUser == null || currentDisplay == null) return false;
                String value = line.substring(6), key;
                if (value.startsWith("BrightnessConfiguration{")) {
                    key = "brightness-configuration";
                    if (currentUser == serial && currentDisplay.equals(display)) {
                        JSONObject per = expected.kind.equals("PER_DISPLAY_OVERRIDE") ? expected.configuration : null;
                        if (!configMatches(value, per, expected.packageName)) return false;
                        perFound = true;
                    }
                } else if (value.matches("(?:color-mode|connection-preference|hdr-preference)=-?[0-9]+")) key = value.substring(0, value.indexOf('='));
                else if (value.startsWith("brightness=")) {
                    key = "brightness";
                    try { Float.parseFloat(value.substring(11)); } catch (NumberFormatException invalid) { return false; }
                } else if (value.matches("DisplayMode\\{mWidth=-?[0-9]+, mHeight=-?[0-9]+, mRefreshRate=[^{}\\r\\n]+\\}")) {
                    key = "display-mode";
                    try { Float.parseFloat(value.substring(value.indexOf("mRefreshRate=") + 13, value.length() - 1)); }
                    catch (NumberFormatException invalid) { return false; }
                }
                else return false;
                if (!displayKeys.add(key)) return false;
            } else return false;
        }
        return loaded && clean && sawLoaded && sawDirty && globalFound == (expected.globalConfiguration != null)
                && perFound == expected.kind.equals("PER_DISPLAY_OVERRIDE");
    }

    private static boolean configMatches(String text, JSONObject config, String packageName) throws Exception {
        if (config == null) return false;
        String prefix = "BrightnessConfiguration{mConfiguration=" + BrightnessConfigurationCodec.rebuild(config) + ", mTimestamp=";
        String suffix = ", mPackageName='" + packageName + "'}";
        if (!text.startsWith(prefix) || !text.endsWith(suffix)) return false;
        String timestamp = text.substring(prefix.length(), text.length() - suffix.length());
        return timestamp.matches("[A-Za-z0-9 .:_+\\-]{1,64}");
    }
}
