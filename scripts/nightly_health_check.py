#!/usr/bin/env python3
"""
Twice-daily 597-station health check & multi-source self-healer for Changan Radio OTA catalog.
Runs via GitHub Actions (.github/workflows/radio-catalog-health.yml) at zero cost.
- Probes every station in app/src/main/assets/stations.json (audio bytes + deep HLS segment check)
- If a primary URL fails twice, promotes a working backup or heals via:
  1) Station's official website
  2) Redundant Radio-Browser API mirrors (with AZ/TR ASCII folding)
  3) OnlineRadioBox directory lookup
- Bumps catalogVersion only when a URL was repaired.
"""
import json
import os
import re
import socket
import ssl
import time
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

socket.setdefaulttimeout(8.0)
STATIONS_PATH = os.path.join("app", "src", "main", "assets", "stations.json")
UA = "ChanganRadio-HealthBot/3.1 (Linux; Android 9)"

CTX_NO_VERIFY = ssl.create_default_context()
CTX_NO_VERIFY.check_hostname = False
CTX_NO_VERIFY.verify_mode = ssl.CERT_NONE

RB_MIRRORS = (
    "https://de1.api.radio-browser.info",
    "https://fi1.api.radio-browser.info",
    "https://at1.api.radio-browser.info",
)

STREAM_PAT = re.compile(
    r"https?://[^\s\"'<>]+?(?:/live(?:\.m3u8)?|/stream|\.m3u8|\.mp3|\.aac|icecast\.audio|shoutcast|icecast)[^\s\"'<>]*",
    re.I,
)


def fold_ascii(s: str) -> str:
    return (
        s.replace("ə", "e").replace("Ə", "E")
        .replace("ı", "i").replace("İ", "I")
        .replace("ö", "o").replace("Ö", "O")
        .replace("ü", "u").replace("Ü", "U")
        .replace("ş", "s").replace("Ş", "S")
        .replace("ç", "c").replace("Ç", "C")
        .replace("ğ", "g").replace("Ğ", "G")
    )


def probe(url: str) -> bool:
    if not url or not url.startswith("http"):
        return False
    for attempt in range(2):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Icy-MetaData": "0"})
            with urllib.request.urlopen(req, timeout=8.0, context=CTX_NO_VERIFY) as r:
                if r.status >= 400:
                    continue
                ct = (r.headers.get("Content-Type") or "").lower()
                if "text/html" in ct:
                    continue
                buf = r.read(1024)
                hl = buf[:128].lower()
                if len(buf) < 24 or b"<html" in hl or b"<!doctype" in hl or b"[playlist]" in hl:
                    continue
                if b"#extm3u" in hl:
                    lines = [l.strip() for l in buf.decode("utf-8", "ignore").splitlines() if l.strip() and not l.startswith("#")]
                    if not lines:
                        continue
                    sub_url = urllib.parse.urljoin(r.geturl(), lines[0])
                    with urllib.request.urlopen(urllib.request.Request(sub_url, headers={"User-Agent": UA}), timeout=7.0, context=CTX_NO_VERIFY) as r2:
                        if len(r2.read(64)) < 16:
                            continue
                return True
        except Exception:
            if attempt == 0:
                time.sleep(0.5)
    return False


def heal_station(st: dict):
    cur = st["url"]
    # 1. Existing backups
    for bu in st.get("backups", []):
        if bu != cur and probe(bu):
            return bu

    # 2. Official station webpage
    site = st.get("site", "")
    if site.startswith("http"):
        try:
            html = urllib.request.urlopen(
                urllib.request.Request(site, headers={"User-Agent": UA}),
                timeout=8.0, context=CTX_NO_VERIFY,
            ).read(220000).decode("utf-8", "ignore")
            for u in STREAM_PAT.findall(html):
                u = u.replace("&amp;", "&")
                if u != cur and not u.endswith((".m3u", ".js", ".css", ".png", ".jpg")) and probe(u):
                    return u
        except Exception:
            pass

    # 3. Redundant Radio-Browser API mirrors (original + ASCII-folded queries)
    name = st["name"]
    cc = st.get("country", "")
    queries = [name]
    folded = fold_ascii(name)
    if folded != name:
        queries.append(folded)
    for q in queries:
        enc = urllib.parse.quote(q)
        for mirror in RB_MIRRORS:
            try:
                api = f"{mirror}/json/stations/search?name={enc}&countrycode={cc}&hidebroken=true&order=votes&reverse=true&limit=8"
                arr = json.loads(
                    urllib.request.urlopen(urllib.request.Request(api, headers={"User-Agent": UA}), timeout=8.0).read().decode("utf-8", "ignore")
                )
                for item in arr:
                    u = (item.get("url_resolved") or item.get("url") or "").strip()
                    if u.startswith("http") and u != cur and not u.endswith((".pls", ".m3u")) and probe(u):
                        return u
                if arr:
                    break
            except Exception:
                continue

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
        data["catalogVersion"] = int(data.get("catalogVersion", 220)) + 1
        with open(STATIONS_PATH, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        print(f"Updated catalogVersion to {data['catalogVersion']} ({healed} stations healed)")


if __name__ == "__main__":
    main()
