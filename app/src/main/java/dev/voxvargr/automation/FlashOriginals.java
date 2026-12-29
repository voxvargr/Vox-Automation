package dev.voxvargr.automation;

import android.content.Context;

import org.json.JSONObject;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Local original-package discovery works with scoped storage by copying through root privately. */
final class FlashOriginals {
    static List<FlashInventory.Item> find(
            Context context,
            List<JSONObject> installed,
            Set<String> directories,
            FlashArchive.Progress progress)
            throws Exception {
        List<FlashInventory.Item> matches = new ArrayList<>();
        Set<String> hashes = new HashSet<>();
        FlashStore store = new FlashStore(context);
        File cache = new File(store.root, "module-sources");
        FlashArchive.mkdir(cache);
        int examined = 0;
        for (String directory : directories) {
            String base = FlashEngine.storagePath(directory);
            String listing =
                    FlashInventory.captureText(
                            context,
                            "find "
                                    + FlashEngine.q(base)
                                    + " -maxdepth 4 -type f -iname '*.zip' -print",
                            30000,
                            2L * 1024 * 1024);
            for (String path : listing.split("\\r?\\n")) {
                if (path.isEmpty()) continue;
                if (++examined > 1000)
                    throw new IOException(
                            "Module ZIP scan limit reached; use a narrower configured directory");
                progress.update("Checking original local module ZIP " + examined);
                File candidate = new File(cache, "candidate-" + UUID.randomUUID() + ".partial");
                try {
                    String source = FlashEngine.storagePath(path);
                    long length =
                            Long.parseLong(
                                    FlashInventory.root(
                                            "stat -c %s " + FlashEngine.q(source), 15000));
                    if (length < 1 || length > 2L * 1024 * 1024 * 1024) continue;
                    FlashArchive.space(cache, length);
                    FlashEngine.rootOutput("cat " + FlashEngine.q(source), candidate, 120000);
                    if (candidate.length() != length)
                        throw new IOException("Original ZIP changed while copying");
                    JSONObject metadata = FlashModules.inspect(candidate);
                    boolean exact = false;
                    for (JSONObject module : installed)
                        if (FlashModules.matches(module, metadata)) {
                            exact = true;
                            break;
                        }
                    if (!exact) continue;
                    FlashModules.verifyPayload(candidate);
                    String hash = FlashArchive.hash(candidate);
                    if (!hashes.add(hash)) continue;
                    File target = new File(cache, hash + ".zip");
                    if (!target.exists()) Files.move(candidate.toPath(), target.toPath());
                    else if (!FlashArchive.hash(target).equals(hash))
                        throw new IOException("Cached original ZIP checksum mismatch");
                    metadata.put("sourcePath", source).put("sourceSha256", hash);
                    matches.add(
                            new FlashInventory.Item(
                                    "zipsha:" + hash,
                                    "Original ZIP · "
                                            + metadata.getString("name")
                                            + " · "
                                            + metadata.getString("version")
                                            + "\n"
                                            + source,
                                    "Root Modules",
                                    "module_zip",
                                    "",
                                    metadata.getString("id"),
                                    target.getAbsolutePath(),
                                    target.length(),
                                    metadata));
                } catch (Exception unavailable) {
                    FlashArchive.cancelled();
                } finally {
                    Files.deleteIfExists(candidate.toPath());
                }
            }
        }
        return matches;
    }
}
