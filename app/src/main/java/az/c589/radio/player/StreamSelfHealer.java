package az.c589.radio.player;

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

import az.c589.radio.model.RadioStation;

/**
 * Autonomous live stream self-healer:
 * 1) Checks the station's official webpage (if configured) for a fresh stream URL.
 * 2) Queries redundant Radio-Browser API mirrors by station name + country code.
 * 3) Live-probes every candidate URL (HTTP 200 + real audio/HLS bytes) before returning it.
 */
public final class StreamSelfHealer {

    public interface Callback {
        void onResolved(String workingUrl);
    }

    private static final String UA = "ChanganRadio/2.1 (Android 9; C589)";
    private static final String[] RB_MIRRORS = {
            "https://de1.api.radio-browser.info",
            "https://fi1.api.radio-browser.info",
            "https://at1.api.radio-browser.info"
    };
    private static final Pattern STREAM_URL_PAT = Pattern.compile(
            "https?://[^\\s\"'<>]+?(?:/live(?:\\.m3u8)?|/stream|\\.m3u8|\\.mp3|\\.aac|shoutcast|icecast)[^\\s\"'<>]*",
            Pattern.CASE_INSENSITIVE
    );

    private StreamSelfHealer() {}

    public static void resolveReplacementAsync(RadioStation station, Set<String> failedUrls, Callback cb) {
        if (station == null || cb == null) return;
        Thread t = new Thread(() -> {
            String found = null;
            try {
                found = resolveSync(station, failedUrls);
            } catch (Throwable ignored) {}
            cb.onResolved(found);
        }, "C589_SelfHeal");
        t.setDaemon(true);
        t.start();
    }

    private static String resolveSync(RadioStation st, Set<String> failedUrls) {
        Set<String> tried = new LinkedHashSet<>();
        if (failedUrls != null) tried.addAll(failedUrls);

        // Pass 1: Official webpage direct stream extraction (e.g. radio.ntv.az)
        if (st.officialSite != null && st.officialSite.startsWith("http")) {
            List<String> siteCands = extractFromOfficialSite(st.officialSite);
            for (String u : siteCands) {
                if (tried.contains(u)) continue;
                tried.add(u);
                if (probeLiveAudio(u)) return u;
            }
        }

        // Pass 2: Global Radio-Browser API lookup (exact name, then ASCII-folded name)
        List<String> queries = buildSearchQueries(st.name);
        for (String q : queries) {
            List<String> rbCands = queryRadioBrowser(q, st.country);
            int checked = 0;
            for (String u : rbCands) {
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
        String html = httpGetText(siteUrl, 5000, 6000, 180_000);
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
        // Strip generic words ("FM", "Radio", "Radyo", "radiosu") for broader match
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

    private static List<String> queryRadioBrowser(String query, String country) {
        List<String> out = new ArrayList<>();
        try {
            String encQ = URLEncoder.encode(query, "UTF-8");
            String cc = ("AZ".equalsIgnoreCase(country) || "TR".equalsIgnoreCase(country))
                    ? country.toUpperCase(Locale.US) : "";
            String path = "/json/stations/search?name=" + encQ
                    + (cc.isEmpty() ? "" : ("&countrycode=" + cc))
                    + "&hidebroken=true&order=votes&reverse=true&limit=8";
            for (String mirror : RB_MIRRORS) {
                String body = httpGetText(mirror + path, 4500, 5000, 120_000);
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
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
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
                if (n < 32) return false;
                // Reject HTML error pages disguised with wrong content-type
                String head = new String(buf, 0, Math.min(n, 64), StandardCharsets.US_ASCII).toLowerCase(Locale.US);
                if (head.contains("<html") || head.contains("<!doctype")) return false;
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
