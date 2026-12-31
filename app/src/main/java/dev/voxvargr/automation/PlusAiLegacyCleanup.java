package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** One-time retirement of the alpha2/alpha3 adapter. Current keys use a separate record. */
final class PlusAiLegacyCleanup {
    private static final String DONE = "legacy_cleanup_complete";

    static boolean complete(SharedPreferences prefs) {
        return prefs.getBoolean(DONE, false);
    }

    static void run(Context context) {
        // No directory traversal, shared vault reset, key generation, root or provider access.
        try {
            SharedPreferences current = new PlusAiSettings(context).prefs();
            if (complete(current)) return;
            File storage = context.getNoBackupFilesDir();
            File vault = new File(storage, "secure");
            File identity = new File(storage, "plus-ai-tls");
            boolean clean = context.deleteSharedPreferences("plus-ai");
            // Include interrupted Android AtomicFile writes and backups.
            for (String record : new String[]{"plus-ai-clients", "plus-ai-tls-password"}) {
                clean &= remove(vault, record, record + ".new", record + ".bak");
            }
            clean &= remove(identity, "identity.p12", "identity.partial");
            clean &= remove(context.getCacheDir(), "vox-plus-ai-local-ca.crt", "vox-plus-ai-local-trust.zip");
            if (clean) {
                // Only remove the old container if empty. Preserve any unknown files.
                if (identity.isDirectory() && !Files.isSymbolicLink(identity.toPath())) {
                    try { Files.deleteIfExists(identity.toPath()); } catch (IOException keepNonEmpty) {
                        // The known identity files are gone. Never recurse into other files.
                    }
                }
                current.edit().putBoolean(DONE, true).apply();
            }
        } catch (RuntimeException unavailable) {
            // Leave cleanup pending for the next start. Other Vox features must stay usable.
        }
    }

    private static boolean remove(File directory, String... names) {
        if (Files.isSymbolicLink(directory.toPath())) return false;
        boolean clean = true;
        for (String name : names) {
            try {
                Files.deleteIfExists(new File(directory, name).toPath());
            } catch (IOException | SecurityException failure) {
                clean = false;
            }
        }
        return clean;
    }
}
