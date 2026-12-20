package az.c589.radio.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.View;

/**
 * True 60 Hz VSYNC-locked fluid audio wave visualizer with smooth spring damping
 * and luminous vertical gradient peaks (optimized for Changan C589 60 Hz display).
 */
public final class AudioSpectrumView extends View implements Choreographer.FrameCallback {

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF glowRect = new RectF();

    private int barCount = 5;
    private int barColor = 0xFF38BDF8;
    private boolean animating = false;
    private boolean framePosted = false;
    private float phase = 0f;
    private long lastFrameNs = 0L;
    private float[] levels = new float[32];
    private int lastGradientH = -1;
    private int lastGradientColor = 0;

    public AudioSpectrumView(Context ctx) {
        super(ctx);
        init();
    }

    public AudioSpectrumView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        init();
    }

    private void init() {
        barPaint.setStyle(Paint.Style.FILL);
        glowPaint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < levels.length; i++) levels[i] = 0.22f;
    }

    public void setBarCount(int count) {
        this.barCount = Math.max(3, Math.min(32, count));
        invalidate();
    }

    public void setBarColor(int color) {
        if (this.barColor == color) return;
        this.barColor = color;
        this.lastGradientColor = 0;
        invalidate();
    }

    public void setAnimating(boolean active) {
        if (this.animating == active) return;
        this.animating = active;
        if (active) {
            startFrames();
        } else {
            // Keep running briefly so bars smoothly settle down to calm resting wave!
            startFrames();
        }
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) stopFrames();
        else if (animating) startFrames();
    }

    private void startFrames() {
        if (!framePosted && isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE) {
            framePosted = true;
            lastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void stopFrames() {
        if (framePosted) {
            framePosted = false;
            Choreographer.getInstance().removeFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        framePosted = false;
        if (!isAttachedToWindow()) return;

        float dt = (lastFrameNs == 0L) ? 0.016f : Math.min(0.05f, (frameTimeNanos - lastFrameNs) / 1_000_000_000f);
        lastFrameNs = frameTimeNanos;
        phase += dt * 4.8f;

        boolean stillSettling = false;
        float center = (barCount - 1) * 0.5f;
        for (int i = 0; i < barCount; i++) {
            float dist = (center > 0f) ? Math.abs(i - center) / center : 0f;
            float envelope = 1.0f - 0.36f * dist * dist;
            float target;
            if (animating) {
                double w1 = Math.sin(phase * 1.15 + i * 0.62);
                double w2 = Math.cos(phase * 1.85 - i * 1.05);
                double w3 = Math.sin(phase * 2.70 + i * 0.38);
                double energy = Math.abs(w1 * 0.48 + w2 * 0.34 + w3 * 0.18);
                target = (float) (0.20 + 0.78 * envelope * energy);
            } else {
                target = 0.18f + 0.09f * (1f - dist);
            }
            float diff = target - levels[i];
            levels[i] += diff * Math.min(1f, dt * 13.5f);
            if (Math.abs(diff) > 0.008f) stillSettling = true;
        }

        invalidate();
        if (animating || stillSettling) {
            framePosted = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (animating) startFrames();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopFrames();
        super.onDetachedFromWindow();
    }

    private void ensureShader(int h) {
        if (h <= 0) return;
        if (h == lastGradientH && barColor == lastGradientColor) return;
        lastGradientH = h;
        lastGradientColor = barColor;
        int brightTop = UiUtil.blend(barColor, 0xFFFFFFFF, 0.52f);
        int deepBot = UiUtil.darken(barColor, 0.72f);
        barPaint.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                new int[]{brightTop, barColor, deepBot},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP
        ));
        glowPaint.setColor(Color.argb(46, Color.red(barColor), Color.green(barColor), Color.blue(barColor)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        ensureShader(h);

        float slot = (float) w / barCount;
        float barW = slot * 0.54f;
        float gap = (slot - barW) * 0.5f;
        float radius = barW * 0.5f;

        for (int i = 0; i < barCount; i++) {
            float bh = Math.max(barW, h * levels[i]);
            float left = i * slot + gap;
            float top = (h - bh) * 0.5f;
            if (animating && bh > h * 0.45f) {
                glowRect.set(left - barW * 0.25f, top - barW * 0.15f, left + barW * 1.25f, top + bh + barW * 0.15f);
                canvas.drawRoundRect(glowRect, radius * 1.4f, radius * 1.4f, glowPaint);
            }
            rect.set(left, top, left + barW, top + bh);
            canvas.drawRoundRect(rect, radius, radius, barPaint);
        }
    }
}
