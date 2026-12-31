#!/usr/bin/env python3
"""Generate Zulmeo Extensions NSFW-only extension store index from Keiyoushi.

Keiyoushi extensions are Apache-2.0 (keiyoushi/extensions-source).
This filtered index preserves original extension APK/icon URLs and the
Keiyoushi signing key (extensions are signed with it; Mihon trust check
needs it). Credit: Keiyoushi project, https://keiyoushi.github.io
"""
import json
import sys
import urllib.request

SRC = "https://github.com/keiyoushi/extensions/raw/repo/index.json"
OUT = sys.argv[1] if len(sys.argv) > 1 else "index.json"

with urllib.request.urlopen(SRC, timeout=60) as r:
    data = json.load(r)

exts = data["extensionList"]["extensions"]
nsfw = [e for e in exts if e.get("contentWarning") == "CONTENT_WARNING_NSFW"]
assert len(nsfw) > 100, f"suspicious NSFW count {len(nsfw)}"

# Merge zulmeo's own extensions (store/own_extensions.json next to this
# script, or OWN_EXTENSIONS env path). Own entries replace Keiyoushi entries
# with the same packageName or same source id, and survive daily syncs.
import os
own_path = os.environ.get(
    "OWN_EXTENSIONS",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "own_extensions.json"),
)
own = []
if os.path.exists(own_path):
    with open(own_path) as f:
        own = json.load(f)
# Only merge own entries whose APK is actually downloadable, so the store
# never points at a missing release asset.
import urllib.error
reachable = []
for e in own:
    url = e.get("resources", {}).get("apkUrl", "")
    try:
        # Ranged GET, not HEAD: jsDelivr HEAD via some proxies times out
        # even when the file downloads fine (seen 2026-12-31).
        req = urllib.request.Request(url, headers={"Range": "bytes=0-0"})
        with urllib.request.urlopen(req, timeout=60) as r:
            if r.status in (200, 206):
                reachable.append(e)
            else:
                print(f"own extension skipped (HTTP {r.status}): {e['name']}")
    except Exception as ex:
        print(f"own extension skipped (unreachable): {e['name']}: {ex}")
own = reachable
if own:
    own_pkgs = {e["packageName"] for e in own}
    own_source_ids = {s["id"] for e in own for s in e.get("sources", [])}
    own_names = {e["name"].lower() for e in own}
    nsfw = [
        e for e in nsfw
        if e["packageName"] not in own_pkgs
        and not own_source_ids.intersection(s["id"] for s in e.get("sources", []))
        # Replace Keiyoushi entries whose source id differs only by a
        # name suffix, e.g. "Hentai20.ink (unoriginal)" -> our Hentai20.ink.
        and not any(e["name"].lower().startswith(n + " (") for n in own_names)
    ]
    nsfw = own + nsfw
    print(f"own extensions merged: {[e['name'] for e in own]}")

store = {
    "name": "Zulmeo Extensions",
    "badgeLabel": "ZUL",
    # Extensions are built/signed by Keiyoushi; keep their key so Mihon
    # trusts the APKs. Attribution in store/README.md.
    "signingKey": data["signingKey"],
    "contact": {
        "website": "https://github.com/zulmianggara739-stack/Zulmanga",
        "discord": None,
    },
    "extensionList": {"extensions": nsfw},
}

with open(OUT, "w") as f:
    json.dump(store, f, ensure_ascii=False, separators=(",", ":"))
    f.write("\n")
print(f"total={len(exts)} nsfw={len(nsfw)} sources={sum(len(e['sources']) for e in nsfw)} -> {OUT}")
