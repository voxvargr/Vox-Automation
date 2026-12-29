package dev.voxvargr.automation;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/** Scrubbable illustration of the same finite sequence compiler, with no timers or hardware access. */
final class PixelLightPreview extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private JSONObject sequence;
    private float fraction = 0.25f;

    PixelLightPreview(Context context) {
        super(context);
        setMinimumHeight(Math.round(180 * getResources().getDisplayMetrics().density));
        setContentDescription("Simulated eight LED light preview. Use the timeline slider to inspect the pattern.");
        setEffect("pulse", 0x80bfff, 50, 1);
    }

    void setEffect(String pattern, int color, int brightness, double speed) {
        setEffect(pattern, color, brightness, speed, false);
    }
    void setEffect(String pattern, int color, int brightness, double speed, boolean rainbowColors) {
        try { sequence = PixelLightEffects.compile(pattern, color, brightness, speed, 8, 125, 10_000L, null, 0, rainbowColors); }
        catch (IllegalArgumentException invalid) { sequence = null; }
        invalidate();
    }

    void setFraction(float fraction) { this.fraction = Math.max(0, Math.min(1, fraction)); invalidate(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float density = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float radius = Math.max(0, Math.min(getWidth() / 2f - 32 * density, getHeight() / 2f - 22 * density));
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2 * density); paint.setColor(0xff38424a);
        canvas.drawCircle(cx, cy, radius, paint); paint.setStyle(Paint.Style.FILL);
        for (int index = 0; index < 8; index++) {
            double angle = index * Math.PI / 4 - Math.PI / 2;
            float x = cx + (float) Math.cos(angle) * radius;
            float y = cy + (float) Math.sin(angle) * radius;
            paint.setColor(0xff263139); canvas.drawCircle(x, y, 14 * density, paint);
            paint.setColor(Color.BLACK | 0xff000000 | sample(index)); canvas.drawCircle(x, y, 10 * density, paint);
            paint.setColor(0xffc1cbd1); paint.setTextSize(10 * density); paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(String.valueOf(index + 1), cx + (float) Math.cos(angle) * (radius + 22 * density),
                    cy + (float) Math.sin(angle) * (radius + 22 * density) + 3 * density, paint);
        }
        paint.setTextSize(12 * density); paint.setColor(0xffc1cbd1); paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("Preview " + Math.round(fraction * 100) + "%", cx, cy + 4 * density, paint);
    }

    private int sample(int led) {
        if (sequence == null) return 0;
        JSONArray leds = sequence.optJSONArray("leds");
        JSONObject entry = leds == null ? null : leds.optJSONObject(led);
        JSONArray times = entry == null ? null : entry.optJSONArray("times");
        JSONArray colors = entry == null ? null : entry.optJSONArray("colors");
        if (times == null || colors == null || times.length() < 2) return 0;
        double time = fraction * sequence.optLong("durationMs");
        for (int index = 1; index < times.length(); index++) {
            if (time > times.optDouble(index)) continue;
            int first = colors.optInt(index - 1), second = colors.optInt(index);
            if (!sequence.optBoolean("linear")) return first;
            double start = times.optDouble(index - 1), end = times.optDouble(index);
            double progress = end <= start ? 1 : Math.max(0, Math.min(1, (time - start) / (end - start)));
            return Color.rgb(mix(Color.red(first), Color.red(second), progress),
                    mix(Color.green(first), Color.green(second), progress),
                    mix(Color.blue(first), Color.blue(second), progress));
        }
        return colors.optInt(colors.length() - 1);
    }

    private static int mix(int first, int second, double amount) { return (int) Math.round(first + (second - first) * amount); }
}
