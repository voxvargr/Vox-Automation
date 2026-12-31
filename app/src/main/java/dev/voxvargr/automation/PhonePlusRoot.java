package dev.voxvargr.automation;

import static dev.voxvargr.automation.PhonePlusHealth.*;
import dev.voxvargr.automation.PhonePlusHealth.Module;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Only fixed inputs enter su. Never persist or display raw root output. */
final class PhonePlusRoot {
    private static final String HELPER = "11d9c707d88740a6144f3ed050a133a7824a8933259b2f5f533a9c05d2042b40";
    private static final String PROPERTIES = "4f6c35e8fdd1711ade86aaea5ac9f2dc89de783d4d1f043086ceb3f38eadb01e";

    // The trailing dot preserves the exact final newlines for hashing. Run only
    // these same in-memory bytes, never reopen a checked pathname for execution.
    static String command(boolean activate) {
        return """
                PATH=/system/bin:/system_ext/bin:/vendor/bin
                export PATH
                [ "$(id -u)" = 0 ] || { echo no_root; exit 1; }
                [ "$(am get-current-user 2>&1)" = 0 ] || { echo wrong_user; exit 1; }
                m=/data/adb/modules/vox_phoneplus_live
                a=/data/adb/metamodule
                p=/system/app/VoxPhonePlus/VoxPhonePlus.apk
                t=/system/app/VoxPhoneTranscriber/VoxPhoneTranscriber.apk
                digest() {
                    line=$(sha256sum "$1" 2>/dev/null) || return 1
                    [ "${line%% *}" = "$2" ]
                }
                pair() {
                    if [ ! -x "$1/system/app" ]; then echo UNKNOWN
                    elif [ ! -f "$1$p" ] || [ ! -f "$1$t" ]; then echo NO
                    elif [ ! -r "$1$p" ] || [ ! -r "$1$t" ]; then echo UNKNOWN
                    elif digest "$1$p" @PHONE@ && digest "$1$t" @TRANSCRIBER@; then echo YES
                    else echo NO; fi
                }
                holder() {
                    value=$(cmd role get-role-holders --user 0 "android.app.role.$1" 2>&1) || { echo UNKNOWN; return; }
                    case "$value" in
                        app.plusos.phone) echo PHONE_PLUS ;;
                        '') echo EMPTY ;;
                        *[!a-zA-Z0-9_.]*|.*|*.|*..*) echo UNKNOWN ;;
                        *.*) echo OTHER ;;
                        *) echo UNKNOWN ;;
                    esac
                }
                if [ ! -x /data/adb/modules ]; then module=UNKNOWN
                elif [ -e "$m/remove" ]; then module=REMOVING
                elif [ -e "$m/disable" ]; then module=DISABLED
                elif [ -e "$m/update" ] || [ -d /data/adb/modules_update/vox_phoneplus_live ]; then module=STAGED
                elif [ ! -d "$m" ]; then module=MISSING
                elif [ -e "$m/skip_mount" ]; then module=SKIPPED
                elif digest "$m/module.prop" @PROP@ && [ -f "$m/phoneplus.sh" ] && [ ! -L "$m/phoneplus.sh" ] &&
                    [ "$(stat -c %s "$m/phoneplus.sh")" = 8579 ] &&
                    helper=$(cat "$m/phoneplus.sh" && printf .) &&
                    h=$(printf '%s' "${helper%.}" | sha256sum) && [ "${h%% *}" = @HELPER@ ]; then module=OK
                else module=CHANGED; fi
                image=UNKNOWN
                if [ ! -x /data/adb ]; then meta=UNKNOWN
                elif [ ! -d "$a" ]; then meta=MISSING
                elif [ -e "$a/disable" ]; then meta=DISABLED
                elif [ -e "$a/remove" ] || [ -e "$a/update" ]; then meta=PENDING
                elif [ ! -r "$a/module.prop" ]; then meta=UNKNOWN
                elif grep -qx 'id=meta-overlayfsx' "$a/module.prop"; then
                    meta=OVERLAY_FS_X
                    if [ -d /data/adb/modules_update/meta-overlayfsx ]; then meta=PENDING
                    elif [ -r /proc/self/mountinfo ]; then
                        target=$(readlink -f "$a/mnt")
                        if grep -Fq " /data/adb/metamodule/mnt " /proc/self/mountinfo ||
                            { [ -n "$target" ] && grep -Fq " $target " /proc/self/mountinfo; }; then image=YES
                        else image=NO; fi
                    fi
                else meta=OTHER; fi
                payload=$(pair "$m")
                if [ "$module" = OK ] && [ ! -d "$m/system/app" ]; then payload=NO; fi
                live=$(pair '')
                init=$(pair /proc/1/root)
                echo module=$module
                echo meta=$meta
                echo image=$image
                echo payload=$payload
                echo live=$live
                echo init=$init
                d=$(holder DIALER)
                s=$(holder CALL_SCREENING)
                echo dialer=$d
                echo screening=$s
                run_helper() { /system/bin/sh -c "${helper%.}" "$m/phoneplus.sh" "$1"; }
                if [ "$module" = OK ] && [ "$payload" = YES ]; then
                    result=$(run_helper check 2>&1)
                    rc=$?
                    printf '%s\\n' "$result"
                    echo checked=$rc
                    @ACTION@
                fi
                echo done=1
                """.replace("@PROP@", PROPERTIES).replace("@HELPER@", HELPER)
                .replace("@PHONE@", PHONE_HASH).replace("@TRANSCRIBER@", TRANSCRIBER_HASH)
                .replace("@ACTION@", activate ? """
                    if [ "$live" = YES ] && [ "$init" != NO ] &&
                       [ "$(getprop ro.build.version.sdk)" = 37 ] &&
                       { [ "$meta" = OTHER ] || { [ "$meta" = OVERLAY_FS_X ] && [ "$image" = YES ]; }; } &&
                       [ "$d" = PHONE_PLUS ] && [ "$s" = PHONE_PLUS ] &&
                       [ "$rc" = 1 ] && printf '%s\\n' "$result" | grep -Fxq '! Incomplete permissions. Keep Google Phone available.' &&
                       [ ! -e "$m/disable" ] && [ ! -e "$m/remove" ] && [ ! -e "$m/update" ] &&
                       [ ! -e "$m/skip_mount" ] && [ ! -d /data/adb/modules_update/vox_phoneplus_live ]; then
                        run_helper activate >/dev/null 2>&1
                        echo activated=$?
                    fi
                """ : ":");
    }

    static void inspect(PhonePlusHealth state) {
        parse(state, new RootShell().run(command(false), 20000));
    }

    static boolean activate() {
        RootShell.ShellResult result = new RootShell().run(command(true), 35000);
        return result.success && result.output.endsWith("activated=0\ndone=1\n");
    }

    static void parse(PhonePlusHealth state, RootShell.ShellResult result) {
        String output = result.output;
        if (!result.success || !output.endsWith("done=1\n")) {
            String lower = output.toLowerCase(Locale.ROOT);
            if (output.startsWith("Unable to start su:")) state.root = Root.UNAVAILABLE;
            else if (output.trim().equals("wrong_user")) state.root = Root.WRONG_USER;
            else if (lower.contains("denied") || lower.contains("not allowed") || lower.contains("no_root"))
                state.root = Root.DENIED;
            else state.root = Root.INCOMPLETE;
            return;
        }
        Map<String, String> fields = new HashMap<>();
        int known = 0, missing = 0, count = -1;
        boolean pair = false, bind = false, incomplete = false;
        for (String line : output.split("\n")) {
            int separator = line.indexOf('=');
            if (separator > 0 && fields.put(line.substring(0, separator), line.substring(separator + 1)) != null) return;
            if (line.equals("- 2/2 system apps verified")) pair = true;
            if (line.equals("  [OK] Phone+ has the Transcriber binding permission")) bind = true;
            if (line.equals("! Incomplete permissions. Keep Google Phone available.")) incomplete = true;
            if (line.matches("- [0-3]/3 call audio grants verified")) count = line.charAt(2) - '0';
            for (int i = 0; i < GRANTS.length; i++) {
                boolean absent = line.equals("  [missing or unconfirmed] " + GRANTS[i]);
                if (absent || line.equals("  [OK] " + GRANTS[i])) {
                    if ((known & (1 << i)) != 0) return;
                    known |= 1 << i;
                    if (absent) missing |= 1 << i;
                }
            }
        }
        try {
            state.module = Module.valueOf(fields.get("module"));
            state.meta = Meta.valueOf(fields.get("meta"));
            state.image = Check.valueOf(fields.get("image"));
            state.payload = Check.valueOf(fields.get("payload"));
            state.live = Check.valueOf(fields.get("live"));
            state.initLive = Check.valueOf(fields.get("init"));
            state.dialer = Role.valueOf(fields.get("dialer"));
            state.screening = Role.valueOf(fields.get("screening"));
            state.root = Root.OK;
            state.helperPair = pair;
            state.helperBind = bind;
            state.helperMissing = missing;
            state.helperComplete = known == 7 && count == 3 - Integer.bitCount(missing)
                    && (missing == 0 ? "0".equals(fields.get("checked"))
                    : incomplete && "1".equals(fields.get("checked")));
        } catch (RuntimeException malformed) {
            state.root = Root.INCOMPLETE;
        }
    }
}
