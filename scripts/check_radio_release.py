"""Offline checks for a built Changan Radio APK. Run with Python 3 and a JDK."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
from urllib.parse import urlsplit
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
APK = ROOT / "app/build/outputs/apk/release/app-release.apk"
MODEL = ROOT / "app/src/main/java/az/c589/radio/model/RadioStation.java"


def check_catalog():
    ids = set()
    with ZipFile(APK) as apk:
        catalog = json.loads(apk.read("assets/stations.json"))
        for country in ("az", "tr"):
            stations = catalog[country]
            assert stations, country
            for station in stations:
                key = station["id"]
                assert key and key not in ids, key
                ids.add(key)
                assert station["name"].strip() and station["country"] == country.upper(), key
                for link in [station["url"], *station.get("backups", [])]:
                    url = urlsplit(link)
                    assert url.scheme in ("https", "http") and url.hostname, key
                if station.get("logo"):
                    assert apk.getinfo("assets/" + station["logo"]).file_size > 0, key
    print(f"Catalog OK: {len(ids)} unique stations")


def check_candidates():
    sdk = Path(os.environ.get("ANDROID_HOME") or Path.home() / "AppData/Local/Android/Sdk")
    android = sdk / "platforms/android-34/android.jar"
    with tempfile.TemporaryDirectory() as folder:
        test = Path(folder) / "RadioTest.java"
        test.write_text("""
package az.c589.radio;
import az.c589.radio.model.RadioStation;
import java.util.Arrays;
public class RadioTest {
    public static void main(String[] args) {
        String a = "https://radio.test/primary", b = "http://radio.test/backup";
        String healed = "https://radio.test/new";
        RadioStation s = new RadioStation("1", "106 FM", "AZ", "106", "", a,
            Arrays.asList(b, b, a), "", "MP3", "", "", "", false);
        assert s.getCandidateUrls(null).equals(Arrays.asList(a, b));
        assert s.getCandidateUrls(healed).equals(Arrays.asList(healed, a, b));
        assert s.getCandidateUrls(b).equals(Arrays.asList(b, a));
        assert s.getCandidateUrls("invalid").equals(Arrays.asList(a, b));
        assert s.monogram().equals("106");
        assert new RadioSearch("106 FM").exact(s);
        assert !new RadioSearch("FM").matches(new RadioStation("2", "Jazz", "TR", "94", "", a, "MP3", "", "", "", false));
        RadioStation x = new RadioStation("3", "Xəzər FM", "AZ", "103.0 FM", "Pop və hit", a, "MP3", "", "", "", false);
        assert new RadioSearch("xezer").exact(x);
        assert new RadioSearch("103,0").exact(x);
        assert new RadioSearch("pop").matches(x);
        assert !new RadioSearch("rok").matches(x);
        assert RadioWords.fold("Xəzər FM-i aç!").equals("xezer fm ac");
        assert RadioWords.number("taymer on bes deqiqe") == 15;
        assert RadioWords.number("ikinci neticeni oxut") == 2;
        assert RadioWords.number("taymer 30 deqiqe") == 30;
    }
}
""", encoding="utf-8")
        subprocess.run(["javac", "-encoding", "UTF-8", "-cp", android, "-d", folder, MODEL, MODEL.parent.parent / "RadioWords.java", MODEL.parent.parent / "RadioSearch.java", test], check=True)
        subprocess.run(["java", "-ea", "-cp", os.pathsep.join((folder, str(android))), "az.c589.radio.RadioTest"], check=True)
    print("Station fallback, search, frequency and Azerbaijani voice normalization OK")


if __name__ == "__main__":
    check_catalog()
    check_candidates()
