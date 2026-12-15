package az.c589.radio.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

import androidx.core.content.ContextCompat;

public final class UiUtil {

    private static final DecelerateInterpolator DECEL = new DecelerateInterpolator(1.6f);

    private UiUtil() {}

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static Drawable roundedBg(Context ctx, int fillColor, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0f && strokeColor != 0) {
            gd.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return gd;
    }

    public static Drawable rippleRounded(Context ctx, int fillColor, int rippleColor, float radiusDp, int strokeColor, float strokeDp) {
        Drawable content = roundedBg(ctx, fillColor, radiusDp, strokeColor, strokeDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    public static Drawable gradientPill(Context ctx, int startColor, int endColor, float radiusDp) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{startColor, endColor}
        );
        gd.setCornerRadius(dp(ctx, radiusDp));
        return gd;
    }

    public static Drawable rippleGradientPill(Context ctx, int startColor, int endColor, int rippleColor, float radiusDp) {
        Drawable content = gradientPill(ctx, startColor, endColor, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    public static Drawable gradientTile(Context ctx, int accentColor, float radiusDp) {
        int dark = darken(accentColor, 0.56f);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{accentColor, dark}
        );
        gd.setCornerRadius(dp(ctx, radiusDp));
        return gd;
    }

    public static Drawable drivingAmbientBg(int baseColor, int accentColor, boolean isLight) {
        int glowTop = blend(baseColor, accentColor, isLight ? 0.16f : 0.28f);
        int mid = blend(baseColor, accentColor, isLight ? 0.05f : 0.09f);
        return new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{glowTop, mid, baseColor}
        );
    }

    public static Drawable dockAmbientBg(Context ctx, int baseColor, int accentColor, int borderColor, boolean isLight) {
        int leftTint = blend(baseColor, accentColor, isLight ? 0.08f : 0.16f);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{leftTint, baseColor}
        );
        gd.setCornerRadius(dp(ctx, 22f));
        gd.setStroke(Math.max(1, dp(ctx, 1.1f)), borderColor);
        return gd;
    }

    public static void clipRounded(View view, float radiusDp) {
        final int rPx = dp(view.getContext(), radiusDp);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), rPx);
            }
        });
        view.setClipToOutline(true);
    }

    /** Subtle 60fps tactile spring press animation (automotive OEM feel). */
    @SuppressLint("ClickableViewAccessibility")
    public static void attachPressScale(View view, float downScale) {
        view.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(downScale).scaleY(downScale).setDuration(85L).setInterpolator(DECEL).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(DECEL).start();
            }
            return false;
        });
    }

    public static void setTintedIcon(ImageView iv, int resId, int tintColor) {
        Drawable d = ContextCompat.getDrawable(iv.getContext(), resId);
        if (d != null) {
            d = d.mutate();
            if (tintColor != 0) {
                d.setTint(tintColor);
            }
            iv.setImageDrawable(d);
        }
    }

    public static int blend(int base, int overlay, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio);
        return Color.argb(255, Math.min(255, Math.max(0, r)), Math.min(255, Math.max(0, g)), Math.min(255, Math.max(0, b)));
    }

    public static int darken(int color, float factor) {
        int r = Math.max(0, Math.round(Color.red(color) * factor));
        int g = Math.max(0, Math.round(Color.green(color) * factor));
        int b = Math.max(0, Math.round(Color.blue(color) * factor));
        return Color.argb(Color.alpha(color), r, g, b);
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
