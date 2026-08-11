package dev.voxvargr.automation;

import android.content.Context;

import java.util.Locale;
import java.util.Random;

final class RedMagicLedController {
    static final int EFFECT_STEADY = 0x002;
    static final int EFFECT_BREATHE = 0x003;
    static final int EFFECT_FLASH = 0x004;
    static final int EFFECT_FLOW = 0x006;
    static final int EFFECT_STROBE = 0x00a;
    static final int EFFECT_SHOULDER_PULSE = 0x102;
    static final int EFFECT_SHOULDER_FLASHING = 0x104;

    static final int COLOR_RED = 0x001;
    static final int COLOR_GREEN = 0x005;

    private static final String LED_EFFECT =
            "/sys/devices/platform/soc/ac0000.qcom,qupv3_1_geni_se/a94000.i2c/i2c-5/5-006a/leds/aw22xxx_led/effect";
    private static final String LED_BRIGHTNESS =
            "/sys/devices/platform/soc/ac0000.qcom,qupv3_1_geni_se/a94000.i2c/i2c-5/5-006a/leds/aw22xxx_led/brightness";
    private static final String LED_RGB =
            "/sys/devices/platform/soc/ac0000.qcom,qupv3_1_geni_se/a94000.i2c/i2c-5/5-006a/leds/aw22xxx_led/rgb";
    private static final String LED_PATTERN =
            "/sys/devices/platform/soc/ac0000.qcom,qupv3_1_geni_se/a94000.i2c/i2c-5/5-006a/leds/aw22xxx_led/pattern";
    private static final String EFFECT_WRITE_PAUSE = "sleep 0.18; ";
    private static final String COLORFUL_LIGHT_SERVICE = "ColorfulLightService";
    private static final String LOGO_TRIGGER_POSITIONS = "01_02";
    private static final int ZONE_LOGO = 0x01;
    private static final int ZONE_TOUCH = 0x02;
    private static final int ZONE_FAN = 0x03;
    private static final int RGB_LOGO = 0;
    private static final int RGB_TOUCH = 1;
    private static final int RGB_FAN = 2;
    static final int RGB_SLOT_COUNT = 9;
    private static final int[] SINGLE_COLORS = {
            0x001, 0x003, 0x004, 0x005, 0x006, 0x007, 0x008, 0x009
    };

    private RedMagicLedController() {
    }

    static boolean enabled(Context context) {
        return RedMagicCoolingStatus.enabled(context)
                && AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_REDMAGIC_LIGHTS, false);
    }

    static int randomSingleColor(Random random) {
        return SINGLE_COLORS[random.nextInt(SINGLE_COLORS.length)];
    }

    static int randomSingleColorExcept(Random random, int previousColor) {
        if (SINGLE_COLORS.length < 2) {
            return randomSingleColor(random);
        }
        int color;
        do {
            color = randomSingleColor(random);
        } while (color == previousColor);
        return color;
    }

    static String logoTriggerConfig(int effect, int color) {
        if (effect < 0 || effect > 0xfff || color < 0 || color > 0xfff) {
            throw new IllegalArgumentException("RedMagic light effect and color must be 3-digit hex values.");
        }
        String config = String.format(
                Locale.US,
                "%s%03x%03x",
                LOGO_TRIGGER_POSITIONS,
                effect,
                color
        );
        if (!validVendorConfig(config)) {
            throw new IllegalStateException("Generated an invalid RedMagic light config.");
        }
        return config;
    }

    static String vendorPreviewCommand(boolean enabled, String config) {
        if (!validVendorConfig(config)) {
            throw new IllegalArgumentException("Refusing to send an invalid RedMagic light config.");
        }
        return "service call " + COLORFUL_LIGHT_SERVICE
                + " 2 i32 " + (enabled ? 1 : 0)
                + " s16 " + RootShell.quote(config);
    }

    static boolean vendorPreviewSucceeded(RootShell.ShellResult result) {
        return result != null
                && result.success
                && result.output.contains("00000001");
    }

    static String logoTriggerBreatheCommand(int color) {
        return command(ZONE_TOUCH, EFFECT_BREATHE, color);
    }

    static String logoBreatheCommand(int color) {
        return command(ZONE_LOGO, EFFECT_BREATHE, color);
    }

    static String touchBreatheCommand(int color) {
        return rgbCommand(RGB_TOUCH, color) + command(ZONE_TOUCH, EFFECT_SHOULDER_PULSE, 0);
    }

    static String fanBreatheCommand(int color) {
        return command(ZONE_FAN, EFFECT_BREATHE, color);
    }

    static String fanStrobeCommand(int color) {
        return command(ZONE_FAN, EFFECT_STROBE, color);
    }

    static String fanOffCommand() {
        return command(ZONE_FAN, 0, 0);
    }

    static String allZonesCommand(int effect, int color) {
        return command(ZONE_LOGO, effect, color)
                + command(ZONE_TOUCH, effect, color)
                + command(ZONE_FAN, effect, color);
    }

    static String alertCommand(int color) {
        return brightnessCommand(128)
                + command(ZONE_TOUCH, EFFECT_STROBE, color)
                + fanStrobeCommand(color);
    }

    static String multiBreathPatternCommand(int[] colors) {
        StringBuilder command = new StringBuilder();
        command.append(brightnessCommand(128));
        command.append(patternCommand(0));
        for (int i = 0; i < RGB_SLOT_COUNT; i++) {
            int color = colors != null && i < colors.length ? colors[i] : COLOR_GREEN;
            command.append(rgbCommand(i, color));
        }
        command.append(patternCommand(1));
        return command.toString();
    }

    static String patternCommand(int enabled) {
        int value = enabled == 0 ? 0 : 1;
        return "[ -e " + LED_PATTERN + " ] && echo " + value + " > " + LED_PATTERN + "; ";
    }

    static String allZonesOffCommand() {
        return patternCommand(0)
                + command(ZONE_LOGO, 0, 0)
                + command(ZONE_TOUCH, 0, 0)
                + command(ZONE_FAN, 0, 0);
    }

    static String breathPauseCommand() {
        return command(ZONE_LOGO, 0, 0)
                + command(ZONE_TOUCH, 0, 0);
    }

    static String stopAppLedCommand() {
        return brightnessCommand(0) + allZonesOffCommand();
    }

    static String brightnessCommand(int brightness) {
        int clamped = Math.max(0, Math.min(255, brightness));
        return "[ -e " + LED_BRIGHTNESS + " ] && echo " + clamped + " > " + LED_BRIGHTNESS + "; ";
    }

    private static String rgbCommand(int index, int color) {
        return "[ -e " + LED_RGB + " ] && echo '" + index + " 0x"
                + String.format(Locale.US, "%06x", color)
                + "' > " + LED_RGB + "; ";
    }


    private static String command(int zone, int effect, int color) {
        return "[ -e " + LED_EFFECT + " ] && echo "
                + effectCode(zone, effect, color)
                + " > " + LED_EFFECT + "; " + EFFECT_WRITE_PAUSE;
    }

    private static String effectCode(int zone, int effect, int color) {
        return String.format(Locale.US, "0x%02x%03x%03x", zone, effect, color);
    }

    private static boolean validVendorConfig(String config) {
        if (config == null || config.length() != 11) {
            return false;
        }
        if (config.charAt(2) != '_') {
            return false;
        }
        for (int i = 0; i < config.length(); i++) {
            if (i == 2) {
                continue;
            }
            char value = config.charAt(i);
            boolean digit = value >= '0' && value <= '9';
            boolean lowerHex = value >= 'a' && value <= 'f';
            if (!digit && !lowerHex) {
                return false;
            }
        }
        return true;
    }
}
