package az.c589.radio.model;

import android.graphics.Color;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class RadioStation {
    public final String id;
    public final String name;
    public final String country;          // "AZ" or "TR"
    public final String freq;             // "104.1 FM", "107.7 FM", "Onlayn"
    public final String category;
    public final String url;
    public final List<String> backupUrls; // Verified failover stream URLs
    public final String officialSite;     // Optional official page for self-healing
    public final String format;           // "MP3", "AAC+", "HLS"
    public final String bitrate;          // "128", "192", ""
    public final String colorHex;
    public final String logoAsset;        // "logos/az_001.webp" or ""
    public final boolean isCustom;

    public RadioStation(String id, String name, String country, String freq,
                        String category, String url, String format,
                        String bitrate, String colorHex, String logoAsset, boolean isCustom) {
        this(id, name, country, freq, category, url, Collections.emptyList(), "",
                format, bitrate, colorHex, logoAsset, isCustom);
    }

    public RadioStation(String id, String name, String country, String freq,
                        String category, String url, List<String> backupUrls, String officialSite,
                        String format, String bitrate, String colorHex, String logoAsset, boolean isCustom) {
        this.id = id;
        this.name = name;
        this.country = country;
        this.freq = freq;
        this.category = category;
        this.url = url != null ? url.trim() : "";
        if (backupUrls != null && !backupUrls.isEmpty()) {
            List<String> clean = new ArrayList<>();
            for (String b : backupUrls) {
                if (b != null) {
                    String t = b.trim();
                    if (!t.isEmpty() && t.startsWith("http") && !t.equals(this.url) && !clean.contains(t)) {
                        clean.add(t);
                    }
                }
            }
            this.backupUrls = Collections.unmodifiableList(clean);
        } else {
            this.backupUrls = Collections.emptyList();
        }
        this.officialSite = officialSite != null ? officialSite.trim() : "";
        this.format = format;
        this.bitrate = bitrate;
        this.colorHex = (colorHex != null && !colorHex.isEmpty()) ? colorHex : "#0EA5E9";
        this.logoAsset = logoAsset != null ? logoAsset : "";
        this.isCustom = isCustom;
    }

    /** Returns ordered deduplicated playback URLs: healed URL (if any), primary URL, then backups. */
    public List<String> getCandidateUrls(String healedUrl) {
        Set<String> set = new LinkedHashSet<>();
        if (healedUrl != null && healedUrl.startsWith("http")) {
            set.add(healedUrl.trim());
        }
        if (url != null && url.startsWith("http")) {
            set.add(url);
        }
        set.addAll(backupUrls);
        return new ArrayList<>(set);
    }

    public int accentColor() {
        try {
            return Color.parseColor(colorHex);
        } catch (Exception e) {
            return 0xFF0EA5E9;
        }
    }

    public String monogram() {
        if (name == null || name.isEmpty()) return "FM";
        String n = name.trim();
        if (n.startsWith("106")) return "106";
        String[] parts = n.replace("Radio ", "").replace("Radyo ", "").split("\\s+");
        if (parts.length >= 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
            return ("" + parts[0].charAt(0) + parts[1].charAt(0)).toUpperCase();
        }
        String clean = parts[0];
        return clean.substring(0, Math.min(3, clean.length())).toUpperCase();
    }
}
