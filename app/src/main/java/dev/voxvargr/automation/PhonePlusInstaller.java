package dev.voxvargr.automation;

import android.content.Context;
import android.net.Uri;
import org.json.JSONObject;

import java.io.*;
import java.nio.file.Files;
import java.util.UUID;

/** An unchanged installer in Flash-a-holic's original-source cache. Never executes a ZIP. */
final class PhonePlusInstaller {
    static final String NAME = "PhonePlus-Systemless-KSU-0.2.0.zip";
    static final String SHA = "c51b7075568a43056eff9fc7262cb44a28290f5d6ee558bc4bb9ca6f65c6efc3";
    static final int SIZE = 7696085;

    static boolean known(JSONObject metadata) {
        return PhonePlusHealth.MODULE.equals(metadata.optString("id"))
                && "0.2.0".equals(metadata.optString("version")) && "3".equals(metadata.optString("versionCode"));
    }

    static boolean exact(File source) throws Exception {
        return source.isFile() && source.length() == SIZE && SHA.equals(FlashArchive.hash(source));
    }

    private static File directory(Context c) throws IOException {
        File root = new File(new FlashStore(c).root, "module-sources");
        FlashArchive.mkdir(root);
        return root;
    }

    static File find(File directory) throws Exception {
        File original = new File(directory, SHA + ".zip");
        if (exact(original)) return original;
        // Existing Flash manual imports may have UUID filenames.
        File[] candidates = directory.listFiles(f -> f.getName().endsWith(".zip") && f.length() == SIZE);
        if (candidates != null) {
            for (int i = 0; i < Math.min(32, candidates.length); i++)
                if (exact(candidates[i])) return candidates[i];
        }
        if (original.exists()) throw new IOException("Original cache checksum mismatch");
        return null;
    }

    static boolean available(Context c) throws Exception {
        return find(directory(c)) != null;
    }

    static void retain(Context c, Uri uri) throws Exception {
        File cache = directory(c);
        File temp = new File(cache, UUID.randomUUID() + ".partial");
        try {
            try (InputStream in = c.getContentResolver().openInputStream(uri);
                    OutputStream out = new FileOutputStream(temp)) {
                if (in == null) throw new IOException();
                FlashArchive.copy(in, out, SIZE, cache);
            }
            if (!exact(temp) || !known(FlashModules.inspect(temp))) throw new IOException();
            FlashModules.verifyPayload(temp);
            File target = new File(cache, SHA + ".zip");
            if (!exact(target)) {
                // Preserve a damaged cache entry for review, without replacing it.
                if (target.exists()) target = new File(cache, UUID.randomUUID() + ".zip");
                Files.move(temp.toPath(), target.toPath());
            }
            if (!exact(target)) throw new IOException();
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    static void export(Context c, Uri uri) throws Exception {
        File original = find(directory(c));
        if (original == null) throw new IOException();
        try (InputStream in = new FileInputStream(original);
                OutputStream out = c.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IOException();
            FlashArchive.copy(in, out, SIZE, null);
        }
        File check = File.createTempFile("phoneplus-check-", ".partial", c.getCacheDir());
        try (InputStream in = c.getContentResolver().openInputStream(uri);
                OutputStream out = new FileOutputStream(check)) {
            if (in == null) throw new IOException();
            FlashArchive.copy(in, out, SIZE, null);
            if (!exact(check)) throw new IOException();
        } finally {
            Files.deleteIfExists(check.toPath());
        }
    }
}
