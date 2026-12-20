package az.c589.radio.player;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import az.c589.radio.data.RadioRepository;
import az.c589.radio.data.StationCatalogUpdater;
import az.c589.radio.model.RadioStation;

/**
 * Multi-layer autonomous live stream self-healer:
 * 0) Pulls the latest GitHub OTA catalog if a fresher repaired URL was published.
 * 1) Extracts live streams from the station's official webpage (e.g. 90fm.az, ntv.az).
 * 2) Queries redundant Radio-Browser API mirrors by station name + country code.
 * 3) Live-probes every candidate URL (HTTP 200 + real audio/HLS bytes) before returning it.
 */
public final class StreamSelfHealer {

    public interface Callback {
        void onResolved(String workingUrl);
    }

    private static final String UA = "ChanganRadio/3.1 (Android 9; C589)";
    private static final String[] RB_MIRRORS = {
            "https://de1.api.radio-browser.info",
            "https://fi1.api.radio-browser.info",
            "https://at1.api.radio-browser.info"
    };
    private static final Pattern STREAM_URL_PAT = Pattern.compile(
            "https?://[^\\s\"'<>]+?(?:/live(?:\\.m3u8)?|/stream|\\.m3u8|\\.mp3|\\.aac|icecast\\.audio|shoutcast|icecast)[^\\s\"'<>]*",
            Pattern.CASE_INSENSITIVE
    );

    private StreamSelfHealer() {}

    public static void resolveReplacementAsync(Context ctx, RadioStation station, Set<String> failedUrls, Callback cb) {
        if (station == null || cb == null) return;
        final Context appCtx = ctx != null ? ctx.getApplicationContext() : null;
        Thread t = new Thread(() -> {
            String found = null;
            try {
                found = resolveSync(appCtx, station, failedUrls);
            } catch (Throwable ignored) {}
            cb.onResolved(found);
        }, "C589_SelfHeal");
        t.setDaemon(true);
        t.start();
    }

    private static String resolveSync(Context appCtx, RadioStation st, Set<String> failedUrls) {
        long deadline = SystemClock.elapsedRealtime() + 13_000L;
        Set<String> tried = new LinkedHashSet<>();
        if (failedUrls != null) tried.addAll(failedUrls);

        // Pass 0: Check GitHub OTA catalog for a freshly healed URL from the twice-daily health bot
        if (appCtx != null && SystemClock.elapsedRealtime() < deadline) {
            try {
                if (StationCatalogUpdater.syncBlockingIfPossible(appCtx)) {
                    RadioStation fresh = RadioRepository.get(appCtx).findById(st.id);
                    if (fresh != null) {
                        for (String u : fresh.getCandidateUrls(null)) {
                            if (SystemClock.elapsedRealtime() >= deadline) return null;
                            if (tried.contains(u)) continue;
                            tried.add(u);
                            if (probeLiveAudio(u)) return u;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // Pass 1: Official webpage direct stream extraction (e.g. 90fm.az, radio.ntv.az)
        if (st.officialSite != null && st.officialSite.startsWith("http")
                && SystemClock.elapsedRealtime() < deadline) {
            List<String> siteCands = extractFromOfficialSite(st.officialSite);
            for (String u : siteCands) {
                if (SystemClock.elapsedRealtime() >= deadline) return null;
                if (tried.contains(u)) continue;
                tried.add(u);
                if (probeLiveAudio(u)) return u;
            }
        }

        // Pass 2: Global Radio-Browser API lookup (exact name, then ASCII-folded name)
        List<String> queries = buildSearchQueries(st.name);
        for (String q : queries) {
            if (SystemClock.elapsedRealtime() >= deadline) return null;
            List<String> rbCands = queryRadioBrowser(q, st.country, deadline);
            int checked = 0;
            for (String u : rbCands) {
                if (SystemClock.elapsedRealtime() >= deadline) return null;
                if (tried.contains(u)) continue;
                tried.add(u);
                checked++;
                if (probeLiveAudio(u)) return u;
                if (checked >= 4) break;
            }
        }
        return null;
    }

    private static List<String> extractFromOfficialSite(String siteUrl) {
        List<String> out = new ArrayList<>();
        String html = httpGetText(siteUrl, 4500, 5000, 180_000);
        if (html == null || html.isEmpty()) return out;
        Matcher m = STREAM_URL_PAT.matcher(html);
        while (m.find()) {
            String u = m.group().replace("&amp;", "&");
            if (u.endsWith(".m3u") || u.endsWith(".js") || u.endsWith(".css") || u.endsWith(".png")) continue;
            if (!out.contains(u)) out.add(u);
            if (out.size() >= 6) break;
        }
        return out;
    }

    private static List<String> buildSearchQueries(String name) {
        List<String> out = new ArrayList<>();
        if (name == null) return out;
        String trimmed = name.trim();
        if (!trimmed.isEmpty()) out.add(trimmed);
        String folded = foldAscii(trimmed);
        if (!folded.isEmpty() && !folded.equalsIgnoreCase(trimmed)) out.add(folded);
        String core = folded.replaceAll("(?i)\\b(fm|radio|radyo|radiosu|radyosu)\\b", "").trim()
                .replaceAll("\\s+", " ");
        if (core.length() >= 4 && !out.contains(core)) out.add(core);
        return out;
    }

    private static String foldAscii(String s) {
        return s.replace('ə', 'e').replace('Ə', 'E')
                .replace('ı', 'i').replace('İ', 'I')
                .replace('ö', 'o').replace('Ö', 'O')
                .replace('ü', 'u').replace('Ü', 'U')
                .replace('ş', 's').replace('Ş', 'S')
                .replace('ç', 'c').replace('Ç', 'C')
                .replace('ğ', 'g').replace('Ğ', 'G');
    }

    private static List<String> queryRadioBrowser(String query, String country, long deadline) {
        List<String> out = new ArrayList<>();
        try {
            String encQ = URLEncoder.encode(query, "UTF-8");
            String cc = ("AZ".equalsIgnoreCase(country) || "TR".equalsIgnoreCase(country))
                    ? country.toUpperCase(Locale.US) : "";
            String path = "/json/stations/search?name=" + encQ
                    + (cc.isEmpty() ? "" : ("&countrycode=" + cc))
                    + "&hidebroken=true&order=votes&reverse=true&limit=8";
            for (String mirror : RB_MIRRORS) {
                if (SystemClock.elapsedRealtime() >= deadline) break;
                String body = httpGetText(mirror + path, 4000, 4500, 120_000);
                if (body == null || body.isEmpty()) continue;
                JSONArray arr = new JSONArray(body);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String u = o.optString("url_resolved", "");
                    if (u.isEmpty()) u = o.optString("url", "");
                    if (u.startsWith("http") && !u.endsWith(".pls") && !u.endsWith(".m3u") && !out.contains(u)) {
                        out.add(u);
                    }
                }
                if (!out.isEmpty()) return out;
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static boolean probeLiveAudio(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Icy-MetaData", "0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return false;
            String ct = conn.getContentType();
            String ctLow = ct != null ? ct.toLowerCase(Locale.US) : "";
            if (ctLow.contains("text/html")) return false;
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[512];
                int n = is.read(buf);
                if (n < 24) return false;
                String head = new String(buf, 0, Math.min(n, 80), StandardCharsets.US_ASCII).toLowerCase(Locale.US);
                if (head.contains("<html") || head.contains("<!doctype") || head.contains("[playlist]")) return false;
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpGetText(String urlStr, int connMs, int readMs, int maxBytes) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(connMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("User-Agent", UA);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0 && total < maxBytes) {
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
