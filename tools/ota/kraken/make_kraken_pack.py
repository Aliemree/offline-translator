#!/usr/bin/env python3
"""Builds the Kraken Ottoman recognizer pack `ota_rec_kraken_v1.zip`.

Usage:
  make_kraken_pack.py --model all_arabic_scripts_int8.mnn \
      --codec all_arabic_scripts.codec.json \
      --source all_arabic_scripts.mlmodel --onnx all_arabic_scripts.onnx \
      --out OUT_DIR

The pack folder `ota_rec_kraken_v1/` holds `recognizer.mnn`, `codec.json`,
`LICENSE-CC0-1.0.txt` and `manifest.json`. The manifest lists every other
file with its size and SHA-256 (the app installs the pack only when they
match) and records the model's source, DOI, licence, the SHA-256 of the
original and intermediate files, and the conversion recipe with tool
versions. The zip is deterministic: entries sorted, deflated, DOS time
1980-01-01 00:00, so the same input gives the same bytes.

The script refuses a model or source file whose SHA-256 differs from the
pinned values below, and a codec whose class indices are not 1..N.
"""

import argparse
import hashlib
import json
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
LICENSE_FILE = "LICENSE-CC0-1.0.txt"
PACK_DIR = "ota_rec_kraken_v1"
ZIP_NAME = "ota_rec_kraken_v1.zip"
FORMAT_VERSION = "1.0"
PACK_VERSION = "1.0.0"

# Pinned inputs: the Zenodo file and the conversions measured on S3.
SOURCE_SHA256 = "1e74031608c37ab99ae4f9d5227aef7782de63fac50f5f2ef3256165db834f9f"
SOURCE_MD5 = "f4a6488f8db357c641217015ff7ab06b"
SOURCE_SIZE = 16_277_053
ONNX_SHA256 = "8eb9d06d6662b44e3b3b2b86d20117b1183d19dc1c183620042ab06a0cff562e"
MODEL_SHA256 = "ea25960a55d049e787bf5a12514aecf99283f9ccf924062f7e88cab66575dd07"
MODEL_SIZE = 4_254_692

PROVENANCE = {
    "model": {
        "title": "Printed Arabic-Script Base Model Trained on the OpenITI Corpus",
        "file": "all_arabic_scripts.mlmodel",
        "creator": "Benjamin Kiessling (EPHE, Aoroc - CNRS PSL)",
        "published": "2022-09-05",
        "url": "https://zenodo.org/records/7050270",
        "download": "https://zenodo.org/api/records/7050270/files/all_arabic_scripts.mlmodel/content",
        "doi": "10.5281/zenodo.7050270",
        "license": "CC0-1.0",
        "licenseUrl": "https://creativecommons.org/publicdomain/zero/1.0/legalcode",
        "trainingData": "OpenITI arabic_print_data (https://github.com/OpenITI/arabic_print_data), state of 2022-09-03",
        "sha256": SOURCE_SHA256,
        "md5": SOURCE_MD5,
        "size": SOURCE_SIZE,
    },
    "conversion": {
        "steps": [
            "kraken.lib.models.load_any(all_arabic_scripts.mlmodel); wrap nn.nn so forward returns the output tensor only",
            "torch.onnx.export(opset_version=14, input 'x' 1x1x120xW, output 'logits' 1x197x1xT, dynamic W/T, dynamo=False); max |logit diff| vs torch 3e-5",
            "mnnconvert -f ONNX --modelFile all_arabic_scripts.onnx --MNNModel all_arabic_scripts_int8.mnn --bizCode biz --weightQuantBits 8",
            "codec.json: kraken codec l2c as {class index: label}, class 0 is the CTC blank",
        ],
        "onnxSha256": ONNX_SHA256,
        "tools": {
            "kraken": "7.3",
            "torch": "2.14.0",
            "onnx": "1.20.0",
            "onnxruntime": "1.32.0",
            "MNN (mnnconvert)": "3.6.2",
            "python": "3.12",
        },
        "runtime": "MNN Express Module API (While LSTM subgraphs); the Session API cannot run this file",
    },
    "input": "grayscale line crop, height 120 (Lanczos), 16 px white pad left and right, values 1 - v/255",
}


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def check_codec(text):
    """Codec classes 1..N, each a non-empty label; returns N."""
    codec = json.loads(text)
    if not isinstance(codec, dict) or not codec:
        raise ValueError("codec is not a non-empty JSON object")
    indices = sorted(int(k) for k in codec)
    if indices != list(range(1, len(indices) + 1)):
        raise ValueError("codec indices are not 1..N")
    if any(not isinstance(v, str) or not v for v in codec.values()):
        raise ValueError("codec has an empty or non-string label")
    return len(indices)


def manifest(files, classes):
    """Manifest dict for `files` (name -> bytes) and a codec of `classes`."""
    return {
        "formatVersion": FORMAT_VERSION,
        "packId": "okumahane-ota-rec-kraken-v1",
        "packVersion": PACK_VERSION,
        "kind": "ottoman-print-recognizer",
        "license": "CC0-1.0",
        "classes": classes + 1,
        "files": {
            name: {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
            for name, data in sorted(files.items())
        },
        "provenance": PROVENANCE,
    }


def write_zip(path, entries):
    """Deterministic zip of `entries` (archive name -> bytes), sorted."""
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for name in sorted(entries):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, entries[name])


def build(model, codec, source, onnx, out, pins=True):
    """Builds the pack folder and zip under `out`; returns (zip path, manifest)."""
    if pins:
        for path, want, what in (
            (source, SOURCE_SHA256, "source model"),
            (onnx, ONNX_SHA256, "ONNX export"),
            (model, MODEL_SHA256, "MNN model"),
        ):
            got = sha256(path)
            if got != want:
                raise ValueError(f"{what} SHA-256 {got} is not the pinned {want}")
    codec_bytes = Path(codec).read_bytes()
    classes = check_codec(codec_bytes.decode("utf-8"))
    files = {
        "recognizer.mnn": Path(model).read_bytes(),
        "codec.json": codec_bytes,
        LICENSE_FILE: (HERE / LICENSE_FILE).read_bytes(),
    }
    man = manifest(files, classes)
    man_bytes = (json.dumps(man, ensure_ascii=False, indent=1, sort_keys=True) + "\n").encode("utf-8")
    out = Path(out)
    folder = out / PACK_DIR
    folder.mkdir(parents=True, exist_ok=True)
    for name, data in {**files, "manifest.json": man_bytes}.items():
        (folder / name).write_bytes(data)
    entries = {f"{PACK_DIR}/{name}": data for name, data in {**files, "manifest.json": man_bytes}.items()}
    zip_path = out / ZIP_NAME
    write_zip(zip_path, entries)
    return zip_path, man


def main(argv):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--model", required=True)
    p.add_argument("--codec", required=True)
    p.add_argument("--source", required=True)
    p.add_argument("--onnx", required=True)
    p.add_argument("--out", required=True)
    a = p.parse_args(argv)
    try:
        zip_path, _ = build(a.model, a.codec, a.source, a.onnx, a.out)
    except ValueError as e:
        print(f"make_kraken_pack: {e}", file=sys.stderr)
        return 1
    print(f"{zip_path} {zip_path.stat().st_size} {sha256(zip_path)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
