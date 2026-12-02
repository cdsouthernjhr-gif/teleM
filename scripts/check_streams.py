#!/usr/bin/env python3
"""Stream health check for database/channels.json (no third-party packages).

HLS : master playlist -> first variant -> NEWEST media segment (Range request)
Radio (audio): at least 16 KB of audio must actually arrive (redirects followed)
DASH: manifest must parse, must not be DRM-protected, and one segment must load
A plain HTTP 200 is never enough.

  python3 scripts/check_streams.py               # report only
  python3 scripts/check_streams.py --write       # update availability/last_checked
  python3 scripts/check_streams.py --prune       # also REMOVE channels that are not ONLINE
                                                 # and channels without a stream URL
Results depend on where it runs (geo-blocking): run it from Malaysia.
"""
import json, re, sys, time, datetime, urllib.request, urllib.error, urllib.parse

UA = "SmartIPTV-Multiplayer/2.0 (stream-check)"

def get(url, rng=None, timeout=15):
    req = urllib.request.Request(url, headers={"User-Agent": UA, **({"Range": rng} if rng else {})})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.geturl(), r.read(65536 if rng is None else 4096)

def check_hls(url):
    code, final, body = get(url)
    text = body.decode("utf-8", "replace")
    if not text.lstrip("﻿").startswith("#EXTM3U"):
        return "UNKNOWN", "not an HLS playlist"
    if "#EXT-X-STREAM-INF" in text:
        lines = text.splitlines()
        variant = next((lines[j].strip() for i, l in enumerate(lines) if l.startswith("#EXT-X-STREAM-INF")
                        for j in range(i + 1, len(lines)) if lines[j].strip() and not lines[j].startswith("#")), None)
        if not variant: return "UNKNOWN", "master without variants"
        vurl = urllib.parse.urljoin(final, variant)
        code, final, body = get(vurl); text = body.decode("utf-8", "replace")
    segs = [l.strip() for l in text.splitlines() if l.strip() and not l.startswith("#")]
    if not segs: return "OFFLINE", "playlist has no segments"
    code, _, _ = get(urllib.parse.urljoin(final, segs[-1]), "bytes=0-2047")
    return ("ONLINE", "playlist + newest segment OK") if code in (200, 206) else ("OFFLINE", f"segment HTTP {code}")

def check_dash(url):
    code, final, body = get(url, timeout=20)
    text = body.decode("utf-8", "replace")
    if "<MPD" not in text: return "UNKNOWN", "not a DASH manifest"
    if "ContentProtection" in text: return "UNKNOWN", "DRM-protected (not supported in the built-in list)"
    m = re.search(r'initialization="([^"]+)"', text)
    rep = re.search(r'<Representation[^>]*id="([^"]+)"', text)
    if m and rep:
        init = m.group(1).replace("$RepresentationID$", rep.group(1))
        c, _, _ = get(urllib.parse.urljoin(final, init), "bytes=0-2047")
        if c not in (200, 206): return "OFFLINE", f"init segment HTTP {c}"
    return "ONLINE", "manifest + init segment OK"

def check_audio(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=20) as r:
        ct = r.headers.get("Content-Type", "")
        data = b""
        while len(data) < 16384:
            c = r.read(16384 - len(data))
            if not c: break
            data += c
    if data.lstrip().startswith(b"#EXTM3U"): return check_hls(url)
    if not (ct.startswith("audio") or ct == "application/octet-stream"): return "UNKNOWN", f"content-type {ct}"
    return ("ONLINE", f"{len(data)} bytes of {ct}") if len(data) >= 16384 else ("OFFLINE", "stream ended early")

def check(url, stype):
    for attempt in range(3):
        try:
            if stype == "audio": return check_audio(url)
            return check_dash(url) if stype == "dash" or url.split("?")[0].endswith(".mpd") else check_hls(url)
        except urllib.error.HTTPError as e:
            if e.code in (401,): return "AUTH_REQUIRED", "HTTP 401"
            if e.code in (403, 451): return "GEO_RESTRICTED", f"HTTP {e.code}"
            if e.code == 404 and attempt < 2: time.sleep(2); continue   # live playlists rotate
            return "OFFLINE", f"HTTP {e.code}"
        except Exception as e:
            if attempt < 2: time.sleep(2); continue
            return ("TIMEOUT" if "timed out" in str(e) else "OFFLINE"), type(e).__name__
    return "UNKNOWN", "no result"

def main():
    write = "--write" in sys.argv or "--prune" in sys.argv
    prune = "--prune" in sys.argv
    path = "database/channels.json"
    data = json.load(open(path, encoding="utf-8"))
    today = datetime.date.today().isoformat()
    removed, online = [], 0
    for g in data["countries"]:
        keep = []
        for c in g["channels"]:
            url = (c.get("stream_url") or "").strip()
            if not url:
                print(f"{c['id']:<26} NO_STREAM")
                if prune: removed.append(c["id"]); continue
                keep.append(c); continue
            status, detail = check(url, c.get("stream_type", ""))
            print(f"{c['id']:<26} {status:<15} {detail}")
            if status == "ONLINE": online += 1
            if write:
                c["availability"] = status.lower(); c["last_checked"] = today
            if prune and status != "ONLINE": removed.append(c["id"]); continue
            keep.append(c)
            time.sleep(0.3)
        g["channels"] = keep
        keep = []
        for r in g.get("radio", []):
            status, detail = check(r["stream_url"], r.get("stream_type", "audio"))
            print(f"{r['id']:<26} {status:<15} {detail}")
            if status == "ONLINE": online += 1
            if write:
                r["availability"] = status.lower(); r["last_checked"] = today
            if prune and status != "ONLINE": removed.append(r["id"]); continue
            keep.append(r)
            time.sleep(0.3)
        if "radio" in g: g["radio"] = keep
    if prune:
        data["countries"] = [g for g in data["countries"] if g["channels"] or g.get("radio")] or data["countries"]
        ids = {c["id"] for g in data["countries"] for c in g["channels"]}
        for g in data["countries"]:
            for c in g["channels"]:
                c["alternatives"] = [a for a in c.get("alternatives", []) if a in ids]
    if write:
        json.dump(data, open(path, "w", encoding="utf-8"), indent=2, ensure_ascii=False)
        open(path, "a").write("\n")
    print(f"\n{online} ONLINE" + (f", removed {len(removed)}: {' '.join(removed)}" if removed else ""))
    return 0

if __name__ == "__main__":
    sys.exit(main())
