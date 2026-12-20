package az.c589.radio.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Multi-layered luxury automotive ambient lighting console backdrop:
 * - Studio radial glow anchored behind station artwork
 * - Soft secondary atmospheric depth wash
 * - Refined concentric acoustic rings with ultra-delicate metallic sheen
 * - Precision top-edge glass specular catch-light & hairline console rim
 * Zero per-frame allocations; 100% GPU-friendly on MT8666 Mali.
 */
public final class RadioBackdrop extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean full, light;
    private final int hue;
    private final Path grooves = new Path();
    private final RectF rimRect = new RectF();
    private float cornerPx;

    public RadioBackdrop(boolean full, boolean light, int hue) {
        this.full = full;
        this.light = light && full;
        this.hue = hue;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.25f);
        ring.setColor(this.light ? 0x14151F32 : 0x16FFFFFF);

        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(2.2f);
        rimPaint.setColor(this.light ? 0x220B1324 : UiUtil.withAlpha(tone(hue, 0.35f, 1f), 68));
    }

    public static int sample(android.graphics.Bitmap logo, int fallback) {
        if (logo == null || logo.isRecycled()) return fallback;
        android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(logo, 26, 26, true);
        int[] pixels = new int[676];
        small.getPixels(pixels, 0, 26, 0, 0, 26, 26);
        if (small != logo) small.recycle();
        float[] hsv = new float[3], weights = new float[24];
        int best = 0;
        for (int pixel : pixels) {
            if (Color.alpha(pixel) < 160) continue;
            Color.colorToHSV(pixel, hsv);
            if (hsv[1] < .28f || hsv[2] < .24f) continue;
            int idx = Math.round(hsv[0] / 15f) % 24;
            weights[idx] += hsv[1] * hsv[2];
            if (weights[idx] > weights[best]) best = idx;
        }
        return weights[best] < 5 ? fallback : Color.HSVToColor(new float[]{best * 15f, .82f, .92f});
    }

    public static int tone(int color, float saturation, float value) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = saturation;
        hsv[2] = value;
        return Color.HSVToColor(hsv);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        float w = b.width(), h = b.height();
        if (w < 1 || h < 1) return;
        float x = full ? w * .5f : w * .16f;
        float y = full ? h * .28f : h * .50f;
        float r = full ? w * .31f : h * .47f;
        int dark = 0xFF070B13;
        int inner = light ? UiUtil.blend(Color.WHITE, hue, .34f) : UiUtil.blend(dark, hue, .64f);
        int mid = light ? UiUtil.blend(Color.WHITE, hue, .13f) : UiUtil.blend(dark, hue, full ? .22f : .30f);
        int end = light ? 0xFFF5F8FC : UiUtil.blend(dark, hue, .07f);
        paint.setShader(new RadialGradient(x, y, full ? h * .76f : w * .92f,
                new int[]{inner, mid, end}, new float[]{0f, .46f, 1f}, Shader.TileMode.CLAMP));

        // Top glass specular wash for luxury depth
        sheenPaint.setShader(new LinearGradient(0f, 0f, 0f, h * .48f,
                new int[]{light ? 0x26FFFFFF : 0x1AFFFFFF, 0x00FFFFFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));

        grooves.rewind();
        for (int i = 0; i < 10; i++) {
            grooves.addCircle(x, y, r * (.88f + i * .055f), Path.Direction.CW);
        }

        cornerPx = full ? 0f : Math.min(w, h) * 0.115f;
        rimRect.set(1.2f, 1.2f, w - 1.2f, h - 1.2f);
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        c.drawRect(b, paint);
        c.drawPath(grooves, ring);
        c.drawRect(b.left, b.top, b.right, b.top + b.height() * .48f, sheenPaint);
        if (!full) {
            c.drawRoundRect(rimRect, cornerPx, cornerPx, rimPaint);
        }
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
