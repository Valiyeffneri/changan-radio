package az.c589.radio.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Lightweight zero-cost GitHub OTA station catalog updater.
 * Pulls updated stations.json (with repaired links and backups) from GitHub Raw HTTPS
 * automatically every 6 hours and on-demand whenever a station needs repair.
 */
public final class StationCatalogUpdater {

    public interface Callback {
        void onComplete(boolean updated, String message);
    }

    private static final long SYNC_INTERVAL_MS = 6L * 60L * 60L * 1000L; // Every 6 hours
    private static final String UA = "ChanganRadio/3.1 (Android 9; C589)";
    private static volatile boolean inFlight = false;

    private StationCatalogUpdater() {}

    public static void syncIfStaleAsync(Context ctx, Callback cb) {
        RadioRepository repo = RadioRepository.get(ctx);
        long age = System.currentTimeMillis() - repo.getLastOtaSyncMs();
        if (age < SYNC_INTERVAL_MS) return;
        syncNowAsync(ctx, true, cb);
    }

    /** Synchronous quick OTA pull used by StreamSelfHealer to grab a freshly repaired URL from GitHub. */
    public static boolean syncBlockingIfPossible(Context ctx) {
        if (ctx == null || inFlight) return false;
        inFlight = true;
        try {
            RadioRepository repo = RadioRepository.get(ctx.getApplicationContext());
            String body = fetchJson(repo.getOtaUrl(), 4500, 6000);
            if (body != null && !body.isEmpty()) {
                return repo.applyOtaCatalogJson(body);
            }
        } catch (Throwable ignored) {
        } finally {
            inFlight = false;
        }
        return false;
    }

    public static void syncNowAsync(Context ctx, boolean silent, Callback cb) {
        if (inFlight) return;
        inFlight = true;
        final Context appCtx = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            boolean ok = false;
            String msg = "Yeniləmə serverinə qoşulmaq olmadı";
            try {
                RadioRepository repo = RadioRepository.get(appCtx);
                String url = repo.getOtaUrl();
                String body = fetchJson(url, 7000, 12000);
                if (body != null && !body.isEmpty()) {
                    if (repo.applyOtaCatalogJson(body)) {
                        ok = true;
                        msg = "Radio kataloqu yeniləndi · v" + repo.getCatalogVersion()
                                + " (" + repo.getAllStations().size() + " stansiya)";
                    } else {
                        msg = "Kataloq artıq ən son versiyadadır";
                    }
                } else if (silent) {
                    repo.markOtaSyncAttempted();
                }
            } catch (Throwable ignored) {
            } finally {
                inFlight = false;
            }
            if (cb != null) {
                final boolean fOk = ok;
                final String fMsg = msg;
                main.post(() -> cb.onComplete(fOk, fMsg));
            }
        }, "C589_OtaSync");
        t.setDaemon(true);
        t.start();
    }

    private static String fetchJson(String urlStr, int connMs, int readMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(connMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Cache-Control", "no-cache");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0 && total < 2_500_000) {
                    bos.write(buf, 0, n);
                    total += n;
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
