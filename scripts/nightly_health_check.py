#!/usr/bin/env python3
"""
Nightly 616-station health check & self-healer for Changan radio OTA catalog.
Runs via GitHub Actions (.github/workflows/radio-catalog-health.yml) at zero cost.
- Probes every station in app/src/main/assets/stations.json
- If a primary URL fails twice, promotes a working backup URL or heals from
  the station's official site / Radio-Browser API.
- Bumps catalogVersion only when a URL was repaired.
"""
import json, os, re, ssl, socket, time, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

socket.setdefaulttimeout(7.0)
STATIONS_PATH = os.path.join("app", "src", "main", "assets", "stations.json")
UA = "ChanganRadio-HealthBot/2.1"

CTX_NO_VERIFY = ssl.create_default_context()
CTX_NO_VERIFY.check_hostname = False
CTX_NO_VERIFY.verify_mode = ssl.CERT_NONE

STREAM_PAT = re.compile(
    r"https?://[^\s\"'<>]+?(?:/live(?:\.m3u8)?|/stream|\.m3u8|\.mp3|\.aac|shoutcast|icecast)[^\s\"'<>]*",
    re.I,
)

def probe(url):
    for attempt in range(2):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Icy-MetaData": "0"})
            with urllib.request.urlopen(req, timeout=7.0, context=CTX_NO_VERIFY) as r:
                if r.status >= 400:
                    continue
                ct = (r.headers.get("Content-Type") or "").lower()
                if "text/html" in ct:
                    continue
                buf = r.read(256)
                if len(buf) >= 32 and b"<html" not in buf[:64].lower():
                    return True
        except Exception:
            if attempt == 0:
                time.sleep(0.5)
    return False

def heal_station(st):
    # 1. Try existing backups
    for bu in st.get("backups", []):
        if bu != st["url"] and probe(bu):
            return bu
    # 2. Try official site
    site = st.get("site", "")
    if site.startswith("http"):
        try:
            html = urllib.request.urlopen(
                urllib.request.Request(site, headers={"User-Agent": UA}),
                timeout=8.0, context=CTX_NO_VERIFY
            ).read(200000).decode("utf-8", "ignore")
            for u in STREAM_PAT.findall(html):
                if u != st["url"] and not u.endswith((".m3u", ".js", ".css")) and probe(u):
                    return u
        except Exception:
            pass
    # 3. Try Radio-Browser API
    try:
        q = urllib.parse.quote(st["name"])
        cc = st.get("country", "")
        api = f"https://de1.api.radio-browser.info/json/stations/search?name={q}&countrycode={cc}&hidebroken=true&order=votes&reverse=true&limit=6"
        arr = json.loads(urllib.request.urlopen(urllib.request.Request(api, headers={"User-Agent": UA}), timeout=8.0).read().decode("utf-8"))
        for item in arr:
            u = (item.get("url_resolved") or item.get("url") or "").strip()
            if u.startswith("http") and u != st["url"] and not u.endswith((".pls", ".m3u")) and probe(u):
                return u
    except Exception:
        pass
    return None

def main():
    with open(STATIONS_PATH, "r", encoding="utf-8") as f:
        data = json.load(f)

    all_st = data.get("az", []) + data.get("tr", [])
    with ThreadPoolExecutor(max_workers=24) as ex:
        results = list(ex.map(lambda s: (s, probe(s["url"])), all_st))

    dead = [s for s, ok in results if not ok]
    print(f"Health check: {len(all_st) - len(dead)}/{len(all_st)} OK, {len(dead)} dead")

    healed = 0
    for s in dead:
        new_url = heal_station(s)
        if new_url:
            print(f"HEALED {s['id']} ({s['name']}): {s['url']} -> {new_url}")
            old = s["url"]
            s["url"] = new_url
            backups = [b for b in s.get("backups", []) if b != new_url]
            if old not in backups:
                backups.append(old)
            s["backups"] = backups[:3]
            healed += 1
        else:
            print(f"STILL DEAD: {s['id']} ({s['name']}) -> {s['url']}")

    if healed > 0:
        data["catalogVersion"] = int(data.get("catalogVersion", 210)) + 1
        with open(STATIONS_PATH, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        print(f"Updated catalogVersion to {data['catalogVersion']} ({healed} stations healed)")

if __name__ == "__main__":
    main()
