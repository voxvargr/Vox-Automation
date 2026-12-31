package dev.voxvargr.automation;

import java.util.ArrayList;
import java.util.List;

/** Current observations only. Unknown evidence can never authorize activation. */
final class PhonePlusHealth {
    static final String PHONE = "app.plusos.phone", TRANSCRIBER = PHONE + ".transcriber";
    static final String MODULE = "vox_phoneplus_live";
    static final String SIGNER = "277852f1b941aaad54950c053dbf53a58133db8319fffe7e0ebb64c991815bc5";
    static final String PHONE_HASH = "a50129c94cad7f98a0dbe0953b354af5bcb04f6b167cc5ab5fa8d4ad3ef68706";
    static final String TRANSCRIBER_HASH = "5ba11e0e8e239d3e41264452fd46330b0c35c24b7ae0982e54402c28586d2b3d";
    static final String[] GRANTS = {"CAPTURE_AUDIO_OUTPUT", "MODIFY_AUDIO_ROUTING", "MODIFY_PHONE_STATE"};

    enum App {
        EXACT("enabled system app, version, signer and APK verified"), ABSENT("missing for this user"),
        DISABLED("disabled or suspended"), USER("installed without system status"),
        SIGNER("incompatible signer"), VERSION("different version"), BYTES("different APK or splits"),
        UNKNOWN("could not verify");
        final String label;
        App(String label) { this.label = label; }
    }
    enum Role { PHONE_PLUS, OTHER, EMPTY, UNKNOWN }
    enum Check { YES, NO, UNKNOWN }
    enum Root { OK, DENIED, UNAVAILABLE, INCOMPLETE, PAUSED, WRONG_USER }
    enum Module { OK, MISSING, DISABLED, REMOVING, STAGED, SKIPPED, CHANGED, UNKNOWN }
    enum Meta { OVERLAY_FS_X, OTHER, MISSING, DISABLED, PENDING, UNKNOWN }
    enum Provider { READY, MISSING, DISABLED, UNSUPPORTED, UNKNOWN }

    App phone = App.UNKNOWN, transcriber = App.UNKNOWN;
    Provider ai = Provider.UNKNOWN;
    Role dialer = Role.UNKNOWN, screening = Role.UNKNOWN;
    Check binding = Check.UNKNOWN, mic = Check.UNKNOWN, phoneMic = Check.UNKNOWN;
    Check payload = Check.UNKNOWN, live = Check.UNKNOWN, initLive = Check.UNKNOWN, image = Check.UNKNOWN;
    Root root = Root.INCOMPLETE;
    Module module = Module.UNKNOWN;
    Meta meta = Meta.UNKNOWN;
    boolean compatible, helperPair, helperBind, helperComplete;
    int missing = -1, helperMissing = -1;

    boolean grantsVerified() {
        return phone == App.EXACT && transcriber == App.EXACT && binding == Check.YES
                && missing == 0 && root == Root.OK && helperPair && helperBind
                && helperComplete && helperMissing == 0;
    }

    boolean canRepair() {
        return compatible && phone == App.EXACT && transcriber == App.EXACT
                && root == Root.OK && module == Module.OK && payload == Check.YES
                && live == Check.YES && initLive != Check.NO && meta != Meta.DISABLED
                && meta != Meta.PENDING && meta != Meta.MISSING && meta != Meta.UNKNOWN
                && (meta != Meta.OVERLAY_FS_X || image == Check.YES)
                && dialer == Role.PHONE_PLUS && screening == Role.PHONE_PLUS
                && binding == Check.YES && helperPair && helperBind && helperComplete
                && missing > 0 && missing <= 7 && missing == helperMissing;
    }

    boolean retry() {
        if (!compatible || phone == App.DISABLED || transcriber == App.DISABLED
                || module == Module.DISABLED || module == Module.REMOVING
                || module == Module.STAGED || module == Module.SKIPPED
                || meta == Meta.PENDING || meta == Meta.DISABLED) return false;
        return phone == App.ABSENT || transcriber == App.ABSENT
                || (root == Root.OK && (live != Check.YES || module == Module.MISSING
                || meta == Meta.MISSING || (meta == Meta.OVERLAY_FS_X && image != Check.YES)));
    }

    boolean differentViews() {
        return live != Check.UNKNOWN && initLive != Check.UNKNOWN && live != initLive;
    }

    String issue() {
        if (module == Module.REMOVING) return "Module removal pending";
        if (module == Module.DISABLED) return "Phone+ module disabled";
        if (module == Module.STAGED || meta == Meta.PENDING) return "Root changes pending";
        if (module == Module.SKIPPED) return "Phone+ mount skipped";
        if (meta == Meta.DISABLED) return "Metamodule disabled";
        if (module == Module.CHANGED || payload == Check.NO) return "Check module integrity";
        if (differentViews()) return "Mount views disagree";
        if (module == Module.MISSING) return "Phone+ module not visible";
        if (payload == Check.YES && live == Check.NO) return "Phone+ files not live";
        if (phone != App.EXACT) return "Phone+ " + phone.label;
        if (transcriber != App.EXACT) return "Transcriber " + transcriber.label;
        if (binding == Check.NO) return "Transcriber binding unavailable";
        if (missing > 0) return "Call permissions missing";
        if (mic == Check.NO || phoneMic == Check.NO) return "Microphone permission needed";
        if (root != Root.OK) return "Root check incomplete";
        if (dialer == Role.UNKNOWN || screening == Role.UNKNOWN) return "Default apps unverified";
        if (dialer != Role.PHONE_PLUS || screening != Role.PHONE_PLUS) return "Review default apps";
        if (meta == Meta.OVERLAY_FS_X && image != Check.YES) return "Check OverlayFSx mount";
        if (!grantsVerified() || !compatible || mic != Check.YES || phoneMic != Check.YES
                || module != Module.OK || payload != Check.YES || live != Check.YES
                || meta == Meta.MISSING || meta == Meta.UNKNOWN) return "Setup partly verified";
        return "";
    }

    String report() {
        List<String> rows = new ArrayList<>();
        if (!compatible) rows.add("The 0.2.0 installer requires Android 17, arm64 and the unlocked owner profile. No activation here.");
        rows.add("Phone+ · " + phone.label);
        rows.add("Transcriber · " + transcriber.label);
        if (phone == App.DISABLED || transcriber == App.DISABLED)
            rows.add("Keep an intentional disable. Otherwise use App info to enable it.");
        if (incompatible(phone) || incompatible(transcriber))
            rows.add("Stop before flashing. Verify the installed versions and publisher. Keep existing apps and data.");
        rows.add("Default phone · " + role(dialer) + "\nCaller ID & spam · " + role(screening));
        if (dialer != Role.PHONE_PLUS || screening != Role.PHONE_PLUS)
            rows.add("Review Android Default apps. Choose Phone+ only if intended.");
        rows.add("Binding service and permission · " + check(binding));
        if (binding == Check.NO)
            rows.add("Check that both system apps came from the same signed installer. Run the module check before using Phone+.");
        rows.add("Call permissions · " + permissions());
        if (missing > 0) rows.add(canRepair() ? "Eligible for a verified grant repair."
                : "Resolve any installation or role issues first. Use only a verified module Action.");
        rows.add("Microphone grants · Phone+ " + check(phoneMic) + ", Transcriber " + check(mic));
        if (mic != Check.YES || phoneMic != Check.YES)
            rows.add("In Phone+ open Settings → Call screening → Setup. Check the microphone rows and use Fix if needed.");
        rows.add("Root · " + switch (root) {
            case OK -> "confirmed in this check";
            case DENIED -> "denied. Review Vox access in the root manager, then check again.";
            case PAUSED -> "automatic requests paused. Use Check now to retry.";
            case WRONG_USER -> "switch to the unlocked owner profile";
            case UNAVAILABLE -> "su not available. Check the manager after a root update.";
            case INCOMPLETE -> "timed out or inconclusive. Check root access manually.";
        });
        if (root == Root.OK) {
            rows.add("Module · " + switch (module) {
                case OK -> "original 0.2.0 helper and metadata verified";
                case MISSING -> "not visible here. Check the manager and mounting before reinstalling.";
                case STAGED -> "update staged. After a successful install, reboot once, unlock and recheck.";
                case REMOVING -> "pending removal. Review this choice in the manager before rebooting.";
                case DISABLED -> "disabled. If unintended, enable only Phone+ in the manager, reboot once and recheck.";
                case SKIPPED -> "skip_mount set on Phone+. Review this installation in the manager.";
                case CHANGED -> "unexpected version, metadata or helper. Do not run an unverified Action.";
                case UNKNOWN -> "could not inspect the module directory";
            });
            rows.add("Original APK pair · module " + check(payload) + ", live system " + check(live)
                    + ", PID 1 view " + check(initLive));
            rows.add("Metamodule · " + switch (meta) {
                case OVERLAY_FS_X -> "OverlayFSx. Image mount visible here · " + check(image);
                case DISABLED -> "disabled. Review its impact on all modules with your root manager.";
                case PENDING -> "update or removal pending. Review before reboot.";
                case MISSING -> "not visible. Check the mount provider your root manager uses.";
                case OTHER -> "different provider. Check its mount status in the manager.";
                case UNKNOWN -> "could not verify";
            });
            if (differentViews() || live != Check.YES || (meta == Meta.OVERLAY_FS_X && image != Check.YES))
                rows.add("Mount namespaces can differ. Check the current boot in the manager before any reinstall. This does not prove image loss. Leave shared mounts intact.");
            if (module == Module.CHANGED || module == Module.MISSING || payload == Check.NO)
                rows.add("If the installation is damaged, preserve call data first. Use only the verified matching original in a compatible manager.");
            rows.add("Module check · " + (grantsVerified() ? "pair, binding and 3/3 grants verified"
                    : canRepair() ? "missing grants confirmed" : "incomplete or inconsistent"));
        }
        rows.add("Separate +PLUS AI · " + switch (ai) {
            case READY -> "publisher and service verified";
            case DISABLED -> "disabled";
            case MISSING -> "not installed";
            case UNSUPPORTED -> "unsupported version, publisher or service";
            case UNKNOWN -> "unknown";
        } + ". No model test.");
        return String.join("\n\n", rows);
    }

    private static boolean incompatible(App app) {
        return app == App.SIGNER || app == App.VERSION || app == App.BYTES || app == App.USER;
    }

    private String permissions() {
        if (missing < 0) return "unknown";
        if (missing == 0) return "3/3 granted";
        List<String> names = new ArrayList<>();
        for (int i = 0; i < GRANTS.length; i++) if ((missing & (1 << i)) != 0) names.add(GRANTS[i]);
        return "missing " + String.join(", ", names);
    }

    private static String role(Role role) {
        return switch (role) {
            case UNKNOWN -> "unknown or restricted";
            case OTHER -> "another app";
            case EMPTY -> "unassigned";
            case PHONE_PLUS -> "Phone+";
        };
    }

    private static String check(Check check) {
        return switch (check) { case YES -> "yes"; case NO -> "no"; case UNKNOWN -> "unknown"; };
    }
}
