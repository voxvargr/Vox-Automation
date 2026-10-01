package dev.voxvargr.automation;

/** Pump-only reconciliation; never changes fan, LEDs, vendor settings, or sleep policy. */
final class IdlePumpRepair {
    static final String SKIPPED = "vox-idle-pump-skipped";
    static final String OK = "vox-idle-pump-ok";
    static final String REPAIRED = "vox-idle-pump-repaired";

    private IdlePumpRepair() {
    }

    static boolean shouldCheck(boolean redMagicEnabled, boolean coolingEnabled,
            boolean keepPumpOnLow, boolean charging, boolean boosting, int requestedLevel) {
        return redMagicEnabled && coolingEnabled && keepPumpOnLow
                && !charging && !boosting && requestedLevel == 0;
    }

    static String command(int minimumSpeed) {
        if (minimumSpeed < 1 || minimumSpeed > 100) {
            throw new IllegalArgumentException("Invalid pump minimum speed");
        }
        // Read, validate, repair only a mismatch, then read back in one root command.
        // Unknown state fails closed: never guess from preferences or failed reads.
        return "PUMP_ENABLE=/proc/driver/micropump/enable; "
                + "PUMP_SPEED=/proc/driver/micropump/speed; "
                + "read_pump() { "
                + "ENABLED=$(cat \"$PUMP_ENABLE\" 2>/dev/null) || return 1; "
                + "SPEED=$(cat \"$PUMP_SPEED\" 2>/dev/null) || return 1; "
                + "case \"$ENABLED\" in 0|1) ;; *) return 1 ;; esac; "
                + "case \"$SPEED\" in ''|*[!0-9]*) return 1 ;; esac; "
                + "[ \"${#SPEED}\" -le 3 ] && [ \"$SPEED\" -le 100 ]; "
                + "}; "
                + "read_pump || { echo 'pump state unavailable or invalid' >&2; exit 1; }; "
                + "if [ \"$ENABLED\" = 1 ] && [ \"$SPEED\" -ge " + minimumSpeed + " ]; then "
                + "echo " + OK + "; exit 0; fi; "
                + "if [ \"$SPEED\" -lt " + minimumSpeed + " ]; then "
                + "echo " + minimumSpeed + " > \"$PUMP_SPEED\" || exit 1; fi; "
                + "if [ \"$ENABLED\" = 0 ]; then echo 1 > \"$PUMP_ENABLE\" || exit 1; fi; "
                + "read_pump || { echo 'pump readback failed' >&2; exit 1; }; "
                + "[ \"$ENABLED\" = 1 ] && [ \"$SPEED\" -ge " + minimumSpeed + " ] "
                + "|| { echo 'pump repair did not persist' >&2; exit 1; }; "
                + "echo " + REPAIRED + "; ";
    }
}
