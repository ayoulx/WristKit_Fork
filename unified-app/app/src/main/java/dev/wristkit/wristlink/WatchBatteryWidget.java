package dev.wristkit.wristlink;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.RemoteViews;

import dev.wristkit.R;
import dev.wristkit.ui.MainActivity;

public final class WatchBatteryWidget extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "dev.wristkit.widget.REFRESH";

    static final int LOW_BATTERY_PERCENT = BatteryAlertPolicy.DEFAULT_LOW_THRESHOLD;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        render(context, manager, ids, WatchStatusCache.read(context), false);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            refresh(context);
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager,
                                          int id, Bundle newOptions) {
        manager.updateAppWidget(id,
                buildViews(context, WatchStatusCache.read(context), false));
    }

    static void refresh(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, WatchBatteryWidget.class));
        if (ids.length == 0) return;

        WatchStatusCache.Snapshot current = WatchStatusCache.read(context);
        render(context, manager, ids, current, true);

        WatchStatusQuery.query(context, result -> {
            WatchStatusCache.Snapshot next = result != null && result.battery() >= 0
                    ? WatchStatusQuery.store(context, result)
                    : current;
            int[] live = manager.getAppWidgetIds(new ComponentName(context, WatchBatteryWidget.class));
            render(context, manager, live, next, false);
            WatchBatteryTileService.requestUpdate(context);
        });
    }

    private static void render(Context context, AppWidgetManager manager, int[] ids,
                               WatchStatusCache.Snapshot snapshot, boolean measuring) {
        for (int id : ids) {
            manager.updateAppWidget(id, buildViews(context, snapshot, measuring));
        }
    }

    static boolean isLowBattery(int level) {
        return level <= LOW_BATTERY_PERCENT;
    }

    static RemoteViews buildViews(Context context, WatchStatusCache.Snapshot snapshot,
                                  boolean measuring) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_watch_battery);

        String batteryText;
        String caption;
        int level = -1;

        if (measuring) {
            batteryText = "--";
            caption = "读取中…";
        } else if (!snapshot.connected()) {
            batteryText = snapshot.hasBattery() ? String.valueOf(snapshot.battery()) : "--";
            caption = snapshot.hasBattery()
                    ? "手表未连接\n" + WatchStatusCache.timeLabel(snapshot.measuredAt())
                    : "点按读取手表电量";
            level = snapshot.hasBattery() ? snapshot.battery() : -1;
        } else if (snapshot.hasBattery()) {
            batteryText = String.valueOf(snapshot.battery());
            level = snapshot.battery();
            String time = WatchStatusCache.timeLabel(snapshot.measuredAt());
            caption = snapshot.charging()
                    ? "充电中" + (time.isEmpty() ? "" : "\n" + time)
                    : (time.isEmpty() ? "点按刷新" : "更新于 " + time);
        } else {
            batteryText = "--";
            caption = "点按读取手表电量";
        }

        views.setTextViewText(R.id.widget_battery, batteryText);
        views.setTextViewText(R.id.widget_caption, caption);
        views.setTextViewText(R.id.widget_name, snapshot.watchName());
        views.setImageViewBitmap(R.id.widget_ring,
                renderRing(context, level, snapshot.hasBattery() && !measuring));

        views.setOnClickPendingIntent(R.id.widget_root, refreshIntent(context));
        views.setOnClickPendingIntent(R.id.widget_watch_icon, openAppIntent(context));
        views.setOnClickPendingIntent(R.id.widget_name, openAppIntent(context));
        return views;
    }

    static Bitmap renderRing(Context context, int level, boolean measured) {
        int sizePx = Math.max(24, Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 52f, context.getResources().getDisplayMetrics())));
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        float stroke = sizePx * 0.09f;
        float inset = stroke / 2f + 1f;
        RectF oval = new RectF(inset, inset, sizePx - inset, sizePx - inset);

        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(stroke);
        track.setColor(0x33FFFFFF);
        canvas.drawArc(oval, 0f, 360f, false, track);

        if (measured && level >= 0) {
            Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeWidth(stroke);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setColor(isLowBattery(level) ? 0xFFFF8A3D : 0xFF3DDC84);
            float sweep = Math.max(2f, Math.min(100, level) * 3.6f);
            canvas.drawArc(oval, -90f, sweep, false, arc);
        }
        return bitmap;
    }

    private static PendingIntent refreshIntent(Context context) {
        Intent intent = new Intent(context, WatchBatteryWidget.class).setAction(ACTION_REFRESH);
        return PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent openAppIntent(Context context) {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static void requestUpdate(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, WatchBatteryWidget.class));
        if (ids.length == 0) return;
        render(context, manager, ids, WatchStatusCache.read(context), false);
    }
}
