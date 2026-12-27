#!/usr/bin/env python3
"""Builds the Antalia-2 Mini Turkish voice pack `antalia_tr_v1.zip`.

Usage:
  make_antalia_pack.py --mnn MNN_DIR --license LICENSE --notice NOTICE --out OUT_DIR

MNN_DIR holds text.mnn, cond.mnn, flow.mnn and vocoder.mnn from convert.sh; LICENSE and NOTICE
are the files of the model repository cloud0day3/antalia-mini at the revision in PROVENANCE.

The pack folder `antalia_tr_v1/` holds the four graphs, `LICENSE` (Apache-2.0), `NOTICE` and
`manifest.json`. The manifest lists every other file with its size and SHA-256 (the app installs
the pack only when they match) and records the model's source, licence, the SHA-256 of the
release weights and of the ONNX graphs, and the conversion with tool versions. The zip is
deterministic: entries sorted, deflated, DOS time 1980-01-01 00:00, so the same input gives the
same bytes.

The script refuses an input whose SHA-256 differs from the pinned values below.
"""

import argparse
import hashlib
import json
import sys
import zipfile
from pathlib import Path

PACK_DIR = "antalia_tr_v1"
ZIP_NAME = "antalia_tr_v1.zip"
FORMAT_VERSION = "1.0"
PACK_VERSION = "1.0.0"

# The conversion measured against the reference (convert.sh, 2026-12-27).
PINNED = {
    "text.mnn": "e65dce255d459bf38478c2a2b75edae75cc23d0cc80518aba2e454ef1b1b2784",
    "cond.mnn": "332fe5189ea6c068ea0dd55f2f005bcc91ea7c323ba6879d2df8dd9065d607bb",
    "flow.mnn": "1d23a6e8b52404dfa84f8f52b7e0fe04db1a35d4a54c1a1f040c4d6652374c79",
    "vocoder.mnn": "5104b858a59ad9bb6c18e7a1c6403cef3e17acf85600d20e5b52e698fc07d673",
    "LICENSE": "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30",
    "NOTICE": "44946a565d1c7c0d6edfb4df8161bdcd1f1f1181746f270ecf7575c46f95ace1",
}

PROVENANCE = {
    "model": {
        "title": "Antalia-2 Mini 1.0.1",
        "creator": "PatientDesk AI (Spero Voice Lab)",
        "repository": "https://huggingface.co/cloud0day3/antalia-mini",
        "revision": "83e793c5d487c9f3e9ffc911786090acb536ec9a",
        "paper": "https://arxiv.org/abs/2611.13811",
        "license": "Apache-2.0",
        "licenseUrl": "https://www.apache.org/licenses/LICENSE-2.0",
        "voice": "one synthetic male voice; not a real person's voice",
        "trainingData": "synthetic speech generated with VoxCPM2 (OpenBMB, Apache-2.0); training data not public",
        "weights": {
            "acoustic.safetensors": "72c36a6855ce95dc1d35960a7b61515136813313406e5b9ae1c2ebe6cd2ad428",
            "vocoder.safetensors": "89ca374cc55864b38a36f9ea87c41e1b17376e5d6d68e3a0458332861509bbf6",
        },
    },
    "onnx": {
        "source": "https://huggingface.co/spaces/cloud0day3/antalia-mini",
        "revision": "b85000d2c360a531b403e6142829de6f0f858c71",
        "license": "Apache-2.0",
        "sha256": {
            "text.onnx": "6b74570a31734f9aebb121dce04a44f09c2aa0fbe0d299147c4506b4546b2ce8",
            "cond.onnx": "55aa32749a8a6f8180f06694e9b36a10b2c632d8ecd250e04be6823bfc2b15ec",
            "flow.onnx": "0ec1fca11bad905e8fba85c2855ae08042a0787e244d7cbc525059349ffc16a5",
            "vocoder.onnx": "4deec2f68e03e59b949a27c5bc4e775879625e836980cfe00d81408520dd3cfa",
        },
    },
    "conversion": {
        "steps": [
            "strip_isnan.py text.onnx and flow.onnx: remove Softmax -> IsNaN -> Where (identity at batch 1 without padding)",
            "mnnconvert -f ONNX --bizCode biz: text, cond, flow in fp32; vocoder with --fp16 (fp16 storage, fp32 compute)",
        ],
        "tools": {"onnx": "1.24.0", "MNN (mnnconvert)": "3.6.2", "python": "3.13"},
        "runtime": "MNN Express Module API; int32 ids and frame index",
        "check": "glue vs the package on 6 sentences: fp32 graphs equal Python MNN (max sample diff 5e-4); "
        "Whisper large-v3-turbo errors equal to antalia_mini 1.0.1 say()",
    },
    "synthesis": {
        "sampleRate": 48000,
        "steps": 8,
        "cfg": 2.0,
        "speed": 0.95,
        "temperature": 0.6,
        "seed": 0,
        "options": "prefix 'ee, ' before ö/ı, suffix ' ee.', gem stretch 1.3, release output EQ",
    },
}


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def manifest(files):
    """Manifest dict for `files` (name -> bytes)."""
    return {
        "formatVersion": FORMAT_VERSION,
        "packId": "okumahane-tts-antalia-v1",
        "packVersion": PACK_VERSION,
        "kind": "tts-voice",
        "engine": "antalia-mnn",
        "language": "tr",
        "license": "Apache-2.0",
        "files": {
            name: {"size": len(data), "sha256": sha256(data)} for name, data in sorted(files.items())
        },
        "provenance": PROVENANCE,
    }


def write_zip(path, entries):
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name in sorted(entries):
            info = zipfile.ZipInfo(f"{PACK_DIR}/{name}", date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, entries[name], compresslevel=9)


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--mnn", required=True, type=Path)
    p.add_argument("--license", required=True, type=Path)
    p.add_argument("--notice", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    a = p.parse_args(argv)
    files = {name: (a.mnn / name).read_bytes() for name in ("text.mnn", "cond.mnn", "flow.mnn", "vocoder.mnn")}
    files["LICENSE"] = a.license.read_bytes()
    files["NOTICE"] = a.notice.read_bytes()
    for name, data in files.items():
        if sha256(data) != PINNED[name]:
            print(f"{name}: SHA-256 {sha256(data)} is not the pinned {PINNED[name]}", file=sys.stderr)
            return 1
    entries = dict(files)
    entries["manifest.json"] = (json.dumps(manifest(files), indent=2, ensure_ascii=False) + "\n").encode()
    a.out.mkdir(parents=True, exist_ok=True)
    out = a.out / ZIP_NAME
    write_zip(out, entries)
    data = out.read_bytes()
    print(f"{out} {len(data)} bytes sha256 {sha256(data)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
