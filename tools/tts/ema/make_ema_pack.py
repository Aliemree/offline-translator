#!/usr/bin/env python3
"""Builds the EMA Lightning Turkish voice pack `ema_tr_v1.zip`.

Usage:
  make_ema_pack.py --mnn MNN_DIR --license LICENSE --notice NOTICE --out OUT_DIR

MNN_DIR holds text.mnn, align.mnn, step.mnn and decoder.mnn from convert.sh; LICENSE is the file
of github.com/canberk7/ema-lightning at the revision in PROVENANCE, NOTICE this project's
attribution of the converted graphs (ATTRIBUTION.txt next to this script).

The pack folder `ema_tr_v1/` holds the four graphs, `LICENSE` (Apache-2.0), `NOTICE` and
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

PACK_DIR = "ema_tr_v1"
ZIP_NAME = "ema_tr_v1.zip"
FORMAT_VERSION = "1.0"
PACK_VERSION = "1.0.0"

# The conversion measured against the reference (convert.sh, 2026-12-27).
PINNED = {
    "text.mnn": "27be4c02eb18b7221ffced891cca26490e8be05b527381548fa0aa8d6a01905f",
    "align.mnn": "df2df0757e87368bbbf49c2bfae86f3b116f4d63969671d85eab4ca7c5d98bc4",
    "step.mnn": "430c5f039cd068fab175469acc35eced7f9c1724a41c6388280d0bc3d55192bd",
    "decoder.mnn": "8129aa5889ab3cf60273e22863447e94e7935f4eb212c45d67e1ca9a58e7c0bd",
    "LICENSE": "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4",
    "NOTICE": "3d893172da402d7b2579d49c27bdc96c8f4cb0ef383f9b6f77a58a7381fefdfb",
}

PROVENANCE = {
    "model": {
        "title": "EMA Lightning (weights of 2026-12-21, package 1.3.0)",
        "creator": "Canberk Aslan",
        "repository": "https://huggingface.co/canberkkkkkk/ema-lightning",
        "revision": "1ff3873991abec587ec6fc68e95df4e72b9d297a",
        "code": "https://github.com/canberk7/ema-lightning",
        "codeRevision": "d4ea0b54a8da3ad719541aad6365988579aa01af",
        "license": "Apache-2.0",
        "licenseUrl": "https://www.apache.org/licenses/LICENSE-2.0",
        "voice": "one synthetic voice designed in VoxCPM2 from a text description; not a real person's voice",
        "trainingData": "about 1,000 hours of synthetic speech generated with VoxCPM2 (OpenBMB, Apache-2.0); not public",
        "weights": {
            "ema.pt": "95aec03dafbe0e1d69bca774ab597c779464729a14bc99bfcb52480090c7dfe6",
            "decoder.pt": "9595819b173f411340f63d11332695121a97f8bf1f6d8b6fef0b21cf99c7ad67",
        },
    },
    "onnx": {
        "exporter": "tools/tts/ema/export_onnx.py (this project); torch 2.16.0, opset 17",
        "sha256": {
            "text.onnx": "6795a8070e84cb4876a39df207eab9ba25a591749e57bdf155208db8374d5f2c",
            "align.onnx": "b95becd6a3d9db86a7f9dede484bbabd75482af088cbd1ea322c8ea82c98c4c6",
            "step.onnx": "b13bdf8082a30215406c1a06d2310b65f525a5fcabd026e15e074e8b32cab903",
            "decoder.onnx": "ce7073a0d9029c3e372fb20169fdcdcd33510b74749ec3b9b9e921e3c7dca36e",
        },
    },
    "conversion": {
        "steps": [
            "export_onnx.py: text, align, step (one of the four distilled steps) and decoder graphs at batch 1; "
            "max |onnx - torch| 2e-4 on random input",
            "strip_isnan.py step.onnx: remove Softmax -> IsNaN -> Where (identity at batch 1 without padding)",
            "mnnconvert -f ONNX --bizCode biz, fp32",
        ],
        "tools": {"torch": "2.16.0", "onnx": "1.24.0", "MNN (mnnconvert)": "3.6.2", "python": "3.13"},
        "runtime": "MNN Express Module API; int32 ids and word indices; the four steps run in the app",
        "check": "glue vs the package's say() on 6 sentences: correlation 0.9999 or more; "
        "the Rust engine equals the Python MNN glue (max sample difference 2e-4)",
    },
    "synthesis": {
        "sampleRate": 48000,
        "steps": 4,
        "times": [0.0, 0.25, 0.5, 0.75],
        "seed": 0,
        "pieces": "about ten seconds each, 0.25 s after a sentence cut, 0.12 s after a clause cut",
    },
}

def sha256(data):
    return hashlib.sha256(data).hexdigest()


def manifest(files):
    """Manifest dict for `files` (name -> bytes)."""
    return {
        "formatVersion": FORMAT_VERSION,
        "packId": "okumahane-tts-ema-v1",
        "packVersion": PACK_VERSION,
        "kind": "tts-voice",
        "engine": "ema-mnn",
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
    files = {name: (a.mnn / name).read_bytes() for name in ("text.mnn", "align.mnn", "step.mnn", "decoder.mnn")}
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
