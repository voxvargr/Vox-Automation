package dev.voxvargr.automation;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class RedMagicBatteryWarningBlockerTest {
    @Test
    public void matchesOnlyTheRedMagicBatteryDrainReminderChannel() {
        assertTrue(RedMagicBatteryWarningBlocker.matches(
                "com.zte.powersavemode",
                "com.zte.powersavemode.highpower"
        ));
        assertFalse(RedMagicBatteryWarningBlocker.matches(
                "com.zte.powersavemode",
                "another.power.channel"
        ));
        assertFalse(RedMagicBatteryWarningBlocker.matches(
                "com.android.systemui",
                "com.zte.powersavemode.highpower"
        ));
        assertFalse(RedMagicBatteryWarningBlocker.matches(null, null));
    }
}
