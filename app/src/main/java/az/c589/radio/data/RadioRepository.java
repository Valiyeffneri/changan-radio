package az.c589.radio.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import az.c589.radio.model.RadioStation;
import az.c589.radio.model.StationGroup;

public final class RadioRepository {

    public static final int THEME_AMOLED = 0;   // Tünd rejim (#000000)
    public static final int THEME_DARK = 1;     // Qaranlıq rejim (#0A101F)
    public static final int THEME_LIGHT = 2;    // Açıq rejim (#EEF2F7)

    private static final String PREFS = "changan_radio_prefs";
    private static final String KEY_FAVS = "favorites_json";
    private static final String KEY_GROUPS = "groups_v2_json";
    private static final String KEY_CUSTOM = "custom_stations_json";
    private static final String KEY_RECENTS = "recents_json";
    private static final String KEY_SONGS = "song_history_json";
    private static final String KEY_THEME = "theme_mode";
    private static final String KEY_LAST_ID = "last_station_id";
    private static final String KEY_AUTOPLAY = "autoplay_on_start";
    private static final String KEY_KEEP_SCREEN = "keep_screen_on";
    private static final String KEY_EQ_ENABLED = "eq_enabled";
    private static final String KEY_EQ_PRESET = "eq_preset";
    private static final String KEY_EQ_BANDS = "eq_custom_bands";
    private static final String KEY_BASS_STRENGTH = "bass_strength";
    private static final String KEY_LOUDNESS_GAIN = "loudness_gain";
    private static final String KEY_HEALED_URLS = "healed_urls_json";
    private static final String KEY_OTA_URL = "ota_catalog_url";
    private static final String KEY_OTA_LAST_SYNC = "ota_last_sync_ms";
    private static final String OTA_FILE_NAME = "stations_ota.json";
    public static final String DEFAULT_OTA_URL =
            "https://raw.githubusercontent.com/Valiyeffneri/changan-radio/main/app/src/main/assets/stations.json";

    private static RadioRepository sInstance;
    private final Context appCtx;
    private final SharedPreferences prefs;
    private final List<RadioStation> builtInAz = new ArrayList<>();
    private final List<RadioStation> builtInTr = new ArrayList<>();
    private final List<RadioStation> customStations = new ArrayList<>();
    private volatile Map<String, RadioStation> byId = new LinkedHashMap<>();
    private final Map<String, String> healedUrls = new LinkedHashMap<>();
    private final List<String> favoriteIds = new ArrayList<>();
    private final List<String> recentIds = new ArrayList<>();
    private final List<String> songHistory = new ArrayList<>();
    private final List<StationGroup> groups = new ArrayList<>();
    private volatile int catalogVersion = 1;

    public static synchronized RadioRepository get(Context ctx) {
        if (sInstance == null) {
            sInstance = new RadioRepository(ctx.getApplicationContext());
        }
        return sInstance;
    }

    private RadioRepository(Context ctx) {
        this.appCtx = ctx;
        this.prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        loadBuiltIn();
        loadHealedUrls();
        loadCustomStations();
        rebuildIndex();
        loadFavorites();
        loadRecents();
        loadSongHistory();
        loadGroups();
    }

    private String readStreamUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private void loadBuiltIn() {
        builtInAz.clear();
        builtInTr.clear();
        JSONObject bundledRoot = null;
        try (InputStream is = appCtx.getAssets().open("stations.json")) {
            bundledRoot = new JSONObject(readStreamUtf8(is));
        } catch (Exception ignored) {}

        JSONObject otaRoot = null;
        File otaFile = new File(appCtx.getFilesDir(), OTA_FILE_NAME);
        if (otaFile.exists() && otaFile.length() > 1024) {
            try (InputStream is = new FileInputStream(otaFile)) {
                JSONObject cand = new JSONObject(readStreamUtf8(is));
                JSONArray az = cand.optJSONArray("az");
                JSONArray tr = cand.optJSONArray("tr");
                if (az != null && tr != null && az.length() >= 20 && tr.length() >= 200) {
                    otaRoot = cand;
                }
            } catch (Exception ignored) {}
        }

        int bundledVer = bundledRoot != null ? bundledRoot.optInt("catalogVersion", 1) : 0;
        int otaVer = otaRoot != null ? otaRoot.optInt("catalogVersion", 1) : -1;
        JSONObject chosen = (otaRoot != null && otaVer >= bundledVer) ? otaRoot : bundledRoot;
        if (chosen != null) {
            catalogVersion = chosen.optInt("catalogVersion", 1);
            parseArray(chosen.optJSONArray("az"), builtInAz, false);
            parseArray(chosen.optJSONArray("tr"), builtInTr, false);
        }
    }

    public synchronized boolean applyOtaCatalogJson(String jsonText) {
        if (jsonText == null || jsonText.length() < 1024) return false;
        try {
            JSONObject root = new JSONObject(jsonText);
            JSONArray az = root.optJSONArray("az");
            JSONArray tr = root.optJSONArray("tr");
            if (az == null || tr == null || az.length() < 20 || tr.length() < 200) return false;

            if (root.optInt("catalogVersion", -1) < catalogVersion) return false;
            List<RadioStation> nextAz = new ArrayList<>(), nextTr = new ArrayList<>();
            parseArray(az, nextAz, false);
            parseArray(tr, nextTr, false);
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (List<RadioStation> list : java.util.Arrays.asList(nextAz, nextTr)) {
                for (RadioStation station : list) {
                    if (station.id.isEmpty() || !ids.add(station.id) || station.name.trim().isEmpty()
                            || !(station.url.startsWith("https://") || station.url.startsWith("http://"))) return false;
                }
            }
            if (nextAz.size() < 20 || nextTr.size() < 200) return false;
            File tmp = new File(appCtx.getFilesDir(), OTA_FILE_NAME + ".tmp");
            File target = new File(appCtx.getFilesDir(), OTA_FILE_NAME);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(jsonText.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            if (!tmp.renameTo(target)) return false;

            builtInAz.clear();
            builtInTr.clear();
            catalogVersion = root.optInt("catalogVersion", catalogVersion + 1);
            builtInAz.addAll(nextAz);
            builtInTr.addAll(nextTr);
            rebuildIndex();
            // Clear stale self-healed overrides when a fresh verified catalog arrives
            healedUrls.clear();
            prefs.edit()
                    .remove(KEY_HEALED_URLS)
                    .putLong(KEY_OTA_LAST_SYNC, System.currentTimeMillis())
                    .apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void loadHealedUrls() {
        healedUrls.clear();
        String raw = prefs.getString(KEY_HEALED_URLS, null);
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(raw);
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k);
                if (v != null && v.startsWith("http")) healedUrls.put(k, v);
            }
        } catch (Exception ignored) {}
    }

    public synchronized String getHealedUrl(String stationId) {
        return stationId != null ? healedUrls.get(stationId) : null;
    }

    public synchronized void saveHealedUrl(String stationId, String url) {
        if (stationId == null || url == null || !url.startsWith("http")) return;
        healedUrls.put(stationId, url.trim());
        persistHealedUrls();
    }

    public synchronized void clearHealedUrl(String stationId) {
        if (stationId != null && healedUrls.remove(stationId) != null) {
            persistHealedUrls();
        }
    }

    private void persistHealedUrls() {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, String> e : healedUrls.entrySet()) {
            try { o.put(e.getKey(), e.getValue()); } catch (Exception ignored) {}
        }
        prefs.edit().putString(KEY_HEALED_URLS, o.toString()).apply();
    }

    public int getCatalogVersion() { return catalogVersion; }
    public String getOtaUrl() { return prefs.getString(KEY_OTA_URL, DEFAULT_OTA_URL); }
    public void setOtaUrl(String u) {
        if (u != null && u.trim().startsWith("http")) {
            prefs.edit().putString(KEY_OTA_URL, u.trim()).apply();
        }
    }
    public long getLastOtaSyncMs() { return prefs.getLong(KEY_OTA_LAST_SYNC, 0L); }
    public void markOtaSyncAttempted() { prefs.edit().putLong(KEY_OTA_LAST_SYNC, System.currentTimeMillis()).apply(); }

    private void parseArray(JSONArray arr, List<RadioStation> out, boolean custom) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            List<String> backups = new ArrayList<>();
            JSONArray bArr = o.optJSONArray("backups");
            if (bArr != null) {
                for (int j = 0; j < bArr.length(); j++) {
                    String bu = bArr.optString(j);
                    if (bu != null && bu.startsWith("http")) backups.add(bu);
                }
            }
            out.add(new RadioStation(
                    o.optString("id"),
                    o.optString("name"),
                    o.optString("country", "AZ"),
                    o.optString("freq", "Onlayn"),
                    o.optString("category", "Pop və hit"),
                    o.optString("url"),
                    backups,
                    o.optString("site", ""),
                    o.optString("format", "MP3"),
                    o.optString("bitrate", ""),
                    o.optString("color", "#0EA5E9"),
                    o.optString("logo", ""),
                    custom
            ));
        }
    }

    private void loadCustomStations() {
        customStations.clear();
        String raw = prefs.getString(KEY_CUSTOM, null);
        if (raw == null || raw.isEmpty()) return;
        try {
            parseArray(new JSONArray(raw), customStations, true);
        } catch (Exception ignored) {}
    }

    private void saveCustomStations() {
        JSONArray arr = new JSONArray();
        for (RadioStation s : customStations) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name);
                o.put("country", s.country);
                o.put("freq", s.freq);
                o.put("category", s.category);
                o.put("url", s.url);
                o.put("format", s.format);
                o.put("bitrate", s.bitrate);
                o.put("color", s.colorHex);
                arr.put(o);
            } catch (Exception ignored) {}
        }
        prefs.edit().putString(KEY_CUSTOM, arr.toString()).apply();
    }

    private void rebuildIndex() {
        Map<String, RadioStation> index = new LinkedHashMap<>();
        for (RadioStation s : builtInAz) index.put(s.id, s);
        for (RadioStation s : builtInTr) index.put(s.id, s);
        for (RadioStation s : customStations) index.put(s.id, s);
        byId = index;
    }

    private void loadFavorites() {
        favoriteIds.clear();
        String raw = prefs.getString(KEY_FAVS, null);
        if (raw == null) {
            addFavIfExists("az_001"); // Naxçıvan radiosu
            addFavIfExists("az_006"); // AVTO FM
            addFavIfExists("az_004"); // 106 FM
            addFavIfExists("az_002"); // İctimai radio
            addFavIfExists("tr_001"); // Kral FM
            addFavIfExists("tr_003"); // PowerTürk FM
            saveFavorites();
            return;
        }
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                String id = a.optString(i);
                if (byId.containsKey(id) && !favoriteIds.contains(id)) favoriteIds.add(id);
            }
        } catch (Exception ignored) {}
    }

    private void addFavIfExists(String id) {
        if (byId.containsKey(id) && !favoriteIds.contains(id)) favoriteIds.add(id);
    }

    private void saveFavorites() {
        JSONArray a = new JSONArray();
        for (String id : favoriteIds) a.put(id);
        prefs.edit().putString(KEY_FAVS, a.toString()).apply();
    }

    private void loadRecents() {
        recentIds.clear();
        String raw = prefs.getString(KEY_RECENTS, null);
        if (raw == null) return;
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                String id = a.optString(i);
                if (byId.containsKey(id) && !recentIds.contains(id)) recentIds.add(id);
            }
        } catch (Exception ignored) {}
    }

    private void saveRecents() {
        JSONArray a = new JSONArray();
        for (String id : recentIds) a.put(id);
        prefs.edit().putString(KEY_RECENTS, a.toString()).apply();
    }

    private void loadSongHistory() {
        songHistory.clear();
        String raw = prefs.getString(KEY_SONGS, null);
        if (raw == null) return;
        try {
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                String entry = a.optString(i);
                if (entry != null && !entry.isEmpty()) songHistory.add(entry);
            }
        } catch (Exception ignored) {}
    }

    public void recordSong(String stationName, String track) {
        if (track == null) return;
        String clean = track.trim();
        if (clean.length() < 4 || clean.equalsIgnoreCase(stationName) || clean.equals("-")) return;
        String entry = clean + "  ·  " + stationName;
        songHistory.remove(entry);
        songHistory.add(0, entry);
        while (songHistory.size() > 15) songHistory.remove(songHistory.size() - 1);
        JSONArray a = new JSONArray();
        for (String s : songHistory) a.put(s);
        prefs.edit().putString(KEY_SONGS, a.toString()).apply();
    }

    public List<String> getSongHistory() {
        return new ArrayList<>(songHistory);
    }

    private void loadGroups() {
        groups.clear();
        String raw = prefs.getString(KEY_GROUPS, null);
        if (raw == null) {
            StationGroup gDrive = new StationGroup("grp_drive", "Yol və sürüş", "");
            addGroupIds(gDrive, "az_006", "az_004", "az_005", "az_010", "az_011", "tr_003", "tr_002", "tr_014", "tr_015");
            StationGroup gNational = new StationGroup("grp_national", "Naxçıvan və milli", "");
            addGroupIds(gNational, "az_001", "az_002", "az_003", "az_040", "az_017", "az_024", "az_016");
            StationGroup gNight = new StationGroup("grp_night", "Gecə və sakit", "");
            addGroupIds(gNight, "az_026", "az_025", "az_027", "tr_016", "tr_017", "tr_005", "tr_040", "tr_048");
            StationGroup gArabesk = new StationGroup("grp_arabesk", "Arabesk və damar", "");
            addGroupIds(gArabesk, "tr_001", "tr_028", "tr_030", "tr_044", "tr_045", "tr_159", "tr_065");
            groups.add(gDrive);
            groups.add(gNational);
            groups.add(gNight);
            groups.add(gArabesk);
            saveGroups();
            return;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                StationGroup g = new StationGroup(o.optString("id"), o.optString("name"), "");
                JSONArray ids = o.optJSONArray("ids");
                if (ids != null) {
                    for (int j = 0; j < ids.length(); j++) {
                        String sid = ids.optString(j);
                        if (byId.containsKey(sid) && !g.stationIds.contains(sid)) g.stationIds.add(sid);
                    }
                }
                groups.add(g);
            }
        } catch (Exception ignored) {}
    }

    private void addGroupIds(StationGroup g, String... ids) {
        for (String id : ids) {
            if (byId.containsKey(id) && !g.stationIds.contains(id)) g.stationIds.add(id);
        }
    }

    public void saveGroups() {
        JSONArray arr = new JSONArray();
        for (StationGroup g : groups) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", g.id);
                o.put("name", g.name);
                JSONArray ids = new JSONArray();
                for (String sid : g.stationIds) ids.put(sid);
                o.put("ids", ids);
                arr.put(o);
            } catch (Exception ignored) {}
        }
        prefs.edit().putString(KEY_GROUPS, arr.toString()).apply();
    }

    public synchronized List<RadioStation> getAzStations() {
        List<RadioStation> res = new ArrayList<>(builtInAz);
        for (RadioStation s : customStations) if ("AZ".equals(s.country)) res.add(0, s);
        return res;
    }

    public synchronized List<RadioStation> getTrStations() {
        List<RadioStation> res = new ArrayList<>(builtInTr);
        for (RadioStation s : customStations) if ("TR".equals(s.country)) res.add(0, s);
        return res;
    }

    public synchronized List<RadioStation> getAllStations() {
        List<RadioStation> res = new ArrayList<>(byId.size());
        res.addAll(getAzStations());
        res.addAll(getTrStations());
        return res;
    }

    public List<String> getCategoriesForCountry(String country) {
        Set<String> cats = new LinkedHashSet<>();
        cats.add("Hamısı");
        List<RadioStation> list = "AZ".equals(country) ? getAzStations() : getTrStations();
        for (RadioStation s : list) cats.add(s.category);
        return new ArrayList<>(cats);
    }

    public RadioStation findById(String id) {
        return id != null ? byId.get(id) : null;
    }

    public boolean isFavorite(String id) {
        return favoriteIds.contains(id);
    }

    public boolean toggleFavorite(String id) {
        if (favoriteIds.contains(id)) {
            favoriteIds.remove(id);
            saveFavorites();
            return false;
        } else {
            favoriteIds.add(0, id);
            saveFavorites();
            return true;
        }
    }

    public List<RadioStation> getFavorites() {
        List<RadioStation> out = new ArrayList<>();
        for (String id : favoriteIds) {
            RadioStation s = byId.get(id);
            if (s != null) out.add(s);
        }
        return out;
    }

    public void markPlayed(String id) {
        if (id == null || !byId.containsKey(id)) return;
        prefs.edit().putString(KEY_LAST_ID, id).apply();
        recentIds.remove(id);
        recentIds.add(0, id);
        while (recentIds.size() > 16) recentIds.remove(recentIds.size() - 1);
        saveRecents();
    }

    public List<RadioStation> getRecents() {
        List<RadioStation> out = new ArrayList<>();
        for (String id : recentIds) {
            RadioStation s = byId.get(id);
            if (s != null) out.add(s);
        }
        return out;
    }

    public synchronized RadioStation getLastStation() {
        String id = prefs.getString(KEY_LAST_ID, null);
        RadioStation s = findById(id);
        if (s != null) return s;
        return builtInAz.isEmpty() ? null : builtInAz.get(0);
    }

    public List<StationGroup> getGroups() { return groups; }

    public StationGroup createGroup(String name, String icon) {
        StationGroup g = new StationGroup("grp_" + System.currentTimeMillis(), name.trim(), "");
        groups.add(g);
        saveGroups();
        return g;
    }

    public void deleteGroup(String groupId) {
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).id.equals(groupId)) {
                groups.remove(i);
                saveGroups();
                return;
            }
        }
    }

    public void toggleStationInGroup(String groupId, String stationId) {
        for (StationGroup g : groups) {
            if (g.id.equals(groupId)) {
                if (g.stationIds.contains(stationId)) g.stationIds.remove(stationId);
                else g.stationIds.add(stationId);
                saveGroups();
                return;
            }
        }
    }

    public List<RadioStation> getStationsInGroup(StationGroup g) {
        List<RadioStation> out = new ArrayList<>();
        if (g == null) return out;
        for (String id : g.stationIds) {
            RadioStation s = byId.get(id);
            if (s != null) out.add(s);
        }
        return out;
    }

    public synchronized RadioStation addCustomStation(String name, String country, String freq, String category, String url) {
        String id = "custom_" + System.currentTimeMillis();
        String fmt = url.toLowerCase().contains(".m3u8") ? "HLS" : "MP3";
        RadioStation s = new RadioStation(id, name.trim(), country,
                freq.trim().isEmpty() ? "Onlayn" : freq.trim(),
                category, url.trim(), fmt, "", "#0EA5E9", "", true);
        customStations.add(0, s);
        rebuildIndex();
        saveCustomStations();
        return s;
    }

    public synchronized void deleteCustomStation(String id) {
        for (int i = 0; i < customStations.size(); i++) {
            if (customStations.get(i).id.equals(id)) {
                customStations.remove(i);
                favoriteIds.remove(id);
                recentIds.remove(id);
                for (StationGroup g : groups) g.stationIds.remove(id);
                rebuildIndex();
                saveCustomStations();
                saveFavorites();
                saveRecents();
                saveGroups();
                return;
            }
        }
    }

    public int getThemeMode() { return prefs.getInt(KEY_THEME, THEME_AMOLED); }
    public void setThemeMode(int m) { prefs.edit().putInt(KEY_THEME, m).apply(); }
    public boolean isAutoPlayOnStart() { return prefs.getBoolean(KEY_AUTOPLAY, true); }
    public void setAutoPlayOnStart(boolean v) { prefs.edit().putBoolean(KEY_AUTOPLAY, v).apply(); }
    public boolean isKeepScreenOn() { return prefs.getBoolean(KEY_KEEP_SCREEN, false); }
    public void setKeepScreenOn(boolean v) { prefs.edit().putBoolean(KEY_KEEP_SCREEN, v).apply(); }

    public boolean isEqEnabled() { return prefs.getBoolean(KEY_EQ_ENABLED, true); }
    public void setEqEnabled(boolean v) { prefs.edit().putBoolean(KEY_EQ_ENABLED, v).apply(); }
    public int getEqPreset() { return prefs.getInt(KEY_EQ_PRESET, 1); } // Default: Avto dinamik
    public void setEqPreset(int p) { prefs.edit().putInt(KEY_EQ_PRESET, p).apply(); }
    public int getBassStrength() { return prefs.getInt(KEY_BASS_STRENGTH, 250); }
    public void setBassStrength(int b) { prefs.edit().putInt(KEY_BASS_STRENGTH, Math.max(0, Math.min(1000, b))).apply(); }
    public int getLoudnessGain() { return prefs.getInt(KEY_LOUDNESS_GAIN, 180); }
    public void setLoudnessGain(int mb) { prefs.edit().putInt(KEY_LOUDNESS_GAIN, Math.max(0, Math.min(600, mb))).apply(); }

    public short[] getCustomEqBands() {
        short[] res = {0, 0, 0, 0, 0};
        String raw = prefs.getString(KEY_EQ_BANDS, null);
        if (raw == null || raw.isEmpty()) return res;
        String[] parts = raw.split(",");
        for (int i = 0; i < Math.min(5, parts.length); i++) {
            try { res[i] = Short.parseShort(parts[i].trim()); } catch (Exception ignored) {}
        }
        return res;
    }

    public void setCustomEqBands(short[] bands) {
        if (bands == null || bands.length < 5) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (i > 0) sb.append(',');
            sb.append(bands[i]);
        }
        prefs.edit().putString(KEY_EQ_BANDS, sb.toString()).apply();
    }
}
