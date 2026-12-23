#!/usr/bin/env python3
"""Builds app/src/main/assets/pack_digests.json from the catalog index.

Usage: make_digests.py <index_v7.json> <output.json> [--cache DIR] [pack-id ...]

Resolves the given packs (the app's default set when none are named) and their dependsOn
closure, downloads every file once over HTTPS with a plain browser User-Agent and no other
identifying headers, checks the byte count against the catalog and records the SHA-256 of the
downloaded bytes as served (before any gzip or zip decoding, which is what PackDownloader hashes).
Output entries are sorted by URL so a rerun over the same files produces the same file.
"""

import hashlib
import json
import os
import sys
import urllib.request

# Packs the app installs for its Turkish/English reading flow, the book languages exercised by
# tests and the device tour, the OCR scripts the reader offers, the narration voice and the
# document detector. dependsOn closure is added on top.
DEFAULT_PACKS = [
    "translate-en-tr",
    "translate-tr-en",
    "translate-de-en",
    "translate-fr-en",
    "translate-es-en",
    "dict-tr",
    "dict-en",
    "tts-piper-tr-tr-dfki-medium",
    "tts-espeak-dict-tr",
    "tts-espeak-dict-en",
    "ocr-ppocr-detector",
    "ocr-ppocr-latin",
    "ocr-ppocr-arabic",
    "ocr-ppocr-cj",
    "support-doc_detect-v1",
]

USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0"
CHUNK = 1 << 16


def closure(packs, roots):
    seen = []
    stack = list(roots)
    while stack:
        pack_id = stack.pop()
        if pack_id in seen:
            continue
        if pack_id not in packs:
            raise SystemExit(f"pack {pack_id} is not in the catalog")
        seen.append(pack_id)
        stack.extend(packs[pack_id].get("dependsOn", []))
    return sorted(seen)


def digest(url, size, cache):
    cached = None
    if cache:
        cached = os.path.join(cache, hashlib.sha256(url.encode()).hexdigest()[:24])
        if os.path.exists(cached) and os.path.getsize(cached) == size:
            sha = hashlib.sha256()
            with open(cached, "rb") as f:
                for block in iter(lambda: f.read(CHUNK), b""):
                    sha.update(block)
            return sha.hexdigest()
    if not url.startswith("https://"):
        raise SystemExit(f"refusing non-HTTPS URL {url}")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    sha = hashlib.sha256()
    total = 0
    out = open(cached + ".part", "wb") if cached else None
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            while True:
                block = response.read(CHUNK)
                if not block:
                    break
                sha.update(block)
                total += len(block)
                if out:
                    out.write(block)
    finally:
        if out:
            out.close()
    if total != size:
        raise SystemExit(f"{url}: downloaded {total} bytes, catalog says {size}")
    if cached:
        os.replace(cached + ".part", cached)
    return sha.hexdigest()


def main(argv):
    args = list(argv[1:])
    cache = None
    if "--cache" in args:
        i = args.index("--cache")
        cache = args[i + 1]
        del args[i : i + 2]
        os.makedirs(cache, exist_ok=True)
    if len(args) < 2:
        raise SystemExit(__doc__)
    index_path, output_path, roots = args[0], args[1], args[2:] or DEFAULT_PACKS
    with open(index_path, encoding="utf-8") as f:
        packs = json.load(f)["packs"]
    files = {}
    for pack_id in closure(packs, roots):
        for entry in packs[pack_id]["files"]:
            files[entry["url"]] = int(entry["sizeBytes"])
    rows = []
    for url in sorted(files):
        size = files[url]
        print(f"{size:>10}  {url}", file=sys.stderr)
        rows.append({"url": url, "sizeBytes": size, "sha256": digest(url, size, cache)})
    with open(output_path, "w", encoding="utf-8") as f:
        json.dump({"version": 1, "files": rows}, f, indent=2)
        f.write("\n")


if __name__ == "__main__":
    main(sys.argv)
