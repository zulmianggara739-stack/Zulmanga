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
