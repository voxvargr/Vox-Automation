package dev.voxvargr.automation;

/** Dependency-free JVM entry point used by test_idle_pump_repair.py. */
public final class IdlePumpRepairHarness {
    public static void main(String[] args) {
        if (args.length == 1 && "policy".equals(args[0])) {
            int checked = 0;
            for (int flags = 0; flags < 32; flags++) {
                for (int level = -1; level <= 5; level++) {
                    boolean actual = IdlePumpRepair.shouldCheck(
                            (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0,
                            (flags & 8) != 0, (flags & 16) != 0, level);
                    // Only all three controls on, unplugged, no boost, and idle qualify.
                    boolean expected = flags == 7 && level == 0;
                    if (actual != expected) {
                        throw new AssertionError("Policy flags=" + flags + " level=" + level);
                    }
                    checked++;
                }
            }
            for (int invalid : new int[] {Integer.MIN_VALUE, -1, 0, 101, Integer.MAX_VALUE}) {
                try {
                    IdlePumpRepair.command(invalid);
                    throw new AssertionError("Accepted invalid minimum " + invalid);
                } catch (IllegalArgumentException expected) {
                    checked++;
                }
            }
            System.out.println(checked + " policy/input checks passed");
        } else {
            System.out.print(IdlePumpRepair.command(30));
        }
    }
}
