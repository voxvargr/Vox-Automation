package dev.voxvargr.automation;

import static dev.voxvargr.automation.PhonePlusHealth.*;

import android.Manifest;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import android.os.UserManager;

import java.io.File;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

final class PhonePlusProbe {
    private static final String BIND = TRANSCRIBER + ".permission.BIND_TRANSCRIBER";
    private static final String SERVICE = "com.android.dialer.transcriber.TranscriberService";

    static PhonePlusHealth read(Context context, boolean rootAllowed) {
        PhonePlusHealth h = new PhonePlusHealth();
        PackageManager pm = context.getPackageManager();
        boolean owner = context.getSystemService(UserManager.class).isSystemUser();
        h.compatible = owner && Build.VERSION.SDK_INT == 37
                && Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains("arm64-v8a");
        h.phone = inspect(pm, PHONE, 2900018, PHONE_HASH);
        h.transcriber = inspect(pm, TRANSCRIBER, 39, TRANSCRIBER_HASH);
        h.ai = provider(context);
        if (h.phone == App.EXACT) {
            h.phoneMic = permission(pm, PHONE, Manifest.permission.RECORD_AUDIO);
            h.missing = 0;
            for (int i = 0; i < GRANTS.length; i++) {
                Check grant = permission(pm, PHONE, "android.permission." + GRANTS[i]);
                if (grant == Check.UNKNOWN) { h.missing = -1; break; }
                if (grant == Check.NO) h.missing |= 1 << i;
            }
        }
        if (h.transcriber == App.EXACT)
            h.mic = permission(pm, TRANSCRIBER, Manifest.permission.RECORD_AUDIO);
        if (h.phone == App.EXACT && h.transcriber == App.EXACT) h.binding = binding(pm);
        if (!owner) h.root = Root.WRONG_USER;
        else if (!rootAllowed) h.root = Root.PAUSED;
        else {
            PhonePlusRoot.inspect(h);
            // Some builds return successful empty output even for a non-existent role.
            RoleManager roles = context.getSystemService(RoleManager.class);
            if (!available(roles, RoleManager.ROLE_DIALER)) h.dialer = Role.UNKNOWN;
            if (!available(roles, RoleManager.ROLE_CALL_SCREENING)) h.screening = Role.UNKNOWN;
        }
        return h;
    }

    private static boolean available(RoleManager roles, String role) {
        try { return roles != null && roles.isRoleAvailable(role); }
        catch (RuntimeException denied) { return false; }
    }

    static App inspect(PackageManager pm, String name, long expected, String sha) {
        try {
            PackageInfo pkg = pm.getPackageInfo(name,
                    PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.MATCH_DISABLED_COMPONENTS);
            ApplicationInfo info = pkg.applicationInfo;
            if (info == null || pkg.signingInfo == null) return App.UNKNOWN;
            Signature[] signers = pkg.signingInfo.getApkContentsSigners();
            if (signers == null || signers.length != 1) return App.SIGNER;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray());
            StringBuilder signer = new StringBuilder();
            for (byte b : digest) signer.append(String.format(Locale.ROOT, "%02x", b & 255));
            if (!SIGNER.contentEquals(signer)) return App.SIGNER;
            if (pkg.getLongVersionCode() != expected) return App.VERSION;
            if (!info.enabled || (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return App.DISABLED;
            if (info.splitSourceDirs != null && info.splitSourceDirs.length > 0
                    || !sha.equals(FlashArchive.hash(new File(info.sourceDir)))) return App.BYTES;
            return (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0 ? App.EXACT : App.USER;
        } catch (PackageManager.NameNotFoundException absent) {
            return App.ABSENT;
        } catch (Exception inaccessible) {
            return App.UNKNOWN;
        }
    }

    private static Provider provider(Context context) {
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    PlusAiAndroidBackend.PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS);
            if (!info.enabled || (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) return Provider.DISABLED;
        } catch (PackageManager.NameNotFoundException absent) {
            return Provider.MISSING;
        } catch (RuntimeException denied) {
            return Provider.UNKNOWN;
        }
        try {
            PlusAiAndroidBackend.trusted(context); // Package metadata only, no Binder/model operation.
            return Provider.READY;
        } catch (Exception unsupported) {
            return Provider.UNSUPPORTED;
        }
    }

    private static Check binding(PackageManager pm) {
        try {
            ServiceInfo service = pm.getServiceInfo(new ComponentName(TRANSCRIBER, SERVICE), 0);
            PermissionInfo permission = pm.getPermissionInfo(BIND, 0);
            if (!service.exported || !service.enabled || !BIND.equals(service.permission)
                    || !TRANSCRIBER.equals(permission.packageName)
                    || permission.getProtection() != PermissionInfo.PROTECTION_SIGNATURE
                    || pm.checkSignatures(PHONE, TRANSCRIBER) != PackageManager.SIGNATURE_MATCH)
                return Check.NO;
            return permission(pm, PHONE, BIND);
        } catch (PackageManager.NameNotFoundException absent) {
            return Check.NO;
        } catch (RuntimeException denied) {
            return Check.UNKNOWN;
        }
    }

    private static Check permission(PackageManager pm, String pkg, String permission) {
        try {
            return pm.checkPermission(permission, pkg) == PackageManager.PERMISSION_GRANTED
                    ? Check.YES : Check.NO;
        } catch (RuntimeException restricted) {
            return Check.UNKNOWN;
        }
    }
}
