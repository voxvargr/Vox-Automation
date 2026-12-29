package dev.voxvargr.automation;

import android.content.Context;
import android.content.pm.*;
import android.net.Uri;

import org.json.*;

import java.io.*;
import java.util.*;

final class FlashRestore {
    private FlashRestore() {}

    static JSONObject restore(
            Context context,
            File imported,
            JSONObject manifest,
            Set<String> selection,
            FlashArchive.Progress progress)
            throws Exception {
        FlashStore store = new FlashStore(context);
        if (store.read("restore-journal.json").optBoolean("pending"))
            throw new IOException(
                    "An interrupted private-data restore needs review; see the recovery journal"
                            + " before another restore");
        JSONObject target = FlashInventory.device(context),
                source = manifest.getJSONObject("device");
        JSONArray results = new JSONArray();
        JSONObject report =
                new JSONObject()
                        .put("time", System.currentTimeMillis())
                        .put("source", source)
                        .put("target", target)
                        .put("results", results);
        JSONArray components = manifest.getJSONArray("components");
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < components.length(); i++) {
            JSONObject component = components.getJSONObject(i);
            String id = component.getString("id");
            if (!id.matches("c[0-9]{6}")
                    || !seen.add(id)
                    || !component.getString("path").equals("payload/" + id))
                throw new IOException("Invalid component binding");
        }
        for (int i = 0; i < components.length(); i++) {
            FlashArchive.cancelled();
            JSONObject component = components.getJSONObject(i);
            String id = component.getString("id");
            if (!selection.contains(id)) {
                results.put(result(component, "skipped", "Not selected"));
                continue;
            }
            String kind = component.getString("kind"), state = "restored", detail;
            progress.update("Restoring " + component.optString("label"));
            try {
                if (!FlashPolicy.canRestore(component, source, target))
                    throw new IOException(
                            "This component requires a dedicated migration adapter or manual"
                                    + " recovery");
                File folder = new File(imported, component.getString("path"));
                if (kind.equals("portable")) {
                    SettingsTransfer.ImportResult settings =
                            SettingsTransfer.importSettings(
                                    context,
                                    Uri.fromFile(new File(folder, "settings.voxsettings.json")));
                    if (!settings.success) throw new IOException(settings.message);
                    detail =
                            settings.message
                                    + "; reauthorize Android access and review disabled feature"
                                    + " switches";
                } else if (kind.equals("apk")) {
                    install(context, folder, component);
                    detail =
                            "Package/version/signing identity checked after installation; Android"
                                    + " signing and downgrade checks retained";
                } else if (kind.equals("files")
                        || kind.equals("app_external")
                        || kind.equals("storage_all")
                        || kind.equals("vox_files")) {
                    File output = new File(store.root, "recovered-files/" + UUID.randomUUID());
                    FlashArchive.mkdir(output.getParentFile());
                    FlashTar.extract(new File(folder, "files.tar"), output);
                    detail =
                            "Extracted to private recovery storage: "
                                    + output.getName()
                                    + "; export from Files & Storage. Originals were preserved";
                } else if (kind.equals("app_data")) {
                    privateData(context, store, folder, component);
                    detail =
                            "Restored selected component with destination UID and restorecon. App"
                                    + " remains stopped; credentials may require sign-in";
                } else throw new IOException("Unsupported restore adapter");
                results.put(result(component, state, detail));
            } catch (InterruptedIOException cancelled) {
                throw cancelled;
            } catch (Exception failed) {
                results.put(result(component, "failed", FlashEngine.failure(failed)));
                if (store.read("restore-journal.json").optBoolean("pending")) {
                    report.put("interrupted", true);
                    break;
                }
            }
            store.write("last-restore.json", report);
        }
        report.put("verification", FlashVerification.run(context, manifest));
        store.write("last-restore.json", report);
        return report;
    }

    private static JSONObject result(JSONObject component, String status, String detail)
            throws Exception {
        return new JSONObject()
                .put("id", component.getString("id"))
                .put("label", component.optString("label"))
                .put("status", status)
                .put("detail", detail);
    }

    private static void install(Context context, File folder, JSONObject component)
            throws Exception {
        String pkg = FlashPolicy.packageName(component.getString("package"));
        if (pkg.equals(context.getPackageName()))
            throw new IOException(
                    "Updating the running restore application must use Android's installer after"
                            + " this operation");
        PackageInfo apk =
                context.getPackageManager()
                        .getPackageArchiveInfo(
                                new File(folder, "base.apk").getAbsolutePath(),
                                PackageManager.GET_SIGNING_CERTIFICATES);
        if (apk == null
                || !pkg.equals(apk.packageName)
                || apk.getLongVersionCode() != component.getLong("versionCode")
                || apk.applicationInfo.minSdkVersion > android.os.Build.VERSION.SDK_INT
                || !FlashInventory.packageMetadata(apk)
                        .getJSONArray("signatures")
                        .toString()
                        .equals(component.getJSONArray("signatures").toString()))
            throw new IOException("APK identity, SDK or signer mismatch");
        File[] apks = folder.listFiles(f -> f.getName().matches("base\\.apk|split-[0-9]+\\.apk"));
        if (apks == null || apks.length < 1 || apks.length > 256)
            throw new IOException("Invalid split APK set");
        // Stage in a unique shell-readable directory: PackageInstaller cannot read Vox private
        // storage.
        String temporary = "/data/local/tmp/vox-flash-" + UUID.randomUUID();
        StringBuilder setup = new StringBuilder("mkdir -m 700 " + FlashEngine.q(temporary));
        long total=0;
        for (File file : apks) {
            total=Math.addExact(total,file.length());String path=temporary+"/"+file.getName();
            setup.append("\ncp ").append(FlashEngine.q(file.getAbsolutePath())).append(' ').append(FlashEngine.q(path));
            setup.append("\nchmod 644 ").append(FlashEngine.q(path));
        }
        setup.append("\nchmod 755 ").append(FlashEngine.q(temporary)).append("\nrestorecon -RF ").append(FlashEngine.q(temporary));
        String boot=currentBootId(),session=null;boolean committed=false;
        try {
            FlashInventory.root(setup.toString(),60000);
            String created=FlashInventory.root("pm install-create -r --user "+(android.os.Process.myUid()/100000)+" -S "+total,30000);
            java.util.regex.Matcher match=java.util.regex.Pattern.compile("(?m)^Success: created install session \\[([0-9]{1,10})\\]\\s*$").matcher(created);
            if(!match.find())throw new IOException("Android did not return an unambiguous APK install session");session=match.group(1);if(match.find())throw new IOException("Android returned ambiguous APK install sessions");
            for(File file:apks)FlashInventory.root("pm install-write -S "+file.length()+" "+session+" "+FlashEngine.q(file.getName())+" "+FlashEngine.q(temporary+"/"+file.getName()),120000);
            String commit=FlashInventory.root("pm install-commit "+session,180000);
            if(!commit.equals("Success"))throw new IOException("Android did not confirm APK session commit");committed=true;
            PackageInfo actual = FlashEngine.installed(context, pkg);
            if (actual.getLongVersionCode() != component.getLong("versionCode")
                    || (actual.applicationInfo.splitSourceDirs == null
                                    ? 1
                                    : actual.applicationInfo.splitSourceDirs.length + 1)
                            != apks.length
                    || !FlashInventory.packageMetadata(actual)
                            .getJSONArray("signatures")
                            .toString()
                            .equals(component.getJSONArray("signatures").toString()))
                throw new IOException(
                        "Installation outcome could not be verified; inspect before retry");
        } catch(FlashInventory.RootCommandException uncertain){
            if(uncertain.uncertain)new FlashStore(context).write("restore-journal.json",new JSONObject().put("pending",true).put("operation","apk_install").put("uncertain",true).put("bootId",boot).put("package",pkg).put("versionCode",component.getLong("versionCode")).put("signatures",component.getJSONArray("signatures")));
            throw uncertain;
        } finally {
            if(session!=null&&!committed)try{FlashInventory.root("pm install-abandon "+session,15000);}catch(Exception ignored){}
            // This is a fixed prefix + local UUID, never a path supplied by a manifest.
            try {
                FlashInventory.root("rm -rf " + FlashEngine.q(temporary), 15000);
            } catch (Exception ignored) {
            }
        }
    }

    private static void privateData(
            Context context, FlashStore store, File folder, JSONObject component) throws Exception {
        String pkg = FlashPolicy.packageName(component.getString("package")),
                part = component.getString("part");
        if (pkg.equals("com.tailscale.ipn") || component.optBoolean("requiresMigrationAdapter"))
            throw new IOException(
                    "Identity-bearing or unaudited ecosystem data needs a dedicated migration"
                            + " adapter");
        if (!Arrays.asList("shared_prefs", "databases", "files").contains(part))
            throw new IOException("This private component cannot be migrated automatically");
        PackageInfo info = FlashEngine.installed(context, pkg);
        String ecosystem =
                FlashInventory.ecosystem(
                        pkg,
                        String.valueOf(
                                info.applicationInfo.loadLabel(context.getPackageManager())));
        if (ecosystem != null && ecosystem.contains("label match"))
            throw new IOException(
                    "This destination ecosystem application requires an audited migration adapter");
        FlashEngine.protect(context, info);
        if (info.getLongVersionCode() != component.getLong("versionCode")
                || !FlashInventory.packageMetadata(info)
                        .getJSONArray("signatures")
                        .toString()
                        .equals(component.getJSONArray("signatures").toString()))
            throw new IOException(
                    "Install the exact backed-up app version with its original signer before"
                            + " private-data restore");
        File staged = new File(store.staging, "restore-" + UUID.randomUUID());
        try {
            // Safe, unprivileged extraction completes before stopping or mutating the application.
            FlashTar.extract(new File(folder, "data.tar"), staged);
            FlashEngine.stop(info);
            String destination = FlashEngine.dataPath(info, part),
                    parent = new File(destination).getParent();
            String real = FlashInventory.root("readlink -f " + FlashEngine.q(parent), 15000);
            String expected = "/data/user/" + (android.os.Process.myUid() / 100000) + "/" + pkg;
            if (!real.equals(expected)
                    && !(android.os.Process.myUid() / 100000 == 0
                            && real.equals("/data/data/" + pkg)))
                throw new IOException("Destination package storage is not canonical");
            String suffix = UUID.randomUUID().toString(),
                    next = parent + "/.voxflash-new-" + suffix,
                    previous = parent + "/.voxflash-old-" + suffix;
            JSONObject journal =
                    new JSONObject()
                            .put("pending", true)
                            .put("package", pkg)
                            .put("part", part)
                            .put("destination", destination)
                            .put("previous", previous)
                            .put("next", next)
                            .put("uid", info.applicationInfo.uid)
                            .put("versionCode", info.getLongVersionCode())
                            .put(
                                    "signatures",
                                    FlashInventory.packageMetadata(info).getJSONArray("signatures"))
                            .put("fingerprint", android.os.Build.FINGERPRINT)
                            .put("bootId", currentBootId())
                            .put("created", System.currentTimeMillis());
            store.write("restore-journal.json", journal);
            String qd = FlashEngine.q(destination),
                    qn = FlashEngine.q(next),
                    qp = FlashEngine.q(previous);
            String uid = String.valueOf(info.applicationInfo.uid);
            String command =
                    "test ! -L "
                            + qd
                            + "\ntest ! -e "
                            + qn
                            + "\ntest ! -e "
                            + qp
                            + "\nmkdir -m 700 "
                            + qn
                            + "\ncp -R "
                            + FlashEngine.q(staged.getAbsolutePath() + "/.")
                            + " "
                            + qn
                            + "\nchown -R "
                            + uid
                            + ":"
                            + uid
                            + " "
                            + qn
                            + "\nchmod -R go-rwx "
                            + qn
                            + "\nif [ -e "
                            + qd
                            + " ]; then mv "
                            + qd
                            + " "
                            + qp
                            + "; fi"
                            + "\nmv "
                            + qn
                            + " "
                            + qd
                            + "\nrestorecon -RF "
                            + qd
                            + "\ntest \"$(stat -c %u "
                            + qd
                            + ")\" = "
                            + uid;
            try {
                FlashInventory.root(command, 120000);
            } catch (FlashInventory.RootCommandException uncertain) {
                journal.put("uncertain", uncertain.uncertain);
                store.write("restore-journal.json", journal);
                throw uncertain;
            }
            FlashEngine.stopped(info);
            journal.put("pending", false)
                    .put("status", "restored; before-image retained in application directory");
            store.write("restore-journal.json", journal);
        } finally {
            FlashArchive.remove(staged);
        }
    }

    static String rollback(Context context) throws Exception {
        FlashStore store = new FlashStore(context);
        JSONObject journal = store.read("restore-journal.json");
        if (!journal.optBoolean("pending"))
            throw new IOException("No interrupted private-data restore needs rollback");
        if (journal.optBoolean("uncertain")) {
            String oldBoot = journal.optString("bootId");
            if (oldBoot.isEmpty() || oldBoot.equals(currentBootId()))
                throw new IOException(
                        "The previous root command may still be active. Restart the device before"
                            + " rollback; existing data and before-images are retained");
        }
        if(journal.optString("operation").equals("apk_install")){
            String status;boolean verified=false;
            try{PackageInfo actual=FlashEngine.installed(context,journal.getString("package"));verified=actual.getLongVersionCode()==journal.getLong("versionCode") && FlashInventory.packageMetadata(actual).getJSONArray("signatures").toString().equals(journal.getJSONArray("signatures").toString());
                status=verified?"After restart: expected app version and signer are installed. Review permissions and functionality.":"After restart: installed app differs from the backup; select its APK for a fresh restore attempt.";
            }catch(PackageManager.NameNotFoundException missing){status="After restart: app is not installed; select its APK for a fresh restore attempt.";}
            journal.put("pending",false).put("verified",verified).put("status",status);store.write("restore-journal.json",journal);return status;
        }
        PackageInfo info = FlashEngine.installed(context, journal.getString("package"));
        FlashEngine.protect(context, info);
        String part = journal.getString("part");
        if (!Arrays.asList("shared_prefs", "databases", "files").contains(part)
                || info.applicationInfo.uid != journal.getInt("uid")
                || info.getLongVersionCode() != journal.getLong("versionCode")
                || !FlashInventory.packageMetadata(info)
                        .getJSONArray("signatures")
                        .toString()
                        .equals(journal.getJSONArray("signatures").toString())
                || !android.os.Build.FINGERPRINT.equals(journal.getString("fingerprint")))
            throw new IOException("Recovery destination changed; manual inspection required");
        String destination = FlashEngine.dataPath(info, part),
                parent = new File(destination).getParent();
        if (!destination.equals(journal.getString("destination")))
            throw new IOException("Recovery path mismatch");
        String previous = journal.getString("previous");
        if (!previous.matches(
                java.util.regex.Pattern.quote(parent + "/.voxflash-old-") + "[a-f0-9-]{36}"))
            throw new IOException("Invalid recovery before-image path");
        FlashEngine.stop(info);
        String current = parent + "/.voxflash-failed-" + UUID.randomUUID();
        FlashInventory.root(
                "test -d "
                        + FlashEngine.q(previous)
                        + "\ntest ! -L "
                        + FlashEngine.q(previous)
                        + "\ntest ! -L "
                        + FlashEngine.q(destination)
                        + "\nif [ -e "
                        + FlashEngine.q(destination)
                        + " ]; then mv "
                        + FlashEngine.q(destination)
                        + " "
                        + FlashEngine.q(current)
                        + "; fi"
                        + "\nmv "
                        + FlashEngine.q(previous)
                        + " "
                        + FlashEngine.q(destination)
                        + "\nrestorecon -RF "
                        + FlashEngine.q(destination),
                120000);
        journal.put("pending", false)
                .put(
                        "status",
                        "Before-image restored; uncertain replacement retained at " + current);
        store.write("restore-journal.json", journal);
        return "Before-image restored with destination SELinux relabeling. App remains stopped."
                + " Inspect retained replacement before removing it.";
    }

    private static String currentBootId() throws Exception {
        String id = FlashInventory.root("cat /proc/sys/kernel/random/boot_id", 15000);
        if (!id.matches("[a-fA-F0-9-]{36}"))
            throw new IOException(
                    "Cannot establish the current boot identity for interrupted-restore recovery");
        return id;
    }
}
