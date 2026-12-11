package dev.wristkit.wristlink;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;

public final class TileIconRenderer {
    static final int SIZE_DP = 72;

    private static final int WIDE_AT = 3;
    private static final float TEXT_FRACTION_NARROW = 1.1f;
    private static final float TEXT_FRACTION_WIDE = 0.85f;
    private static final float CORNER_MARK_RADIUS = 0.115f;
    private static final float CORNER_MARK_INSET = 0.135f;
    private static final float CORNER_MARK_SHIFT = 0.05f;

    private TileIconRenderer() {}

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

    private static final ThreadLocal<Entry> CACHE = new ThreadLocal<>();

    static Icon iconFor(int level, int tint, int sizePx) {
        if (sizePx <= 0) {
            return Icon.createWithBitmap(
                    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888));
        }
        return Icon.createWithBitmap(renderLevelCached(level, tint, sizePx));
    }
}
