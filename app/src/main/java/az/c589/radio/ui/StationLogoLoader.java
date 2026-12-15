package az.c589.radio.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Memory-bounded (18 MB) asynchronous HD station logo loader.
 * Prevents OutOfMemoryError when scrolling all 616 stations on Android 9 MT8666 head units.
 */
public final class StationLogoLoader {

    public interface Callback {
        void onLoaded(String assetPath, Bitmap bitmap);
    }

    private static final int MAX_CACHE_KB = 18 * 1024; // 18 MB hard RAM cap
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(MAX_CACHE_KB) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getAllocationByteCount() / 1024);
        }
    };
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private StationLogoLoader() {}

    public static Bitmap getCached(String assetPath) {
        if (assetPath == null || assetPath.isEmpty()) return null;
        Bitmap b = CACHE.get(assetPath);
        return (b != null && !b.isRecycled()) ? b : null;
    }

    public static Bitmap load(Context ctx, String assetPath) {
        if (ctx == null || assetPath == null || assetPath.isEmpty()) return null;
        Bitmap cached = getCached(assetPath);
        if (cached != null) return cached;
        try (InputStream is = ctx.getApplicationContext().getAssets().open(assetPath)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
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
        EXEC.execute(() -> {
            Bitmap bmp = load(appCtx, assetPath);
            MAIN.post(() -> cb.onLoaded(assetPath, bmp));
        });
    }
}
