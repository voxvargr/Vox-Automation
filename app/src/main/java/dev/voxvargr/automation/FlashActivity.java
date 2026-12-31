package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.*;

import org.json.*;

import java.io.*;
import java.util.*;

/** Native Views and remembered expandable categories, matching the existing main screen. */
public final class FlashActivity extends Activity {
    private static final int IMPORT = 7301,
            EXPORT = 7302,
            MODULE = 7303,
            COMPARE = 7304,
            RECOVER = 7305,
            EXPORT_MODULE = 7306;
    private FlashManager manager;
    private LinearLayout content;
    private TextView status, estimate;
    private String exportFile, compareFile, moduleExport;
    private long renderedImportRevision = -1, moduleExportRevision = -1;
    private File recoverSource;
    private final Set<String> selected = new HashSet<>(), restoreSelection = new HashSet<>();
    private final List<FlashInventory.Item> extra = new ArrayList<>();
    private boolean compression = true, previousBusy, prompting;
    private final Set<String> destinationOffered = new HashSet<>();
    private final Runnable changed =
            () -> {
                if (isFinishing()) return;
                if (previousBusy != manager.busy()
                        || renderedImportRevision != manager.importRevision) {
                    previousBusy = manager.busy();
                    render();
                } else if (status != null) status.setText(manager.status);
                if (!manager.busy()) promptDestination();
            };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Flash-a-holic");
        try {
            manager = FlashManager.get(this);
            selected.addAll(
                    getSharedPreferences("flash-options", 0)
                            .getStringSet("selection", Collections.emptySet()));
            if (state != null) {
                exportFile = state.getString("export");
                compareFile = state.getString("compare");
                moduleExport = state.getString("module-export");
                moduleExportRevision = state.getLong("module-export-revision", -1);
                if (manager.manifest != null
                        && manager.manifest
                                .optString("id")
                                .equals(state.getString("restore-backup"))
                        && manager.importRevision == state.getLong("restore-revision", -1)) {
                    ArrayList<String> ids = state.getStringArrayList("restore-selection");
                    if (ids != null) restoreSelection.addAll(ids);
                }
            }
            renderedImportRevision = manager.importRevision;
            compression = getSharedPreferences("flash-options", 0).getBoolean("compression", true);
            loadExtras();
            render();
        } catch (Exception unavailable) {
            new AlertDialog.Builder(this)
                    .setMessage(
                            "Flash-a-holic private storage is unavailable. Existing backups are"
                                    + " preserved.")
                    .setPositiveButton("Close", (d, w) -> finish())
                    .show();
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (manager != null) manager.listen(changed);
    }

    @Override
    public void onStop() {
        if (manager != null) manager.unlisten(changed);
        destinationOffered.clear();
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (manager != null) {
            changed.run();
        }
    }

    @Override
    public void onSaveInstanceState(Bundle out) {
        out.putString("export", exportFile);
        out.putString("compare", compareFile);
        out.putString("module-export", moduleExport);
        out.putLong("module-export-revision", moduleExportRevision);
        out.putLong("restore-revision", renderedImportRevision);
        if (manager != null && manager.manifest != null) {
            out.putString("restore-backup", manager.manifest.optString("id"));
            out.putStringArrayList("restore-selection", new ArrayList<>(restoreSelection));
        }
        super.onSaveInstanceState(out);
    }

    private void render() {
        try {
            if (renderedImportRevision != manager.importRevision) {
                restoreSelection.clear();
                renderedImportRevision = manager.importRevision;
            }
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            content = column();
            content.setPadding(dp(18), dp(18), dp(18), dp(28));
            content.setBackgroundColor(0xff111418);
            scroll.addView(content);
            setContentView(scroll);
            text(content, "Flash-a-holic", 25);
            text(
                    content,
                    "Encrypted root backup and selective recovery. A backup in Vox private storage"
                            + " is erased by uninstall or factory reset. Verify an off-device copy"
                            + " before flashing.",
                    15);
            status = text(content, manager.status, 16);
            if (manager.busy()) button(content, "Cancel current operation", () -> manager.cancel());
            section(
                    "Create Backup",
                    panel -> {
                        button(
                                panel,
                                "Scan installed apps and root modules",
                                () -> attempt(() -> manager.scan()));
                        text(
                                panel,
                                "Every component starts unselected. Label matches for Vox Plus AI"
                                        + " and Phone+ require package review. Root data capture"
                                        + " force-stops selected apps; reopen them afterward. Raw"
                                        + " no_backup data can contain nonportable credentials.",
                                14);
                        button(
                                panel,
                                "Select All supported inventory components",
                                () -> select(all(), true));
                        button(panel, "Deselect All", () -> select(all(), false));
                        CheckBox zip = new CheckBox(this);
                        zip.setText("Compress backup");
                        zip.setTextColor(0xfff4f7f8);
                        zip.setChecked(compression);
                        zip.setOnCheckedChangeListener(
                                (b, c) -> {
                                    compression = c;
                                    getSharedPreferences("flash-options", 0)
                                            .edit()
                                            .putBoolean("compression", c)
                                            .apply();
                                });
                        panel.addView(zip);
                        estimate = text(panel, "", 15);
                        updateEstimate();
                        button(panel, "Estimate selected source size", () -> estimateSources());
                        button(
                                panel,
                                "Create encrypted selective / full backup",
                                () -> create(false));
                        text(
                                panel,
                                "Full means all selected supported components. No incremental"
                                        + " deduplication or boot-partition restore is performed.",
                                13);
                    });
            section(
                    "Restore Backup",
                    panel -> {
                        button(
                                panel,
                                "Import local or transferred backup",
                                () -> pick(IMPORT, Intent.ACTION_OPEN_DOCUMENT));
                        text(
                                panel,
                                "Import works before Tailscale is configured. Authentication and"
                                    + " every checksum must pass before the contents are shown."
                                    + " Cross-ROM raw application data is held for manual"
                                    + " migration; own Vox identity and key-bound stores are never"
                                    + " overwritten.",
                                14);
                        if (manager.manifest != null) {
                            JSONObject manifest = manager.manifest;
                            text(
                                    panel,
                                    "Source: "
                                            + manifest.getJSONObject("device").optString("model")
                                            + " · Android "
                                            + manifest.getJSONObject("device").optString("release")
                                            + "\nCreated "
                                            + new Date(manifest.optLong("created"))
                                            + "\n"
                                            + manifest.optJSONArray("failures").length()
                                            + " source capture failures",
                                    15);
                            JSONArray components = manifest.getJSONArray("components");
                            JSONObject target = FlashInventory.device(this);
                            button(
                                    panel,
                                    "Select All restorable components",
                                    () -> {
                                        for (int i = 0; i < components.length(); i++) {
                                            JSONObject c = components.optJSONObject(i);
                                            if (FlashPolicy.canRestore(
                                                    c, manifest.optJSONObject("device"), target))
                                                restoreSelection.add(c.optString("id"));
                                        }
                                        render();
                                    });
                            button(
                                    panel,
                                    "Deselect All restore components",
                                    () -> {
                                        restoreSelection.clear();
                                        render();
                                    });
                            for (int i = 0; i < components.length(); i++) {
                                JSONObject component = components.getJSONObject(i);
                                String id = component.getString("id");
                                boolean allowed =
                                        FlashPolicy.canRestore(
                                                component,
                                                manifest.getJSONObject("device"),
                                                target);
                                CheckBox box =
                                        checkbox(
                                                panel,
                                                component.optString("label")
                                                        + "\n"
                                                        + FlashPolicy.classification(
                                                                component,
                                                                manifest.getJSONObject("device"),
                                                                target),
                                                restoreSelection.contains(id),
                                                checked -> {
                                                    if (checked) restoreSelection.add(id);
                                                    else restoreSelection.remove(id);
                                                });
                                box.setEnabled(allowed && !manager.busy());
                                if (component.optString("kind").equals("module_zip"))
                                    button(
                                            panel,
                                            "Save exact original installer ZIP — "
                                                    + component.optString("part"),
                                            () -> {
                                                if (manager.busy()) {
                                                    error("Wait for the current operation");
                                                    return;
                                                }
                                                moduleExport =
                                                        component.optString("path")
                                                                + "/original.zip";
                                                moduleExportRevision = renderedImportRevision;
                                                startActivityForResult(
                                                        new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                                                .addCategory(
                                                                        Intent.CATEGORY_OPENABLE)
                                                                .setType("application/zip")
                                                                .putExtra(
                                                                        Intent.EXTRA_TITLE,
                                                                        TransferRules.safeName(
                                                                                component.optString(
                                                                                                "part")
                                                                                        + "-"
                                                                                        + component
                                                                                                .optString(
                                                                                                        "version")
                                                                                        + ".zip")),
                                                        EXPORT_MODULE);
                                            });
                            }
                            button(
                                    panel,
                                    "Restore selected components",
                                    () -> {
                                        if (restoreSelection.isEmpty()) {
                                            error("Select restorable components first");
                                            return;
                                        }
                                        confirm(
                                                "Restore selected components?",
                                                "Selected apps will be stopped. Existing selected"
                                                    + " data components are replaced only on the"
                                                    + " same OS build with the exact app"
                                                    + " signer/version. Before-images are retained."
                                                    + " Credentials may need reauthentication. Apps"
                                                    + " and modules still need functional checks.",
                                                () ->
                                                        attempt(
                                                                () ->
                                                                        manager.restore(
                                                                                new HashSet<>(
                                                                                        restoreSelection),
                                                                                renderedImportRevision)));
                                    });
                            button(
                                    panel,
                                    "Export authenticated recovery contents",
                                    () ->
                                            confirm(
                                                    "Export plaintext recovery contents?",
                                                    "This exports APKs, original module ZIPs, raw"
                                                        + " tar snapshots and reference reports."
                                                        + " They can contain credentials and"
                                                        + " personal data. Keep the destination"
                                                        + " private. Root manager installation and"
                                                        + " manual migration remain separate"
                                                        + " actions.",
                                                    () -> {
                                                        recoverSource = manager.imported;
                                                        pick(
                                                                RECOVER,
                                                                Intent.ACTION_OPEN_DOCUMENT_TREE);
                                                    }));
                        }
                    });
            for (String category :
                    Arrays.asList(
                            "Vox Ecosystem",
                            "Applications & Data",
                            "Root Modules",
                            "Root & System Settings",
                            "Files & Storage")) {
                section(
                        category,
                        panel -> {
                            if (category.equals("Vox Ecosystem"))
                                text(
                                        panel,
                                        "Automation, Advanced Debloater, Vox Plus AI, Phone+, and"
                                            + " the Phone+ transcription companion appear here when"
                                            + " installed. Actual packages and component boundaries"
                                            + " are shown. Downloaded models and recordings in"
                                            + " shared storage need a Files & Storage selection.",
                                        14);
                            if (category.equals("Root Modules")) {
                                button(panel, "Phone+ health and original installer",
                                        () -> startActivity(new Intent(this, PhonePlusActivity.class)));
                                text(
                                        panel,
                                        "Installed module files are recovery snapshots, not"
                                            + " flashable ZIPs. Original ZIPs are accepted only"
                                            + " when module ID, version and version code exactly"
                                            + " match. ZIP metadata matching does not establish"
                                            + " publisher authenticity. Reinstall originals through"
                                            + " your root manager after reviewing"
                                            + " ROM/kernel/framework compatibility. No newer"
                                            + " version is substituted.",
                                        14);
                                button(
                                        panel,
                                        "Find exact original ZIPs in Downloads / configured"
                                                + " directories",
                                        () -> findOriginals());
                                button(
                                        panel,
                                        "Add module ZIP search directory",
                                        this::moduleDirectory);
                                button(
                                        panel,
                                        "Find exact original ZIPs (local first, then declared"
                                                + " releases)",
                                        this::resolveOriginals);
                                button(
                                        panel,
                                        "Add original module ZIP from configured storage",
                                        () -> pick(MODULE, Intent.ACTION_OPEN_DOCUMENT));
                            }
                            if (category.equals("Root & System Settings"))
                                text(
                                        panel,
                                        "Recovery snapshots and reference reports are preserved for"
                                            + " manual review. System databases, root policies,"
                                            + " permissions, roles, special access and ROM settings"
                                            + " are never blindly replayed. Unknown locations and"
                                            + " unavailable commands are reported as failures.",
                                        14);
                            if (category.equals("Files & Storage")) {
                                button(
                                        panel,
                                        "Add custom root file / directory (whole recovery"
                                                + " snapshot)",
                                        this::addRootDirectory);
                                button(
                                        panel,
                                        "Add internal-storage directory (recordings, models, custom"
                                                + " files)",
                                        () -> addDirectory());
                                button(panel, "Export recovered files", () -> recovered());
                                text(
                                        panel,
                                        "Storage directories are live snapshots; stop other writers"
                                            + " first. Symbolic links and special tar entries are"
                                            + " preserved in the recovery tar but refused by"
                                            + " automatic extraction. Camera/SAF access grants must"
                                            + " be authorized again.",
                                        14);
                            }
                            List<FlashInventory.Item> items = new ArrayList<>();
                            for (FlashInventory.Item item : all())
                                if (item.category.equals(category)) items.add(item);
                            if (items.isEmpty())
                                text(
                                        panel,
                                        "No inventoried components. Scan the device or add a source"
                                                + " above.",
                                        14);
                            else {
                                button(
                                        panel,
                                        "Select All in " + category,
                                        () -> select(items, true));
                                button(
                                        panel,
                                        "Deselect All in " + category,
                                        () -> select(items, false));
                                if (category.equals("Vox Ecosystem")
                                        || category.equals("Applications & Data"))
                                    applicationGroups(panel, items);
                                else itemRows(panel, items, () -> {});
                            }
                        });
            }
            section(
                    "Remote Backups",
                    panel -> {
                        text(
                                panel,
                                "Uses Vox's existing embedded Tailscale node and Taildrop. Send"
                                    + " each backup to one or more peers. Progress, Cancel and"
                                    + " Retry are in transfer history. Accepted means Taildrop"
                                    + " receipt; destination checksum verification is a separate"
                                    + " step. The current transfer staging limit is 2 GiB. Larger"
                                    + " backups must be exported using local storage.",
                                14);
                        button(
                                panel,
                                "Tailscale sign-in and shared connection",
                                () -> startActivity(new Intent(this, MainActivity.class)));
                        button(
                                panel,
                                "Transfer progress / cancellation / retry",
                                () ->
                                        startActivity(
                                                new Intent(this, TaildropShareActivity.class)
                                                        .setAction(FileTransfers.ACTION_HISTORY)));
                        text(
                                panel,
                                "Restoring from a peer currently uses Taildrop receive, then Import"
                                    + " local or transferred backup. Direct remote browsing and"
                                    + " authenticated remote checksum receipts are not implemented."
                                    + " Local backups are never automatically deleted.",
                                14);
                    });
            section(
                    "Scheduled Backups",
                    panel -> {
                        boolean enabled = manager.store.read("schedule.json").optBoolean("enabled");
                        text(
                                panel,
                                enabled
                                        ? "Daily backup enabled; charging + idle + battery not low."
                                                + " Android may defer work."
                                        : "Daily backup Off",
                                15);
                        text(
                                panel,
                                "Daily jobs use the selected inventory components and a locally"
                                    + " Keystore-protected copy of your backup password. Keep the"
                                    + " password separately: backup decryption itself does not"
                                    + " depend on Keystore. Selected apps may be stopped."
                                    + " Off-device transfer is prompted through a notice and on the"
                                    + " next open.",
                                14);
                        button(
                                panel,
                                "Enable daily backups with current selection",
                                () -> create(true));
                        button(
                                panel,
                                "Disable daily backups and forget saved password",
                                () ->
                                        attempt(
                                                () -> {
                                                    FlashSchedule.disable(this);
                                                    render();
                                                }));
                    });
            section(
                    "Backup History",
                    panel -> {
                        text(
                                panel,
                                "History includes locally verified containers only. Private local"
                                    + " backups do not survive uninstall/factory reset. Retention"
                                    + " is advisory until an authenticated off-device receipt is"
                                    + " available.",
                                14);
                        button(panel, "Set retention reminder", () -> retention());
                        int keep = getSharedPreferences("flash-options", 0).getInt("keep", 5);
                        if (manager.store.history().size() > keep)
                            text(
                                    panel,
                                    "Retention reminder: "
                                            + manager.store.history().size()
                                            + " backups; preferred count "
                                            + keep
                                            + ". Review off-device copies before deleting.",
                                    15);
                        for (File file : manager.store.history()) {
                            JSONObject record = manager.store.read(file.getName() + ".json");
                            text(
                                    panel,
                                    new Date(file.lastModified())
                                            + " · "
                                            + size(file.length())
                                            + "\n"
                                            + file.getName()
                                            + "\n"
                                            + record.optString("sha256")
                                            + "\n"
                                            + record.optString(
                                                    "remote", "Remote integrity unverified"),
                                    14);
                            button(
                                    panel,
                                    "Preview / verify / restore this backup",
                                    () ->
                                            password(
                                                    "Unlock backup",
                                                    pass ->
                                                            attempt(
                                                                    () ->
                                                                            manager.importBackup(
                                                                                    FlashBackupProvider
                                                                                            .uri(
                                                                                                    this,
                                                                                                    file),
                                                                                    pass))));
                            button(
                                    panel,
                                    "Export encrypted backup to local/provider storage",
                                    () -> {
                                        exportFile = file.getName();
                                        Intent intent =
                                                new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                                        .addCategory(Intent.CATEGORY_OPENABLE)
                                                        .setType("application/octet-stream")
                                                        .putExtra(
                                                                Intent.EXTRA_TITLE, file.getName());
                                        startActivityForResult(intent, EXPORT);
                                    });
                            button(panel, "Choose Tailscale destinations", () -> send(file));
                            button(
                                    panel,
                                    "Compare a destination copy by SHA-256",
                                    () -> {
                                        compareFile = file.getName();
                                        pick(COMPARE, Intent.ACTION_OPEN_DOCUMENT);
                                    });
                            button(
                                    panel,
                                    "Delete local backup",
                                    () ->
                                            confirm(
                                                    "Delete this local backup?",
                                                    "Taildrop acceptance alone is not remote"
                                                        + " integrity verification. This"
                                                        + " permanently removes only this Vox local"
                                                        + " encrypted container. Verify and retain"
                                                        + " an off-device copy first.",
                                                    () ->
                                                            attempt(
                                                                    () -> {
                                                                        if (manager.busy())
                                                                            throw new IOException(
                                                                                    "Wait for the"
                                                                                        + " active"
                                                                                        + " operation");
                                                                        java.nio.file.Files.delete(
                                                                                file.toPath());
                                                                        java.nio.file.Files
                                                                                .deleteIfExists(
                                                                                        new File(
                                                                                                        manager.store
                                                                                                                .root,
                                                                                                        file
                                                                                                                        .getName()
                                                                                                                + ".json")
                                                                                                .toPath());
                                                                        render();
                                                                    })));
                        }
                    });
            section(
                    "Compatibility & Verification",
                    panel -> {
                        text(
                                panel,
                                "Available: APK/split capture and install, exact-version app data"
                                    + " on the same build, portable Vox settings, original module"
                                    + " ZIP discovery/download/validation, whole unknown app files,"
                                    + " root/module recovery snapshots, settings reports, encrypted"
                                    + " storage archives, checksum-verified import/export, daily"
                                    + " local backups and embedded Taildrop sends.",
                                14);
                        text(
                                panel,
                                "Separate adapters/acceptance still required: live Vox"
                                    + " chat/identity export, cross-ROM app-data migrations,"
                                    + " root-policy replay, LSPosed scopes, portable"
                                    + " Wi-Fi/Bluetooth, SMS/MMS/contacts providers, non-GitHub"
                                    + " release sources and module installation orchestration, boot"
                                    + " partitions, incremental storage, direct remote browsing and"
                                    + " attested remote checksums. These are not reported as"
                                    + " completed operations.",
                                14);
                        button(
                                panel,
                                "Run read-only post-restore checks",
                                () ->
                                        attempt(
                                                () ->
                                                        manager.start(
                                                                "Checking destination",
                                                                p -> {
                                                                    JSONObject report =
                                                                            new JSONObject()
                                                                                    .put(
                                                                                            "verification",
                                                                                            FlashVerification
                                                                                                    .run(
                                                                                                            this,
                                                                                                            manager.manifest
                                                                                                                            == null
                                                                                                                    ? new JSONObject()
                                                                                                                    : manager.manifest));
                                                                    manager.store.write(
                                                                            "verification.json",
                                                                            report);
                                                                    return "Read-only checks saved."
                                                                            + " Functional"
                                                                            + " checks remain"
                                                                            + " explicitly"
                                                                            + " listed as"
                                                                            + " manual.";
                                                                },
                                                                false,
                                                                null)));
                        if (manager.store.read("restore-journal.json").optBoolean("pending"))
                            button(
                                    panel,
                                    "Recover / check interrupted restoration",
                                    () ->
                                            confirm(
                                                    "Recover interrupted restoration?",
                                                    "Read the journal first. Uncertain root work requires a device restart. Private-data recovery restores a validated before-image and retains the replacement. APK recovery checks the installed package after restart; it does not roll back app data.",
                                                    () ->
                                                            attempt(
                                                                    () ->
                                                                            manager.start(
                                                                                    "Recovering"
                                                                                        + " interrupted"
                                                                                        + " private-data"
                                                                                        + " restore",
                                                                                    p ->
                                                                                            FlashRestore
                                                                                                    .rollback(
                                                                                                            this),
                                                                                    true,
                                                                                    null))));
                        for (String name :
                                Arrays.asList(
                                        "last-report.json",
                                        "last-restore.json",
                                        "verification.json",
                                        "restore-journal.json",
                                        "schedule-result.json",
                                        "module-originals-report.json",
                                        "inventory-report.json",
                                        "operation.json"))
                            button(
                                    panel,
                                    "View " + name.replace(".json", ""),
                                    () ->
                                            attempt(
                                                    () ->
                                                            showReport(
                                                                    name,
                                                                    manager.store
                                                                            .read(name)
                                                                            .toString(2))));
                        button(
                                panel,
                                "Open Android app permissions / roles",
                                () ->
                                        startActivity(
                                                new Intent(
                                                        Settings
                                                                .ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        Uri.parse("package:" + getPackageName()))));
                        button(
                                panel,
                                "Open AI Chat for functional check",
                                () -> startActivity(new Intent(this, AiChatActivity.class)));
                    });
        } catch (Exception failed) {
            error("Cannot display backup state: " + FlashEngine.failure(failed));
        }
    }

    private void applicationGroups(LinearLayout panel, List<FlashInventory.Item> items) {
        Map<String, List<FlashInventory.Item>> groups = new LinkedHashMap<>();
        for (FlashInventory.Item item : items)
            groups.computeIfAbsent(item.pkg, k -> new ArrayList<>()).add(item);
        for (Map.Entry<String, List<FlashInventory.Item>> entry : groups.entrySet()) {
            List<FlashInventory.Item> group = entry.getValue();
            String key = "app-expanded:" + entry.getKey();
            String title =
                    group.get(0).metadata.optString("displayLabel", entry.getKey())
                            + "\n"
                            + entry.getKey();
            Button header = button(panel, title, () -> {});
            LinearLayout body = column();
            panel.addView(body);
            Runnable describe =
                    () -> {
                        int count = 0;
                        for (FlashInventory.Item item : group)
                            if (selected.contains(item.id)) count++;
                        boolean open = body.getVisibility() == View.VISIBLE;
                        header.setText(
                                title
                                        + " · "
                                        + count
                                        + "/"
                                        + group.size()
                                        + " selected"
                                        + (open ? " v" : " >"));
                        header.setContentDescription(title + (open ? ", expanded" : ", collapsed"));
                    };
            Runnable fill =
                    () -> {
                        body.removeAllViews();
                        button(
                                body,
                                "Select All for this application",
                                () -> {
                                    for (FlashInventory.Item item : group) selected.add(item.id);
                                    saveSelection();
                                    itemRowsRefresh(body, group, describe);
                                    updateEstimate();
                                });
                        button(
                                body,
                                "Deselect All for this application",
                                () -> {
                                    for (FlashInventory.Item item : group) selected.remove(item.id);
                                    saveSelection();
                                    itemRowsRefresh(body, group, describe);
                                    updateEstimate();
                                });
                        itemRows(body, group, describe);
                    };
            boolean open = getSharedPreferences("flash-options", 0).getBoolean(key, false);
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            if (open) fill.run();
            describe.run();
            header.setOnClickListener(
                    v -> {
                        boolean expanded = body.getVisibility() != View.VISIBLE;
                        body.setVisibility(expanded ? View.VISIBLE : View.GONE);
                        if (expanded && body.getChildCount() == 0) fill.run();
                        getSharedPreferences("flash-options", 0)
                                .edit()
                                .putBoolean(key, expanded)
                                .apply();
                        describe.run();
                    });
        }
    }

    private void itemRowsRefresh(
            LinearLayout body, List<FlashInventory.Item> items, Runnable changed) {
        for (int i = body.getChildCount() - 1; i >= 2; i--) body.removeViewAt(i);
        itemRows(body, items, changed);
        changed.run();
    }

    private void itemRows(LinearLayout panel, List<FlashInventory.Item> items, Runnable changed) {
        for (FlashInventory.Item item : items)
            checkbox(
                    panel,
                    item.label
                            + (item.estimate >= 0
                                    ? "\n" + size(item.estimate)
                                    : "\nSize not measured"),
                    selected.contains(item.id),
                    checked -> {
                        if (checked) selected.add(item.id);
                        else selected.remove(item.id);
                        saveSelection();
                        updateEstimate();
                        changed.run();
                    });
    }

    private interface Build {
        void fill(LinearLayout panel) throws Exception;
    }

    private void section(String title, Build build) throws Exception {
        LinearLayout section = column(), body = column();
        section.setPadding(0, dp(8), 0, dp(8));
        String key = "expanded:" + title;
        boolean open = getSharedPreferences("flash-options", 0).getBoolean(key, false);
        Button header = button(section, title + (open ? " v" : " >"), () -> {});
        header.setContentDescription(title + (open ? ", expanded" : ", collapsed"));
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        build.fill(body);
        section.addView(body);
        header.setOnClickListener(
                v -> {
                    boolean expanded = body.getVisibility() != View.VISIBLE;
                    body.setVisibility(expanded ? View.VISIBLE : View.GONE);
                    header.setText(title + (expanded ? " v" : " >"));
                    header.setContentDescription(title + (expanded ? ", expanded" : ", collapsed"));
                    getSharedPreferences("flash-options", 0)
                            .edit()
                            .putBoolean(key, expanded)
                            .apply();
                });
        content.addView(section);
    }

    private List<FlashInventory.Item> all() {
        List<FlashInventory.Item> result = new ArrayList<>();
        if (manager.inventory != null) result.addAll(manager.inventory.items);
        synchronized (extra) {
            result.addAll(extra);
        }
        return result;
    }

    private Set<String> selectedIds() {
        Set<String> ids = new HashSet<>();
        for (FlashInventory.Item item : all()) ids.add(item.id);
        return ids;
    }

    private List<FlashInventory.Item> selection() {
        List<FlashInventory.Item> result = new ArrayList<>();
        for (FlashInventory.Item item : all()) if (selected.contains(item.id)) result.add(item);
        return result;
    }

    private void select(List<FlashInventory.Item> items, boolean value) {
        for (FlashInventory.Item item : items) {
            if (value) selected.add(item.id);
            else selected.remove(item.id);
        }
        saveSelection();
        render();
    }

    private void saveSelection() {
        getSharedPreferences("flash-options", 0)
                .edit()
                .putStringSet("selection", new HashSet<>(selected))
                .apply();
    }

    private void updateEstimate() {
        if (estimate == null) return;
        long bytes = 0;
        int unknown = 0;
        List<FlashInventory.Item> items = selection();
        for (FlashInventory.Item item : items) {
            if (item.estimate < 0) unknown++;
            else bytes += item.estimate;
        }
        estimate.setText(
                items.size()
                        + " selected · known source size "
                        + size(bytes)
                        + (unknown > 0 ? " + " + unknown + " unmeasured components" : "")
                        + "\nFree private staging: "
                        + size(manager.store.root.getUsableSpace())
                        + ". Packing and verification need additional working space.");
    }

    private void estimateSources() {
        List<FlashInventory.Item> items = selection();
        attempt(
                () ->
                        manager.start(
                                "Estimating selected sources",
                                p -> {
                                    long bytes = 0;
                                    int unknown = 0;
                                    for (FlashInventory.Item item : items) {
                                        p.update("Measuring " + item.label);
                                        if (item.estimate >= 0) {
                                            bytes += item.estimate;
                                            continue;
                                        }
                                        if (!item.source.isEmpty()) {
                                            try {
                                                String value =
                                                        FlashInventory.root(
                                                                        "du -sk "
                                                                                + FlashEngine.q(
                                                                                        item.source),
                                                                        30000)
                                                                .split("\\s+", 2)[0];
                                                bytes +=
                                                        Math.multiplyExact(
                                                                Long.parseLong(value), 1024);
                                            } catch (Exception e) {
                                                unknown++;
                                            }
                                        } else unknown++;
                                    }
                                    return "Source estimate "
                                            + size(bytes)
                                            + " + "
                                            + unknown
                                            + " unmeasured components. Compression, source changes,"
                                            + " and private staging affect final storage.";
                                },
                                false,
                                null));
    }

    private void create(boolean schedule) {
        List<FlashInventory.Item> items = selection();
        if (items.isEmpty()) {
            error("Scan and select at least one component");
            return;
        }
        confirm(
                schedule ? "Enable daily root backups?" : "Create selected backup?",
                "Selected apps may be force-stopped and remain stopped. Shared-storage and system"
                    + " snapshots may be live. Backups containing capture failures are explicitly"
                    + " marked partial. Keep your encryption password off the device.",
                () ->
                        password(
                                "Backup password (12+ characters)",
                                pass ->
                                        attempt(
                                                () -> {
                                                    if (schedule) {
                                                        try {
                                                            FlashSchedule.enable(
                                                                    this, items, pass, compression);
                                                            render();
                                                        } finally {
                                                            Arrays.fill(pass, '\0');
                                                        }
                                                    } else manager.backup(items, pass, compression);
                                                })));
    }

    private interface Password {
        void use(char[] password);
    }

    private void password(String title, Password action) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        AlertDialog dialog =
                new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setView(input)
                        .setPositiveButton(
                                "Continue",
                                (d, w) -> {
                                    char[] pass = input.getText().toString().toCharArray();
                                    input.setText("");
                                    action.use(pass);
                                })
                        .setNegativeButton("Cancel", (d, w) -> input.setText(""))
                        .create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void addDirectory() {
        EditText input = new EditText(this);
        input.setHint("/sdcard/Recordings/calls");
        new AlertDialog.Builder(this)
                .setTitle("Shared internal-storage directory")
                .setView(input)
                .setPositiveButton(
                        "Add",
                        (d, w) ->
                                attempt(
                                        () -> {
                                            String path =
                                                    FlashEngine.storagePath(
                                                            input.getText().toString().trim());
                                            FlashInventory.Item item =
                                                    new FlashInventory.Item(
                                                            "files:" + path,
                                                            path,
                                                            "Files & Storage",
                                                            "files",
                                                            "",
                                                            "files",
                                                            path,
                                                            -1,
                                                            new JSONObject());
                                            extra.removeIf(old -> old.id.equals(item.id));
                                            extra.add(item);
                                            saveExtras();
                                            render();
                                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void addRootDirectory() {
        EditText input = new EditText(this);
        input.setHint("/data/adb or a specific app/provider data directory");
        new AlertDialog.Builder(this)
                .setTitle("Whole root file / directory snapshot")
                .setMessage(
                        "Preserves all selected files without interpreting them. This is a live"
                            + " recovery snapshot, not automatic system restoration. Virtual"
                            + " filesystems, block devices and ancestors of active backup staging"
                            + " are refused.")
                .setView(input)
                .setPositiveButton(
                        "Add",
                        (d, w) ->
                                attempt(
                                        () -> {
                                            String path =
                                                    FlashEngine.customRootPath(
                                                            input.getText().toString().trim());
                                            FlashInventory.Item item =
                                                    new FlashInventory.Item(
                                                            "root-custom:" + path,
                                                            path
                                                                    + " — whole root recovery"
                                                                    + " snapshot",
                                                            "Files & Storage",
                                                            "root_custom",
                                                            "",
                                                            "root_custom",
                                                            path,
                                                            -1,
                                                            new JSONObject());
                                            synchronized (extra) {
                                                extra.removeIf(old -> old.id.equals(item.id));
                                                extra.add(item);
                                            }
                                            saveExtras();
                                            render();
                                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void resolveOriginals() {
        if (manager.inventory == null) {
            error("Scan installed root modules first");
            return;
        }
        List<FlashInventory.Item> modules = new ArrayList<>();
        for (FlashInventory.Item item : manager.inventory.items)
            if (item.kind.equals("module_snapshot")) modules.add(item);
        attempt(
                () ->
                        manager.start(
                                "Finding exact original installer ZIPs",
                                p -> {
                                    FlashPreparation.Plan plan =
                                            FlashPreparation.modules(this, modules, p);
                                    int found = 0;
                                    synchronized (extra) {
                                        for (FlashInventory.Item item : plan.items)
                                            if (item.kind.equals("module_zip")) {
                                                if (extra.stream()
                                                        .noneMatch(old -> old.id.equals(item.id)))
                                                    extra.add(item);
                                                found++;
                                            }
                                    }
                                    saveExtras();
                                    return found
                                            + " exact original installer ZIPs available; "
                                            + plan.failures.length()
                                            + " missing installers. No root framework"
                                            + " identification or newer-version substitution was"
                                            + " required.";
                                },
                                true,
                                null));
    }

    private void pick(int request, String action) {
        if (manager.busy()) {
            error("Wait for the current operation");
            return;
        }
        Intent intent =
                new Intent(action)
                        .addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (!action.equals(Intent.ACTION_OPEN_DOCUMENT_TREE))
            intent.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(intent, request);
        } catch (RuntimeException e) {
            error("Android document picker unavailable");
        }
    }

    @Override
    public void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            int grants = data.getFlags();
            if ((grants & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                    && (grants & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
                getContentResolver()
                        .takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            else if ((grants & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
                getContentResolver()
                        .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            else if ((grants & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
                getContentResolver()
                        .takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
        if (request == EXPORT_MODULE) {
            attempt(() -> manager.exportModule(uri, moduleExport, moduleExportRevision));
        } else if (request == IMPORT) {
            restoreSelection.clear();
            password("Unlock backup", pass -> attempt(() -> manager.importBackup(uri, pass)));
        } else if (request == EXPORT) {
            String file = exportFile;
            attempt(
                    () ->
                            manager.start(
                                    "Exporting encrypted backup",
                                    p -> {
                                        File source = manager.store.backup(file);
                                        FlashDocuments.export(this, source, uri);
                                        return "Export completed and destination checksum verified."
                                                + " Confirm the chosen storage is off-device"
                                                + " before flashing.";
                                    },
                                    true,
                                    null));
        } else if (request == COMPARE) {
            String file = compareFile;
            attempt(
                    () ->
                            manager.start(
                                    "Checking destination copy",
                                    p -> {
                                        File source = manager.store.backup(file);
                                        if (!FlashArchive.hash(source)
                                                .equals(
                                                        FlashDocuments.hash(
                                                                getContentResolver(), uri)))
                                            throw new IOException(
                                                    "Destination copy checksum does not match");
                                        JSONObject record = manager.store.read(file + ".json");
                                        record.put(
                                                "comparison",
                                                "Selected provider copy matched SHA-256;"
                                                    + " peer/off-device location is user-verified");
                                        manager.store.write(file + ".json", record);
                                        return "Selected copy matches the complete encrypted"
                                                + " backup. This provider comparison does not"
                                                + " attest a Tailscale peer or prove the"
                                                + " provider is off-device.";
                                    },
                                    true,
                                    null));
        } else if (request == MODULE) importModule(uri);
        else if (request == RECOVER) {
            File source = recoverSource;
            if (source == null) {
                error("Recovery source expired; select it again");
                return;
            }
            attempt(
                    () ->
                            manager.start(
                                    "Exporting authenticated recovery files",
                                    p -> {
                                        FlashDocuments.directory(this, source, uri, p);
                                        return "Recovery contents exported and every destination"
                                                + " file checksum verified. Review manual"
                                                + " compatibility requirements before applying"
                                                + " them.";
                                    },
                                    true,
                                    null));
        }
    }

    private void recovered() {
        attempt(
                () -> {
                    File root = new File(manager.store.root, "recovered-files");
                    File[] files = root.listFiles(File::isDirectory);
                    if (files == null || files.length == 0) {
                        error("No extracted storage directories yet");
                        return;
                    }
                    String[] labels = new String[files.length];
                    for (int i = 0; i < files.length; i++) labels[i] = files[i].getName();
                    new AlertDialog.Builder(this)
                            .setTitle("Recovered storage directories")
                            .setItems(
                                    labels,
                                    (d, w) -> {
                                        recoverSource = files[w];
                                        pick(RECOVER, Intent.ACTION_OPEN_DOCUMENT_TREE);
                                    })
                            .setNegativeButton("Cancel", null)
                            .show();
                });
    }

    private void importModule(Uri uri) {
        if (manager.inventory == null) {
            error("Scan root modules first");
            return;
        }
        attempt(
                () ->
                        manager.start(
                                "Checking original module ZIP",
                                p -> {
                                    File root = new File(manager.store.root, "module-sources");
                                    FlashArchive.mkdir(root);
                                    File file = new File(root, UUID.randomUUID() + ".zip");
                                    try (InputStream in =
                                                    getContentResolver().openInputStream(uri);
                                            OutputStream out = new FileOutputStream(file)) {
                                        if (in == null)
                                            throw new IOException("Cannot read module ZIP");
                                        FlashArchive.copy(in, out, 2L * 1024 * 1024 * 1024, root);
                                    }
                                    JSONObject metadata = FlashModules.inspect(file);
                                    boolean match = false;
                                    for (JSONObject module : manager.inventory.modules)
                                        if (FlashModules.matches(module, metadata)) {
                                            match = true;
                                            break;
                                        }
                                    if (!match) {
                                        java.nio.file.Files.delete(file.toPath());
                                        throw new IOException(
                                                "No installed module has the exact ID, version and"
                                                        + " version code; newer versions are never"
                                                        + " substituted");
                                    }
                                    synchronized (extra) {
                                        extra.add(
                                                new FlashInventory.Item(
                                                        "zip:" + file.getName(),
                                                        "Original ZIP · "
                                                                + metadata.getString("name")
                                                                + " · "
                                                                + metadata.getString("version"),
                                                        "Root Modules",
                                                        "module_zip",
                                                        "",
                                                        metadata.getString("id"),
                                                        file.getAbsolutePath(),
                                                        file.length(),
                                                        metadata));
                                        saveExtras();
                                    }
                                    return "Exact original ZIP metadata matched. Select it in Root"
                                            + " Modules; installed-files recovery remains"
                                            + " separate.";
                                },
                                false,
                                null));
    }

    private void findOriginals() {
        if (manager.inventory == null) {
            error("Scan root modules first");
            return;
        }
        attempt(
                () ->
                        manager.start(
                                "Searching configured directories for original module ZIPs",
                                p -> {
                                    Set<String> directories =
                                            new HashSet<>(
                                                    getSharedPreferences("flash-options", 0)
                                                            .getStringSet(
                                                                    "module-directories",
                                                                    Collections.emptySet()));
                                    directories.add(
                                            android.os.Environment
                                                    .getExternalStoragePublicDirectory(
                                                            android.os.Environment
                                                                    .DIRECTORY_DOWNLOADS)
                                                    .getAbsolutePath());
                                    List<FlashInventory.Item> found =
                                            FlashOriginals.find(
                                                    this,
                                                    manager.inventory.modules,
                                                    directories,
                                                    p);
                                    synchronized (extra) {
                                        for (FlashInventory.Item item : found)
                                            if (extra.stream()
                                                    .noneMatch(old -> old.id.equals(item.id)))
                                                extra.add(item);
                                    }
                                    saveExtras();
                                    return found.size()
                                            + " exact-version original ZIP matches cached"
                                            + " privately. Select originals separately from"
                                            + " installed-files recovery snapshots.";
                                },
                                false,
                                null));
    }

    private void moduleDirectory() {
        EditText input = new EditText(this);
        input.setHint("/sdcard/RootModules");
        new AlertDialog.Builder(this)
                .setTitle("Add module ZIP search directory")
                .setView(input)
                .setPositiveButton(
                        "Add",
                        (d, w) ->
                                attempt(
                                        () -> {
                                            String path =
                                                    FlashEngine.storagePath(
                                                            input.getText().toString().trim());
                                            Set<String> directories =
                                                    new HashSet<>(
                                                            getSharedPreferences("flash-options", 0)
                                                                    .getStringSet(
                                                                            "module-directories",
                                                                            Collections
                                                                                    .emptySet()));
                                            directories.add(path);
                                            getSharedPreferences("flash-options", 0)
                                                    .edit()
                                                    .putStringSet("module-directories", directories)
                                                    .apply();
                                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void send(File file) {
        attempt(
                () -> {
                    if (file.length() > TransferRules.MAX_STAGING)
                        throw new IOException(
                                "This backup exceeds the existing 2 GiB transfer staging limit."
                                        + " Export to a local/provider destination instead.");
                    manager.start(
                            "Loading embedded Tailscale destinations",
                            p -> {
                                JSONArray targets = FileTransfers.get(this).targets();
                                runOnUiThread(
                                        () -> {
                                            if (!isFinishing() && !isDestroyed())
                                                chooseTargets(file, targets);
                                        });
                                return "Choose one or more eligible Tailscale peers. No file is"
                                        + " sent until Send selected.";
                            },
                            false,
                            null);
                });
    }

    private void chooseTargets(File file, JSONArray targets) {
        if (targets.length() == 0) {
            error(
                    "No eligible Taildrop destinations. Sign in using Vox's embedded Tailscale"
                            + " connection and check same-user file eligibility.");
            return;
        }
        String[] labels = new String[targets.length()];
        boolean[] checks = new boolean[targets.length()];
        Set<String> preferred =
                getSharedPreferences("flash-options", 0)
                        .getStringSet("preferred-peers", Collections.emptySet());
        for (int i = 0; i < labels.length; i++) {
            JSONObject peer = targets.optJSONObject(i);
            labels[i] =
                    peer.optString("name", peer.optString("id"))
                            + (peer.optBoolean("online") ? "" : " · availability unknown");
            checks[i] = preferred.contains(peer.optString("id"));
        }
        new AlertDialog.Builder(this)
                .setTitle("Tailscale backup destinations")
                .setMultiChoiceItems(labels, checks, (d, w, c) -> checks[w] = c)
                .setPositiveButton(
                        "Send selected",
                        (d, w) ->
                                attempt(
                                        () -> {
                                            List<JSONObject> chosen = new ArrayList<>();
                                            Set<String> remember = new HashSet<>();
                                            for (int i = 0; i < checks.length; i++)
                                                if (checks[i]) {
                                                    chosen.add(targets.getJSONObject(i));
                                                    remember.add(
                                                            targets.getJSONObject(i)
                                                                    .getString("id"));
                                                }
                                            if (chosen.isEmpty())
                                                throw new IOException(
                                                        "Select at least one destination");
                                            getSharedPreferences("flash-options", 0)
                                                    .edit()
                                                    .putStringSet("preferred-peers", remember)
                                                    .apply();
                                            manager.start(
                                                    "Preparing selected backup transfers",
                                                    p -> {
                                                        List<String> batches = new ArrayList<>();
                                                        FileTransfers transfers =
                                                                FileTransfers.get(this);
                                                        for (JSONObject peer : chosen) {
                                                            p.update(
                                                                    "Preparing encrypted backup"
                                                                            + " transfer");
                                                            String batch =
                                                                    transfers.createDraft(
                                                                            Collections
                                                                                    .singletonList(
                                                                                            FlashBackupProvider
                                                                                                    .uri(
                                                                                                            this,
                                                                                                            file)),
                                                                            Intent
                                                                                    .FLAG_GRANT_READ_URI_PERMISSION);
                                                            batches.add(batch);
                                                        }
                                                        runOnUiThread(
                                                                () -> {
                                                                    if (isFinishing()
                                                                            || isDestroyed()) {
                                                                        error(
                                                                                "Transfer drafts"
                                                                                    + " were"
                                                                                    + " retained;"
                                                                                    + " reopen file"
                                                                                    + " transfer"
                                                                                    + " history to"
                                                                                    + " continue.");
                                                                        return;
                                                                    }
                                                                    attempt(
                                                                            () -> {
                                                                                for (int i = 0;
                                                                                        i
                                                                                                < batches
                                                                                                        .size();
                                                                                        i++) {
                                                                                    JSONObject
                                                                                            peer =
                                                                                                    chosen
                                                                                                            .get(
                                                                                                                    i);
                                                                                    transfers
                                                                                            .selectAndSchedule(
                                                                                                    this,
                                                                                                    batches
                                                                                                            .get(
                                                                                                                    i),
                                                                                                    peer
                                                                                                            .getString(
                                                                                                                    "id"),
                                                                                                    peer
                                                                                                            .optString(
                                                                                                                    "name",
                                                                                                                    peer
                                                                                                                            .getString(
                                                                                                                                    "id")));
                                                                                }
                                                                                startActivity(
                                                                                        new Intent(
                                                                                                        this,
                                                                                                        TaildropShareActivity
                                                                                                                .class)
                                                                                                .setAction(
                                                                                                        FileTransfers
                                                                                                                .ACTION_HISTORY));
                                                                            });
                                                                });
                                                        return "Prepared "
                                                                + batches.size()
                                                                + " independent peer transfers."
                                                                + " Check transfer history for"
                                                                + " acceptance; compare destination"
                                                                + " checksums separately.";
                                                    },
                                                    false,
                                                    null);
                                        }))
                .setNegativeButton("Keep local", null)
                .show();
    }

    private void promptDestination() {
        if (prompting || manager.busy() || isFinishing()) return;
        attempt(
                () -> {
                    for (File file : manager.store.history()) {
                        JSONObject record = manager.store.read(file.getName() + ".json");
                        if (record.optBoolean("destinationPrompted")
                                || destinationOffered.contains(file.getName())) continue;
                        destinationOffered.add(file.getName());
                        prompting = true;
                        new AlertDialog.Builder(this)
                                .setTitle("Choose a Tailscale backup destination")
                                .setMessage(
                                        "A backup is complete locally. Choose an embedded Tailscale"
                                                + " peer now, even if you already exported another"
                                                + " local copy. Taildrop acceptance and destination"
                                                + " checksum verification are separate.\n"
                                                + file.getName())
                                .setCancelable(false)
                                .setPositiveButton(
                                        "Choose peer",
                                        (d, w) -> {
                                            prompting = false;
                                            recordPrompt(file, record);
                                            send(file);
                                        })
                                .setNeutralButton(
                                        "Export local copy",
                                        (d, w) -> {
                                            prompting = false;
                                            recordPrompt(file, record);
                                            exportFile = file.getName();
                                            startActivityForResult(
                                                    new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                                            .addCategory(Intent.CATEGORY_OPENABLE)
                                                            .setType("application/octet-stream")
                                                            .putExtra(
                                                                    Intent.EXTRA_TITLE,
                                                                    file.getName()),
                                                    EXPORT);
                                        })
                                .setNegativeButton(
                                        "Keep local; remind later",
                                        (d, w) -> {
                                            prompting = false;
                                        })
                                .show();
                        break;
                    }
                });
    }

    private void recordPrompt(File file, JSONObject record) {
        attempt(
                () ->
                        manager.store.write(
                                file.getName() + ".json", record.put("destinationPrompted", true)));
    }

    private void retention() {
        EditText value = new EditText(this);
        value.setInputType(InputType.TYPE_CLASS_NUMBER);
        value.setText(String.valueOf(getSharedPreferences("flash-options", 0).getInt("keep", 5)));
        new AlertDialog.Builder(this)
                .setTitle("Preferred number of local backups (advisory)")
                .setView(value)
                .setPositiveButton(
                        "Save",
                        (d, w) ->
                                attempt(
                                        () -> {
                                            int count =
                                                    Integer.parseInt(value.getText().toString());
                                            if (count < 1 || count > 1000)
                                                throw new IOException("Choose 1–1000");
                                            getSharedPreferences("flash-options", 0)
                                                    .edit()
                                                    .putInt("keep", count)
                                                    .apply();
                                            render();
                                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void loadExtras() throws Exception {
        JSONArray items = manager.store.read("sources.json").optJSONArray("items");
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            extra.add(
                    new FlashInventory.Item(
                            item.getString("id"),
                            item.getString("label"),
                            item.getString("category"),
                            item.getString("kind"),
                            "",
                            item.getString("part"),
                            item.getString("source"),
                            item.optLong("estimate", -1),
                            item.getJSONObject("metadata")));
        }
    }

    private void saveExtras() throws Exception {
        JSONArray items = new JSONArray();
        synchronized (extra) {
            for (FlashInventory.Item item : extra)
                items.put(
                        new JSONObject()
                                .put("id", item.id)
                                .put("label", item.label)
                                .put("category", item.category)
                                .put("kind", item.kind)
                                .put("part", item.part)
                                .put("source", item.source)
                                .put("estimate", item.estimate)
                                .put("metadata", item.metadata));
        }
        manager.store.write("sources.json", new JSONObject().put("items", items));
    }

    private void showReport(String title, String value) {
        ScrollView scroll = new ScrollView(this);
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextIsSelectable(true);
        text.setPadding(dp(16), dp(12), dp(16), dp(12));
        scroll.addView(text);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton("Close", null)
                .show();
    }

    private interface Action {
        void run() throws Exception;
    }

    private void attempt(Action action) {
        try {
            action.run();
        } catch (Exception e) {
            error(FlashEngine.failure(e));
        }
    }

    private void confirm(String title, String message, Runnable action) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Continue", (d, w) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void error(String message) {
        if (!isFinishing())
            new AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show();
    }

    private LinearLayout column() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        return panel;
    }

    private TextView text(LinearLayout panel, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(0xfff4f7f8);
        view.setPadding(0, dp(7), 0, dp(7));
        panel.addView(view);
        return view;
    }

    private Button button(LinearLayout panel, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> action.run());
        panel.addView(button);
        return button;
    }

    private interface Checked {
        void set(boolean value);
    }

    private CheckBox checkbox(LinearLayout panel, String label, boolean selected, Checked changed) {
        CheckBox view = new CheckBox(this);
        view.setText(label);
        view.setTextColor(0xfff4f7f8);
        view.setMinHeight(dp(48));
        view.setChecked(selected);
        view.setOnCheckedChangeListener((b, c) -> changed.set(c));
        panel.addView(view);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024d);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024d * 1024));
        return String.format(Locale.ROOT, "%.2f GiB", bytes / (1024d * 1024 * 1024));
    }
}
