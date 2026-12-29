package dev.voxvargr.automation;

import android.content.Context;

import org.json.*;

import java.io.*;
import java.util.*;

/** Missing installers remain explicit failures, even when installed-files recovery was captured. */
final class FlashPreparation {
    static final class Plan {
        final List<FlashInventory.Item> items;
        final JSONArray failures = new JSONArray();

        Plan(List<FlashInventory.Item> items) {
            this.items = new ArrayList<>(items);
        }

        void original(FlashInventory.Item original) {
            items.removeIf(
                    item -> item.kind.equals("module_snapshot") && item.part.equals(original.part));
            if (items.stream().noneMatch(item -> item.id.equals(original.id))) items.add(original);
        }
    }

    static Plan modules(
            Context context, List<FlashInventory.Item> selected, FlashArchive.Progress progress)
            throws Exception {
        Plan plan = new Plan(selected);
        Map<String, JSONObject> needed = new LinkedHashMap<>();
        for (FlashInventory.Item item : selected)
            if (item.kind.equals("module_snapshot")) needed.put(item.part, item.metadata);
        for (FlashInventory.Item item : selected)
            if (item.kind.equals("module_zip")) {
                JSONObject expected = needed.get(item.part);
                if (expected != null && FlashModules.matches(expected, item.metadata)) {
                    try {
                        if (FlashModules.matches(
                                expected, FlashModules.inspect(new File(item.source)))) {
                            needed.remove(item.part);
                            plan.original(item);
                        }
                    } catch (Exception invalid) {
                        FlashArchive.cancelled();
                    }
                }
            }
        if (needed.isEmpty()) return plan;
        List<JSONObject> installed = new ArrayList<>(needed.values());
        Set<String> directories =
                new HashSet<>(
                        context.getSharedPreferences("flash-options", 0)
                                .getStringSet("module-directories", Collections.emptySet()));
        directories.add(
                android.os.Environment.getExternalStoragePublicDirectory(
                                android.os.Environment.DIRECTORY_DOWNLOADS)
                        .getAbsolutePath());
        try {
            progress.update("Finding original installer ZIPs in local directories first");
            for (FlashInventory.Item item :
                    FlashOriginals.find(context, installed, directories, progress))
                if (needed.remove(item.part) != null) plan.original(item);
        } catch (Exception unavailable) {
            FlashArchive.cancelled();
        }
        FlashStore store = new FlashStore(context);
        File cache = new File(store.root, "module-sources");
        FlashArchive.mkdir(cache);
        File[] cached = cache.listFiles(file -> file.isFile() && file.getName().endsWith(".zip"));
        if (cached != null)
            for (File file : cached) {
                if (needed.isEmpty()) break;
                progress.update("Checking cached original ZIPs");
                try {
                    JSONObject metadata = FlashModules.inspect(file),
                            expected = needed.get(metadata.getString("id"));
                    if (expected != null && FlashModules.matches(expected, metadata)) {
                        needed.remove(metadata.getString("id"));
                        plan.original(original(file, metadata));
                    }
                } catch (Exception invalid) {
                    FlashArchive.cancelled();
                }
            }
        for (JSONObject module : new ArrayList<>(needed.values())) {
            FlashArchive.cancelled();
            try {
                progress.update(
                        "Looking for the exact installed release ZIP: "
                                + module.optString("name", module.optString("id")));
                FlashModuleDownload.Result downloaded =
                        FlashModuleDownload.find(module, cache, progress);
                plan.original(original(downloaded.file, downloaded.metadata));
                needed.remove(module.getString("id"));
            } catch (Exception unavailable) {
                FlashArchive.cancelled();
                plan.failures.put(
                        new JSONObject()
                                .put("selection", "module:" + module.getString("id") + ":installer")
                                .put(
                                        "label",
                                        "Original installable ZIP — "
                                                + module.optString("name", module.getString("id")))
                                .put("reason", FlashEngine.failure(unavailable)));
            }
        }
        store.write(
                "module-originals-report.json",
                new JSONObject()
                        .put("time", System.currentTimeMillis())
                        .put("failures", plan.failures));
        return plan;
    }

    private static FlashInventory.Item original(File file, JSONObject metadata) throws Exception {
        return new FlashInventory.Item(
                "original:" + FlashArchive.hash(file),
                "Original installer ZIP · "
                        + metadata.getString("name")
                        + " · "
                        + metadata.getString("version")
                        + " / "
                        + metadata.getString("versionCode"),
                "Root Modules",
                "module_zip",
                "",
                metadata.getString("id"),
                file.getAbsolutePath(),
                file.length(),
                metadata);
    }
}
