package dev.wristkit.wristlink;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import dev.wristkit.LinkageDiagnostics;

public final class WatchBatteryTileService extends TileService {
    private volatile boolean measuring;

    @Override
    public void onStartListening() {
        super.onStartListening();
        render(WatchStatusCache.read(this), false);
    }

    @Override
    public void onClick() {
        super.onClick();
        if (measuring) return;
        WatchStatusCache.Snapshot cached = WatchStatusCache.read(this);
        measuring = true;
        render(cached, true);

        WatchStatusQuery.query(this, result -> {
            measuring = false;
            if (result == null || result.battery() < 0) {
                LinkageDiagnostics.mark("TILE_BATTERY_UNREACHABLE");
                render(cached, false);
                return;
            }
            WatchStatusCache.Snapshot next = WatchStatusQuery.store(this, result);
            LinkageDiagnostics.mark("TILE_BATTERY_REFRESHED");
            render(next, false);
            WatchBatteryWidget.requestUpdate(this);
        });
    }

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        LinkageDiagnostics.mark("TILE_BATTERY_ADDED");
    }

    private void render(WatchStatusCache.Snapshot snapshot, boolean inProgress) {
        Tile tile = getQsTile();
        if (tile == null) return;

        String label;
        int state;
        int level = snapshot.hasBattery() ? Math.max(0, Math.min(100, snapshot.battery())) : -1;

        if (inProgress) {
            label = "读取中…";
            state = Tile.STATE_INACTIVE;
        } else if (level < 0) {
            label = "手表电量";
            state = Tile.STATE_UNAVAILABLE;
        } else {
            label = level + "%";
            if (snapshot.charging()) label = label + " 充电中";
            state = Tile.STATE_ACTIVE;
            if (!snapshot.connected()) {
                label = level + "% 未连接";
                state = Tile.STATE_INACTIVE;
            }
        }

        tile.setLabel(label);
        tile.setState(state);
        tile.setContentDescription(label);
        tile.setIcon(drawIcon(inProgress ? -1 : level));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.setSubtitle(snapshot.watchName().isEmpty() ? null : snapshot.watchName());
        }
        tile.updateTile();
    }

    private Icon drawIcon(int level) {
        try {
            int sizePx = Math.max(24, Math.round(
                    getResources().getDisplayMetrics().density * TileIconRenderer.SIZE_DP));
            return TileIconRenderer.iconFor(level, Color.WHITE, sizePx);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return Icon.createWithResource(this, android.R.drawable.ic_lock_idle_low_battery);
        }
    }

    public static void requestUpdate(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        try {
            TileService.requestListeningState(context,
                    new ComponentName(context, WatchBatteryTileService.class));
        } catch (RuntimeException unavailable) {
        }
    }
}
