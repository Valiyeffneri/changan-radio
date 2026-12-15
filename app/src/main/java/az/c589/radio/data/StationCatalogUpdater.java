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
 * Lightweight zero-cost OTA station catalog updater.
 * Pulls updated stations.json (with repaired links and backups) from GitHub Raw / HTTPS
 * so broken radio links never require rebuilding or reinstalling the APK.
 */
public final class StationCatalogUpdater {

    public interface Callback {
        void onComplete(boolean updated, String message);
    }

    private static final long SYNC_INTERVAL_MS = 24L * 60L * 60L * 1000L; // Once per 24h
    private static final String UA = "ChanganRadio/2.1 (Android 9; C589)";
    private static volatile boolean inFlight = false;

    private StationCatalogUpdater() {}

    public static void syncIfStaleAsync(Context ctx, Callback cb) {
        RadioRepository repo = RadioRepository.get(ctx);
        long age = System.currentTimeMillis() - repo.getLastOtaSyncMs();
        if (age < SYNC_INTERVAL_MS) return;
        syncNowAsync(ctx, true, cb);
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
                String body = fetchJson(url);
                if (body != null && !body.isEmpty()) {
                    if (repo.applyOtaCatalogJson(body)) {
                        ok = true;
                        msg = "Radio siyahısı yeniləndi (" + repo.getAllStations().size() + " stansiya)";
                    } else {
                        msg = "Siyahı formatı etibarsızdır";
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

    private static String fetchJson(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", UA);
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
