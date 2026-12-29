package dev.voxvargr.automation;

import android.app.job.*;
import android.content.*;

import org.json.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class FlashSchedule {
    static final int ID = 7158;

    static void enable(
            Context context,
            List<FlashInventory.Item> selected,
            char[] password,
            boolean compression)
            throws Exception {
        if (selected.isEmpty() || password.length < 12)
            throw new IOException("Select components and a password of at least 12 characters");
        JSONArray ids = new JSONArray();
        for (FlashInventory.Item item : selected) {
            if (item.kind.equals("files")
                    || item.kind.equals("module_zip")
                    || item.kind.equals("root_custom"))
                throw new IOException(
                        "Daily jobs currently support inventory components; custom files and"
                                + " imported module ZIPs require a manual backup");
            ids.put(item.id);
        }
        FlashStore store = new FlashStore(context);
        JSONObject plan =
                new JSONObject()
                        .put("enabled", true)
                        .put("ids", ids)
                        .put("compression", compression);
        byte[] secret = new String(password).getBytes(StandardCharsets.UTF_8);
        try {
            new SecureVault(context).write("flash-schedule-password", secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
            Arrays.fill(password, '\0');
        }
        store.write("schedule.json", plan);
        JobInfo job =
                new JobInfo.Builder(ID, new ComponentName(context, FlashScheduleJob.class))
                        .setPersisted(true)
                        .setPeriodic(24L * 60 * 60 * 1000)
                        .setRequiresCharging(true)
                        .setRequiresDeviceIdle(true)
                        .setRequiresBatteryNotLow(true)
                        .build();
        if (context.getSystemService(JobScheduler.class).schedule(job)
                != JobScheduler.RESULT_SUCCESS) {
            disable(context);
            throw new IOException("Android did not accept the scheduled backup");
        }
    }

    static void disable(Context context) throws Exception {
        context.getSystemService(JobScheduler.class).cancel(ID);
        new FlashStore(context).write("schedule.json", new JSONObject().put("enabled", false));
        new SecureVault(context).delete("flash-schedule-password");
    }

    static String run(Context context, FlashArchive.Progress progress) throws Exception {
        FlashStore store = new FlashStore(context);
        JSONObject plan = store.read("schedule.json");
        if (!plan.optBoolean("enabled")) return "Daily backup disabled";
        FlashInventory inventory = FlashInventory.scan(context, true);
        JSONArray ids = plan.getJSONArray("ids");
        Set<String> remaining = new HashSet<>();
        for (int i = 0; i < ids.length(); i++) remaining.add(ids.getString(i));
        List<FlashInventory.Item> selected = new ArrayList<>();
        for (FlashInventory.Item item : inventory.items)
            if (remaining.remove(item.id)) selected.add(item);
        if (!remaining.isEmpty())
            throw new IOException(
                    "Scheduled inventory changed; open Flash-a-holic and review missing components"
                            + " before continuing");
        byte[] secret = new SecureVault(context).read("flash-schedule-password");
        if (secret == null)
            throw new IOException(
                    "Scheduled encryption password unavailable; configure the schedule again");
        char[] password = new String(secret, StandardCharsets.UTF_8).toCharArray();
        Arrays.fill(secret, (byte) 0);
        try {
            FlashPreparation.Plan prepared = FlashPreparation.modules(context, selected, progress);
            if (inventory.issues.length() > 0
                    && selected.stream()
                            .anyMatch(
                                    item ->
                                            item.kind.equals("module_snapshot")
                                                    || item.part.equals("complete_root_state")))
                prepared.failures.put(
                        new JSONObject()
                                .put("label", "Module installer inventory")
                                .put(
                                        "reason",
                                        "Not every original installer could be confirmed; review"
                                                + " inventory issues"));
            java.io.File result =
                    FlashEngine.create(
                            context,
                            prepared.items,
                            password,
                            plan.optBoolean("compression", true),
                            progress,
                            prepared.failures);
            store.write(
                    "schedule-result.json",
                    new JSONObject()
                            .put("time", System.currentTimeMillis())
                            .put("file", result.getName())
                            .put("status", "Locally verified; choose an off-device destination"));
            return "Daily backup verified locally. Choose a Tailscale destination on next open.";
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
