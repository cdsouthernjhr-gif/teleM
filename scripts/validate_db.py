#!/usr/bin/env python3
"""Validates database/*.json (run in CI and before committing database changes).

Checks: valid JSON, versions match, unique channel ids, known categories and
countries, HTTP(S) stream URLs on allowlisted hosts, official URL != stream URL,
"online" only with last_checked, alternatives exist, EPG times valid.
Exit code 1 on any error.
"""
import json, re, sys
from urllib.parse import urlparse

D = "database"
errors, warnings = [], []
def err(m): errors.append(m)

def load(name):
    try:
        return json.load(open(f"{D}/{name}", encoding="utf-8"))
    except Exception as e:
        err(f"{name}: {e}"); return None

cfg, countries, cats, ch, epg = (load(n) for n in ("app_config.json", "countries.json", "categories.json", "channels.json", "epg.json"))
if errors:
    print("\n".join("ERROR " + e for e in errors)); sys.exit(1)

def host_ok(host, domains):
    return any(host == d or host.endswith("." + d) for d in domains)

if cfg.get("database_version") != ch.get("version"):
    err(f"channels.json version {ch.get('version')} != app_config database_version {cfg.get('database_version')}")
if not re.match(r"^\d{4}-\d{2}-\d{2}", str(ch.get("updated_at", ""))):
    err("channels.json updated_at must be YYYY-MM-DD")
codes = {c["code"] for c in countries.get("countries", [])}
cat_ids = {c["id"] for c in cats.get("categories", [])}
stream_domains = cfg.get("allowed_stream_domains", [])
official_domains = cfg.get("allowed_official_domains", [])
ids, alts = set(), {}
for g in ch.get("countries", []):
    if g.get("code") not in codes: err(f"country {g.get('code')} missing in countries.json")
    for c in g.get("channels", []):
        cid = c.get("id", "")
        w = f"channels.json[{cid}]"
        if not re.match(r"^[a-z]{2}_[a-z0-9_]+$", cid): err(f"{w}: bad id")
        if cid in ids: err(f"{w}: duplicate id")
        ids.add(cid)
        if not c.get("name"): err(f"{w}: name required")
        if c.get("category") not in cat_ids or c.get("category") == "all": err(f"{w}: unknown category {c.get('category')}")
        url = c.get("stream_url", "")
        if url:
            u = urlparse(url)
            if u.scheme != "https": err(f"{w}: stream_url must be https")
            elif not host_ok(u.hostname or "", stream_domains): err(f"{w}: host {u.hostname} not in allowed_stream_domains")
            if c.get("stream_type") not in ("hls", "dash", "mp4"): err(f"{w}: stream_type must be hls/dash/mp4")
        off = c.get("official_url", "")
        if off:
            u = urlparse(off)
            if u.scheme != "https" or not host_ok(u.hostname or "", official_domains): err(f"{w}: official_url not allowed")
            if off == url: err(f"{w}: official_url equals stream_url")
        if c.get("availability") == "online" and not c.get("last_checked"): err(f"{w}: online requires last_checked")
        if c.get("availability") == "online" and not url: err(f"{w}: online requires stream_url")
        alts[cid] = c.get("alternatives", [])
    for r in g.get("radio", []):
        rid = r.get("id", "")
        w = f"channels.json radio[{rid}]"
        if not re.match(r"^[a-z]{2}_radio_[a-z0-9_]+$", rid): err(f"{w}: bad id")
        if rid in ids: err(f"{w}: duplicate id")
        ids.add(rid)
        if not r.get("name"): err(f"{w}: name required")
        if r.get("type") != "radio": err(f"{w}: type must be radio")
        if r.get("stream_type") not in ("audio", "hls"): err(f"{w}: stream_type must be audio/hls")
        u = urlparse(r.get("stream_url", ""))
        if u.scheme != "https": err(f"{w}: stream_url must be https")
        elif not host_ok(u.hostname or "", stream_domains): err(f"{w}: host {u.hostname} not in allowed_stream_domains")
        off = r.get("official_url", "")
        if off and (urlparse(off).scheme != "https" or not host_ok(urlparse(off).hostname or "", official_domains)): err(f"{w}: official_url not allowed")
        if r.get("availability") == "online" and not r.get("last_checked"): err(f"{w}: online requires last_checked")
for cid, a in alts.items():
    for x in a:
        if x not in ids: err(f"channels.json[{cid}]: alternative {x} does not exist")
for k, progs in (epg.get("programs") or {}).items():
    for p in progs:
        if not p.get("title") or str(p.get("start", "")) >= str(p.get("end", "~")): err(f"epg.json: bad programme in {k}")

for w in warnings: print("WARNING", w)
for e in errors: print("ERROR  ", e)
total = sum(len(g.get("channels", [])) for g in ch.get("countries", []))
radios = sum(len(g.get("radio", [])) for g in ch.get("countries", []))
if not errors:
    print(f"OK: database v{cfg['database_version']}, {total} channels, {radios} radio stations, {len(codes)} countries")
sys.exit(1 if errors else 0)
