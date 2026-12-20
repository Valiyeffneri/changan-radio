package az.c589.radio.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.LruCache;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Memory-bounded (24 MB), deduplicated, background-priority asynchronous station logo loader.
 * Eliminates scroll jank, duplicate decodes during fast flings, and OOM on Android 9 MT8666 head units.
 */
public final class StationLogoLoader {

    public interface Callback {
        void onLoaded(String assetPath, Bitmap bitmap);
    }

    private static final int MAX_CACHE_KB = 24 * 1024; // 24 MB (~160 crisp logos resident)
    private static final int TARGET_MAX_PX = 256;

    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(MAX_CACHE_KB) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getAllocationByteCount() / 1024);
        }
    };

    private static final Map<String, List<Callback>> IN_FLIGHT = new ConcurrentHashMap<>();

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); } catch (Throwable ignored) {}
            r.run();
        }, "C589_LogoDec");
        t.setDaemon(true);
        return t;
    });

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private StationLogoLoader() {}

    public static void trim() {
        CACHE.trimToSize(MAX_CACHE_KB / 3);
    }

    public static Bitmap getCached(String assetPath) {
        if (assetPath == null || assetPath.isEmpty()) return null;
        Bitmap b = CACHE.get(assetPath);
        return (b != null && !b.isRecycled()) ? b : null;
    }

    public static Bitmap load(Context ctx, String assetPath) {
        if (ctx == null || assetPath == null || assetPath.isEmpty()) return null;
        Bitmap cached = getCached(assetPath);
        if (cached != null) return cached;
        Context appCtx = ctx.getApplicationContext();
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = appCtx.getAssets().open(assetPath)) {
                BitmapFactory.decodeStream(is, null, bounds);
            }
            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / (sample * 2) >= TARGET_MAX_PX) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp;
            try (InputStream is = appCtx.getAssets().open(assetPath)) {
                bmp = BitmapFactory.decodeStream(is, null, opts);
            }
            if (bmp != null) {
                CACHE.put(assetPath, bmp);
            }
            return bmp;
        } catch (OutOfMemoryError oom) {
            CACHE.evictAll();
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void loadAsync(Context ctx, String assetPath, Callback cb) {
        if (ctx == null || assetPath == null || assetPath.isEmpty() || cb == null) return;
        Bitmap cached = getCached(assetPath);
        if (cached != null) {
            cb.onLoaded(assetPath, cached);
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        boolean shouldLaunch = false;
        synchronized (IN_FLIGHT) {
            List<Callback> waiters = IN_FLIGHT.get(assetPath);
            if (waiters == null) {
                waiters = new ArrayList<>(2);
                IN_FLIGHT.put(assetPath, waiters);
                shouldLaunch = true;
            }
            waiters.add(cb);
        }
        if (shouldLaunch) {
            EXEC.execute(() -> {
                Bitmap bmp = load(appCtx, assetPath);
                List<Callback> done;
                synchronized (IN_FLIGHT) {
                    done = IN_FLIGHT.remove(assetPath);
                }
                if (done != null && !done.isEmpty()) {
                    MAIN.post(() -> {
                        for (Callback waiter : done) {
                            waiter.onLoaded(assetPath, bmp);
                        }
                    });
                }
            });
        }
    }

    /** Silently pre-warms the first visible logos on startup for instant zero-flicker rendering. */
    public static void preload(Context ctx, List<String> assetPaths) {
        if (ctx == null || assetPaths == null || assetPaths.isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext();
        final List<String> snap = new ArrayList<>(assetPaths);
        EXEC.execute(() -> {
            for (String p : snap) {
                if (p != null && !p.isEmpty() && getCached(p) == null) {
                    load(appCtx, p);
                }
            }
        });
    }
}
