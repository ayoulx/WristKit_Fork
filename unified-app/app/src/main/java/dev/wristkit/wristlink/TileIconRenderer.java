package dev.wristkit.wristlink;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;

/**
 * 把电量数字画进磁贴图标（移植自 HyperWatchLink {@code TileIconRenderer}）。
 *
 * <p>快捷设置磁贴没有自定义布局，HyperOS 紧凑磁贴又不渲染 label——数字只能画进图标本身。
 * 纯 Android 图形、无依赖，方便 JVM 侧直接验图。</p>
 */
public final class TileIconRenderer {
    /**
     * 位图边长（dp）。系统广告位是 24dp，但 HyperOS 会把它塞进约 66dp 的圆里放大，
     * 按广告位渲染出来的数字会发虚，3 倍超采样保证放大后依旧锐利。
     */
    static final int SIZE_DP = 72;

    private static final int WIDE_AT = 3;
    private static final float TEXT_FRACTION_NARROW = 1.1f;
    private static final float TEXT_FRACTION_WIDE = 0.85f;
    /** 角标（小手表）半径与内缩，占图标边长的比例。 */
    private static final float CORNER_MARK_RADIUS = 0.115f;
    private static final float CORNER_MARK_INSET = 0.135f;
    private static final float CORNER_MARK_SHIFT = 0.05f;

    private TileIconRenderer() {}

    /** 渲染 {@code level}（0..100，负数画 "--"）到 {@code sizePx} 见方的透明位图上。 */
    static Bitmap renderLevel(int level, int tint, int sizePx) {
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(tint);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setSubpixelText(true);
        paint.setLetterSpacing(-0.06f);

        String text = levelText(level);
        float fraction = text.length() >= WIDE_AT ? TEXT_FRACTION_WIDE : TEXT_FRACTION_NARROW;
        paint.setTextSize(sizePx * fraction);
        fitInsideIcon(paint, text, sizePx);

        float textCentreX = sizePx * (0.5f - CORNER_MARK_SHIFT);
        float textCentreY = sizePx * 0.455f;
        Rect ink = new Rect();
        paint.getTextBounds(text, 0, text.length(), ink);
        float baseline = textCentreY - (ink.top + ink.bottom) / 2f;
        canvas.drawText(text, textCentreX, baseline, paint);
        drawCornerWatch(canvas, tint, sizePx);
        return bitmap;
    }

    private static void drawCornerWatch(Canvas canvas, int tint, int sizePx) {
        float radius = sizePx * CORNER_MARK_RADIUS;
        float cx = sizePx * (1f - CORNER_MARK_INSET);
        float cy = sizePx * (1f - CORNER_MARK_INSET);

        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(tint);
        ring.setStrokeWidth(sizePx * 0.028f);
        ring.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawCircle(cx, cy, radius, ring);

        float stub = radius * 0.45f;
        canvas.drawLine(cx + radius * 0.95f, cy, cx + radius + stub * 0.7f, cy, ring);
        float tabHalf = radius * 0.42f;
        canvas.drawLine(cx - tabHalf, cy - radius - stub * 0.45f,
                cx + tabHalf, cy - radius - stub * 0.45f, ring);
        canvas.drawLine(cx - tabHalf, cy + radius + stub * 0.45f,
                cx + tabHalf, cy + radius + stub * 0.45f, ring);
    }

    /** 一次性求解字号，避免按像素量化死循环把字缩过头。 */
    private static void fitInsideIcon(Paint paint, String text, int sizePx) {
        float maxWidth = sizePx * 0.72f;
        float maxHeight = sizePx * 0.72f;
        Rect ink = new Rect();
        paint.getTextBounds(text, 0, text.length(), ink);
        float inkWidth = Math.max(1, ink.right - ink.left);
        float inkHeight = Math.max(1, ink.bottom - ink.top);
        float scale = Math.min(maxWidth / inkWidth, maxHeight / inkHeight);
        if (scale < 1f) {
            paint.setTextSize(paint.getTextSize() * scale);
        }
    }

    static String levelText(int level) {
        return level < 0 ? "--" : String.valueOf(Math.max(0, Math.min(100, level)));
    }

    private static Bitmap renderLevelCached(int level, int tint, int sizePx) {
        String key = level + "/" + tint + "/" + sizePx;
        Entry cached = CACHE.get();
        if (cached != null && key.equals(cached.key())) return cached.bitmap();
        Bitmap fresh = renderLevel(level, tint, sizePx);
        CACHE.set(new Entry(key, fresh));
        return fresh;
    }

    private record Entry(String key, Bitmap bitmap) {}

    /** 单槽缓存：连续重绘同键免费，换读数自动失效。 */
    private static final ThreadLocal<Entry> CACHE = new ThreadLocal<>();

    static Icon iconFor(int level, int tint, int sizePx) {
        if (sizePx <= 0) {
            return Icon.createWithBitmap(
                    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888));
        }
        return Icon.createWithBitmap(renderLevelCached(level, tint, sizePx));
    }
}
