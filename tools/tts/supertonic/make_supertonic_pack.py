#!/usr/bin/env python3
"""Builds the Supertonic 3 Turkish voice pack `supertonic_tr_v1.zip` (male M1 and female F1 voices).

Usage:
  make_supertonic_pack.py --mnn MNN_DIR --release RELEASE_DIR --notice NOTICE --out OUT_DIR

MNN_DIR holds the four graphs from convert.sh; RELEASE_DIR is the Hugging Face release at the
revision in PROVENANCE (LICENSE, onnx/tts.json, onnx/unicode_indexer.json, voice_styles/M1.json and
voice_styles/F1.json); NOTICE is this project's notice of the changed files (NOTICE.txt next to this
script), which also states the use restrictions of the license.

The pack folder `supertonic_tr_v1/` holds the four graphs, the config, the indexer, the two voice
styles, `LICENSE` (BigScience Open RAIL-M), `NOTICE` and `manifest.json`. The manifest lists every
other file with its size and SHA-256 (the app installs the pack only when they match) and records
the model's source, license, use restrictions, the SHA-256 of the ONNX graphs and the conversion
with tool versions. The zip is deterministic: entries sorted, deflated, DOS time 1980-01-01 00:00,
so the same input gives the same bytes.

The script refuses an input whose SHA-256 differs from the pinned values below.
"""

import argparse
import hashlib
import json
import sys
import zipfile
from pathlib import Path

PACK_DIR = "supertonic_tr_v1"
ZIP_NAME = "supertonic_tr_v1.zip"
FORMAT_VERSION = "1.0"
PACK_VERSION = "1.0.0"

GRAPHS = ("duration_predictor.mnn", "text_encoder.mnn", "vector_estimator.mnn", "vocoder.mnn")
# Pack file name -> path inside the release folder.
RELEASE_FILES = {
    "LICENSE": "LICENSE",
    "tts.json": "onnx/tts.json",
    "unicode_indexer.json": "onnx/unicode_indexer.json",
    "M1.json": "voice_styles/M1.json",
    "F1.json": "voice_styles/F1.json",
}

# The conversion measured against the fp32 graphs (convert.sh, 2026-12-27).
PINNED = {
    "duration_predictor.mnn": "de568b45a9619bffd92f3c954d96f2474aedf83a45952befd10bbbced4e7c284",
    "text_encoder.mnn": "c85f196cba0eb11b19a4edf5dcb07c367a11f3d7c29dd1cba3a5f238a4ec6acb",
    "vector_estimator.mnn": "09eda8395bffb45c86a7b3d58b174d402ac58b0157a87a6b813a981af29f1b95",
    "vocoder.mnn": "26bcf077b66a6c5cd05d13b6b6fbd299cd8000e33f1ca177a625f064dfa92d40",
    "LICENSE": "0d944a9110fed9a9602d60e0423a272903e7bd21ab060490774efc77c2275e9f",
    "tts.json": "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09",
    "unicode_indexer.json": "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f",
    "M1.json": "e35604687f5d23694b8e91593a93eec0e4eca6c0b02bb8ed69139ab2ea6b0a5b",
    "F1.json": "bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2",
    "NOTICE": "9d44edd3956439aa7a35048f74e3b796479baa5597bcc93d8b12a08ac784f55c",
}

PROVENANCE = {
    "model": {
        "title": "Supertonic 3",
        "creator": "Supertone Inc.",
        "repository": "https://huggingface.co/Supertone/supertonic-3",
        "revision": "3cadd1ee6394adea1bd021217a0e650ede09a323",
        "code": "https://github.com/supertone-inc/supertonic",
        "codeRevision": "1e9799e964ea4c0dad7cde993b65c3c813a7b373",
        "codeLicense": "MIT",
        "license": "BigScience Open RAIL-M (2022-08-18)",
        "useRestrictions": "paragraph 5 and Attachment A of LICENSE apply to every user of this pack; "
        "audio made with it must be disclosed as machine-generated",
        "voices": {"M1": "preset male voice style", "F1": "preset female voice style"},
        "machineGenerated": True,
        "onnx": {
            "duration_predictor.onnx": "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db",
            "text_encoder.onnx": "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff",
            "vector_estimator.onnx": "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c",
            "vocoder.onnx": "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba",
        },
    },
    "conversion": {
        "steps": [
            "duration_predictor: mnnconvert -f ONNX --bizCode biz (fp32)",
            "text_encoder, vocoder: mnnconvert -f ONNX --bizCode biz --fp16",
            "vector_estimator: mnnconvert -f ONNX --bizCode biz --weightQuantBits 8 --hqq --weightQuantBlock 64",
        ],
        "tools": {"MNN (mnnconvert)": "3.6.2", "python": "3.13"},
        "runtime": "MNN Express Module API, low-memory mode, int32 token ids; the 8 Euler steps run in the app",
        "check": "MNN fp32 graphs vs ONNX Runtime with the same noise on 6 sentences: log-mel L1 0.03; "
        "this pack vs the fp32 graphs: same Whisper transcript errors, pitch range 14.8 vs 15.2 "
        "semitones (M1), noise floor in pauses equal; the Rust engine equals the Python MNN glue "
        "(max sample difference 4e-4)",
    },
    "synthesis": {
        "sampleRate": 44100,
        "steps": 8,
        "seed": "0 for the first chunk, plus the chunk index",
        "chunks": "at most 300 characters, 0.3 s after a sentence cut, 0.2 s after a clause cut",
    },
}


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def manifest(files):
    """Manifest dict for `files` (name -> bytes)."""
    return {
        "formatVersion": FORMAT_VERSION,
        "packId": "okumahane-tts-supertonic-v1",
        "packVersion": PACK_VERSION,
        "kind": "tts-voice",
        "engine": "supertonic3-mnn",
        "language": "tr",
        "voices": ["M1", "F1"],
        "license": "OpenRAIL-M",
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
    p.add_argument("--release", required=True, type=Path)
    p.add_argument("--notice", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    a = p.parse_args(argv)
    files = {name: (a.mnn / name).read_bytes() for name in GRAPHS}
    files.update({name: (a.release / rel).read_bytes() for name, rel in RELEASE_FILES.items()})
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
