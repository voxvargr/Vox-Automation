package dev.voxvargr.automation;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import org.json.JSONObject;

/** User-operated pause/resume only; enabling hardware still uses the app's review flow. */
@TargetApi(24)
public final class PixelLightTileService extends TileService {
    @Override public void onStartListening() { super.onStartListening(); update(); }

    @Override public void onClick() {
        super.onClick();
        unlockAndRun(() -> {
            JSONObject config = PixelLightStore.load(this);
            if (!config.optBoolean("enabled")) {
                Intent intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (Build.VERSION.SDK_INT >= 34) {
                    PendingIntent open = PendingIntent.getActivity(this, 7058, intent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    startActivityAndCollapse(open);
                } else {
                    startActivity(intent);
                }
                return;
            }
            try {
                config.put("pauseUntil", config.optLong("pauseUntil") > System.currentTimeMillis()
                        ? 0L : Long.MAX_VALUE);
                PixelLightStore.save(this, config);
                PixelLightRuntime.reconcile(this);
            } catch (Exception failure) {
                PixelLightStore.setStatus(this, "Pixel light pause could not be saved.");
            }
            update();
        });
    }

    private void update() {
        Tile tile = getQsTile();
        if (tile == null) return;
        JSONObject config = PixelLightStore.load(this);
        boolean enabled = config.optBoolean("enabled");
        boolean paused = config.optLong("pauseUntil") > System.currentTimeMillis();
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_stat_vox));
        tile.setLabel("Pixel lights");
        tile.setState(enabled && !paused ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setContentDescription(enabled ? (paused ? "Pixel lights paused. Tap to resume."
                : "Pixel lights enabled. Tap to pause.") : "Pixel lights off. Tap to configure in Vox.");
        if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle(!enabled ? "Off" : paused ? "Paused" : "Enabled");
        tile.updateTile();
    }
}
