package az.c589.radio;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Bundle;
import android.util.DisplayMetrics;

public final class ChanganRadioApp extends Application
        implements Application.ActivityLifecycleCallbacks {

    private static final int TARGET_DPI = 320;

    @Override
    protected void attachBaseContext(Context base) {
        applyCarDpi(base);
        super.attachBaseContext(base);
    }

    @Override
    public void onCreate() {
        applyCarDpi(this);
        super.onCreate();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                java.io.File f = new java.io.File(getFilesDir(), "last_crash.txt");
                try (java.io.PrintWriter pw = new java.io.PrintWriter(f, "UTF-8")) {
                    pw.println("Time: " + System.currentTimeMillis());
                    e.printStackTrace(pw);
                }
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        });
        registerActivityLifecycleCallbacks(this);
        // Application already dispatches trim/configuration events to registered components.
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        if (newConfig != null) {
            Resources res = getResources();
            newConfig = new Configuration(newConfig);
            patchConfig(newConfig, res != null ? res.getDisplayMetrics() : null);
        }
        applyCarDpi(this);
        super.onConfigurationChanged(newConfig);
    }

    @Override public void onActivityCreated(Activity a, Bundle b) { applyCarDpi(a); applyCarDpi(this); }
    @Override public void onActivityStarted(Activity a) { applyCarDpi(a); }
    @Override public void onActivityResumed(Activity a) { applyCarDpi(a); }
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN || level == TRIM_MEMORY_RUNNING_CRITICAL)
            az.c589.radio.ui.StationLogoLoader.trim();
    }

    @SuppressWarnings("deprecation")
    public static void applyCarDpi(Context ctx) {
        if (ctx == null) return;
        try {
            Resources res = ctx.getResources();
            if (res == null) return;
            DisplayMetrics dm = res.getDisplayMetrics();
            Configuration cur = res.getConfiguration();
            if (dm == null || cur == null) return;
            if (dm.densityDpi == TARGET_DPI && cur.densityDpi == TARGET_DPI) return;
            float density = TARGET_DPI / 160.0f;
            Configuration cfg = new Configuration(cur);
            patchConfig(cfg, dm);
            float fontScale = cfg.fontScale > 0f ? cfg.fontScale : 1.0f;
            dm.density = density;
            dm.densityDpi = TARGET_DPI;
            dm.scaledDensity = density * fontScale;
            dm.xdpi = TARGET_DPI;
            dm.ydpi = TARGET_DPI;
            res.updateConfiguration(cfg, dm);
            DisplayMetrics after = res.getDisplayMetrics();
            if (after != null) {
                after.density = density;
                after.densityDpi = TARGET_DPI;
                after.scaledDensity = density * fontScale;
                after.xdpi = TARGET_DPI;
                after.ydpi = TARGET_DPI;
            }
        } catch (Throwable ignored) {}
    }

    private static void patchConfig(Configuration cfg, DisplayMetrics dm) {
        if (cfg == null) return;
        float density = TARGET_DPI / 160.0f;
        if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
            int sw = Math.round(dm.widthPixels / density);
            int sh = Math.round(dm.heightPixels / density);
            cfg.screenWidthDp = sw;
            cfg.screenHeightDp = sh;
            cfg.smallestScreenWidthDp = Math.min(sw, sh);
        }
        cfg.densityDpi = TARGET_DPI;
    }
}
