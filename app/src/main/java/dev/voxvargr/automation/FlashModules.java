package dev.voxvargr.automation;

import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/**
 * Exact-version package matching; ZIP metadata is evidence of a match, not publisher authenticity.
 */
final class FlashModules {
    private FlashModules() {}

    static JSONObject properties(byte[] bytes) throws Exception {
        if (bytes.length > 65536) throw new IOException("module.prop too large");
        Properties props = new Properties();
        props.load(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
        String id = FlashPolicy.moduleId(props.getProperty("id", ""));
        String version = props.getProperty("version", ""),
                code = props.getProperty("versionCode", "");
        if (version.isEmpty() || version.length() > 256 || !code.matches("[0-9]{1,18}"))
            throw new IOException("Missing module version");
        return new JSONObject()
                .put("id", id)
                .put("name", props.getProperty("name", id))
                .put("version", version)
                .put("versionCode", code)
                .put("updateJson", props.getProperty("updateJson", ""));
    }

    static JSONObject inspect(File file) throws Exception {
        if (file.length() > 2L * 1024 * 1024 * 1024) throw new IOException("Module ZIP too large");
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            Set<String> seen = new HashSet<>();
            while (entries.hasMoreElements()) {
                ZipEntry item = entries.nextElement();
                String name = item.getName();
                if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                FlashArchive.path(name);
                if (!seen.add(name) || ++count > 50000)
                    throw new IOException("Ambiguous module ZIP");
            }
            ZipEntry prop = zip.getEntry("module.prop");
            if (prop == null || prop.getSize() < 1 || prop.getSize() > 65536)
                throw new IOException("ZIP needs module.prop at its root");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = zip.getInputStream(prop)) {
                FlashArchive.copy(in, bytes, 65536, null);
            }
            JSONObject metadata = properties(bytes.toByteArray());
            if (PhonePlusInstaller.known(metadata) && !PhonePlusInstaller.exact(file))
                throw new IOException("Phone+ 0.2.0 differs from the verified original installer");
            return metadata;
        }
    }

    static boolean matches(JSONObject installed, JSONObject zip) {
        for (String key : Arrays.asList("id", "version", "versionCode"))
            if (!installed.optString(key).equals(zip.optString(key))) return false;
        return true;
    }

    static void verifyPayload(File file) throws Exception {
        inspect(file);
        long total = 0;
        byte[] buffer = new byte[65536];
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                if (entry.getSize() < 0 || entry.getSize() > 8L * 1024 * 1024 * 1024 - total)
                    throw new IOException(
                            "Module ZIP expanded contents exceed the supported integrity-check"
                                    + " limit");
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        FlashArchive.cancelled();
                        if (n > entry.getSize() - size)
                            throw new IOException("Module ZIP entry exceeds its declared size");
                        size += n;
                        crc.update(buffer, 0, n);
                    }
                }
                if (size != entry.getSize() || crc.getValue() != entry.getCrc())
                    throw new IOException("Original module ZIP has a corrupt payload");
                total += size;
            }
        }
    }
}
