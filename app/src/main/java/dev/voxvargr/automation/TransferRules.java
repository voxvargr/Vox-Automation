package dev.voxvargr.automation;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.ArrayList;

/** Platform-independent file-transfer limits and untrusted-name handling. */
final class TransferRules {
    static final int MAX_FILES = 32;
    static final long MAX_STAGING = 2L * 1024 * 1024 * 1024;
    static final long FREE_RESERVE = 256L * 1024 * 1024;
    static final int BUFFER_SIZE = 64 * 1024;
    private TransferRules() { }

    static String safeName(String name) {
        if (name == null || name.trim().isEmpty()) return "shared-file";
        String clean = name.replaceAll("[\\p{Cntrl}/\\\\]", "_").trim();
        if (clean.equals(".") || clean.equals("..")) return "shared-file";
        // Upstream Taildrop accepts UTF-8 names up to 255 bytes. Leave a safe margin.
        while (clean.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 200) {
            clean = clean.substring(0, clean.offsetByCodePoints(clean.length(), -1));
        }
        return clean.isEmpty() ? "shared-file" : clean;
    }

    static String exportName(String name, String generation) {
        String safe = safeName(name);
        int dot = safe.lastIndexOf('.');
        String suffix = " (Vox " + generation.replace("-", "").substring(0, 12) + ")";
        return dot > 0 ? safe.substring(0, dot) + suffix + safe.substring(dot) : safe + suffix;
    }

    static List<String> uniqueReferences(List<String> sources) {
        return new ArrayList<>(new LinkedHashSet<>(sources));
    }

    static boolean canRetryOutgoing(String state) {
        return "failed".equals(state) || "uncertain".equals(state);
    }

    static boolean canSaveIncoming(String state) {
        return "received".equals(state) || "waiting_save".equals(state) || "saving".equals(state);
    }
}
