#!/usr/bin/env python3
"""Writes the Rust crates linked into the app's native libraries, with their license files.

Reads `cargo metadata` for every cdylib root the APK ships (app/src/main/bindings ->
libbindings.so, app/src/main/model-converter -> libmodel_converter.so), for the
aarch64-linux-android target with default features, and follows normal dependencies only
(build scripts and dev dependencies are not shipped).

For each crate it copies the crate's own license files (Cargo.toml `license-file`, LICENSE*,
COPYING*, NOTICE*, COPYRIGHT*, UNLICENSE*) from the directory of its manifest. A crate in a git
workspace without its own file falls back to the workspace root. License files of C/C++ code a
-sys crate compiles in are copied too (VENDORED below lists which; tests and tools are left out).
A file that equals one of the full license texts already shipped as its own asset is replaced by
a pointer to that asset; a long file repeated across crates is printed once and referenced after.

Outputs:
  app/src/main/assets/licenses/rust-crates.txt
  app/src/test/resources/licenses/rust-crates-lock.txt  (SHA-256 of each Cargo.lock read)

Usage: tools/licenses/rust-crates.py [--offline]
"""
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "app/src/main/assets/licenses"
OUT = ASSETS / "rust-crates.txt"
LOCK_OUT = ROOT / "app/src/test/resources/licenses/rust-crates-lock.txt"
EXTRA = Path(__file__).resolve().parent / "crate-texts"

LIBRARIES = [
    ("libbindings.so", ROOT / "app/src/main/bindings"),
    ("libmodel_converter.so", ROOT / "app/src/main/model-converter"),
]

LICENSE_NAME = re.compile(r"^(LICEN[CS]E|COPYING|NOTICE|COPYRIGHT|UNLICENSE)", re.I)

# Full license texts shipped as their own asset; an identical crate file points there instead.
SHARED_TEXTS = {
    "apache-2.0": "Apache-2.0",
    "gpl-2.0": "GPL-2.0",
    "gpl-3.0": "GPL-3.0",
    "agpl-3.0": "AGPL-3.0",
    "mpl-2.0": "MPL-2.0",
}

# License files of C/C++ code compiled into the library, relative to the crate directory.
VENDORED = {
    "slimt-sys": [
        ("vendor/slimt/COPYRIGHT", "slimt (GPL-2.0-or-later; ssplit Apache-2.0, bergamot/marian MPL-2.0)"),
        ("vendor/slimt/LICENSE", "slimt"),
        ("vendor/slimt/3rd-party/ruy/LICENSE", "ruy"),
        ("vendor/slimt/3rd-party/ruy/third_party/cpuinfo/LICENSE", "cpuinfo (ruy)"),
        ("vendor/slimt/3rd-party/ruy/third_party/cpuinfo/deps/clog/LICENSE", "clog (cpuinfo)"),
        ("vendor/slimt/3rd-party/sentencepiece/LICENSE", "sentencepiece"),
        ("vendor/slimt/3rd-party/sentencepiece/third_party/absl/LICENSE", "absl (sentencepiece)"),
        ("vendor/slimt/3rd-party/sentencepiece/third_party/darts_clone/LICENSE", "darts_clone (sentencepiece)"),
        ("vendor/slimt/3rd-party/sentencepiece/third_party/esaxx/LICENSE", "esaxx (sentencepiece)"),
        ("vendor/slimt/3rd-party/sentencepiece/third_party/protobuf-lite/LICENSE", "protobuf-lite (sentencepiece)"),
    ],
    "mnn-sys": [
        ("3rd_party/MNN/LICENSE.txt", "MNN"),
        ("3rd_party/MNN/3rd_party/lic/flatbuffer_license", "MNN: flatbuffers kaynaklı kod / derived code"),
        ("3rd_party/MNN/3rd_party/lic/skia_license", "MNN: Skia kaynaklı kod / derived code"),
        ("3rd_party/MNN/3rd_party/lic/tensorflow_license", "MNN: TensorFlow kaynaklı kod / derived code"),
        ("3rd_party/MNN/3rd_party/flatbuffers/LICENSE.txt", "flatbuffers (MNN)"),
        ("3rd_party/MNN/3rd_party/half/LICENSE.txt", "half (MNN)"),
        ("3rd_party/MNN/3rd_party/rapidjson/license.txt", "RapidJSON (MNN)"),
        ("3rd_party/MNN/3rd_party/protobuf/LICENSE", "protobuf (MNN ONNX dönüştürücüsü / converter)"),
    ],
    "zstd-sys": [
        ("zstd/LICENSE", "zstd 1.5.7 (BSD-3-Clause)"),
        ("zstd/COPYING", "zstd 1.5.7 (GPL-2.0, alternatif / alternative)"),
    ],
    "freetype-sys": [
        ("freetype2/LICENSE.TXT", "FreeType 2.13.2"),
        ("freetype2/docs/FTL.TXT", "FreeType 2.13.2 (FTL)"),
    ],
    "espeak-rs-sys": [
        ("espeak-ng/COPYING", "eSpeak NG"),
        ("espeak-ng/COPYING.APACHE", "eSpeak NG"),
        ("espeak-ng/COPYING.BSD2", "eSpeak NG"),
        ("espeak-ng/COPYING.UCD", "eSpeak NG (Unicode verisi / data)"),
        ("espeak-ng/src/ucd-tools/COPYING.UCD", "ucd-tools (eSpeak NG)"),
    ],
    "cld2-sys": [("cld2/LICENSE", "CLD2")],
    "regex-syntax": [("src/unicode_tables/LICENSE-UNICODE", "Unicode verisi / data")],
    "rustybuzz": [("scripts/ms-use/COPYING", "Microsoft USE verisi / data")],
}

# Notes printed under a crate: where a text comes from when the crate ships none, credit lines.
NOTES = {
    "freetype-sys": "Kredi / Credit: Portions of this software are copyright © 2023 The FreeType Project "
    "(www.freetype.org). All rights reserved.",
    "mnn-sys": "MNN 3rd_party/imageHelper içindeki stb_image başlıkları kamu malıdır (public domain).",
    "slimt-sys": "Rust sarmalayıcısı MIT (Cargo.toml); içindeki slimt C++ kodu GPL-2.0-or-later (COPYRIGHT).",
    "mupdf-sys": "MuPDF ve içindeki kütüphanelerin metinleri Lisanslar ekranındaki MuPDF satırlarındadır.",
    "mupdf": "MuPDF ve içindeki kütüphanelerin metinleri Lisanslar ekranındaki MuPDF satırlarındadır.",
    "tarkka": "Lisans doğrulanamadı: kaynakta lisans dosyası ve Cargo.toml lisans alanı yok (Lisanslar ekranında "
    "Tarkka satırı).",
    "tarkka_derive": "Lisans doğrulanamadı: kaynakta lisans dosyası ve Cargo.toml lisans alanı yok (Lisanslar "
    "ekranında Tarkka satırı).",
    "mucab": "Pakette lisans dosyası yok; lisans yazarın Cargo.toml dosyasında MIT.",
    "piper-rs": "Pakette ve kaynak deposunda (thewh1teagle/piper-rs, DavidVentura/piper-rs) lisans dosyası yok; "
    "lisans Cargo.toml'da MIT.",
    "translator-convert": "Cargo.toml'da lisans alanı yok; translator-rs deposunun kökündeki LICENSE (MIT) geçerlidir.",
}

# License files fetched from the crate's own repository when the published package ships none:
# crate name -> (file in tools/licenses/crate-texts, source URL).
FETCHED = {
    "zeekstd": ("zeekstd-0.6.2.LICENSE", "https://github.com/rorosen/zeekstd/blob/v0.6.2-lib/LICENSE"),
    "seahash": ("seahash-4.1.0.LICENSE", "https://gitlab.redox-os.org/redox-os/seahash/-/blob/master/LICENSE"),
}

# A crate whose wrapper license lives in a sibling crate of the same repository.
SIBLING = {
    "espeak-rs-sys": "../espeak-rs/LICENSE",
}

HEADER = """Rust kütüphaneleri (crate) / Rust crates

Uygulamanın yerel kütüphanelerine (libbindings.so, libmodel_converter.so) bağlanan Rust kütüphaneleri, her birinin Cargo.toml dosyasında yazdığı lisans ve kendi lisans dosyalarının metni. "A OR B" iki lisanstan birinin seçilebildiğini gösterir. Bir -sys kütüphanesinin derleyip içine aldığı C/C++ kodunun lisans dosyaları da o kütüphanenin altında yer alır. Apache-2.0, GPL, AGPL ve MPL-2.0 tam metinleri Lisanslar ekranında kendi satırlarındadır; buradaki aynı metinler oraya yönlendirilir. Liste tools/licenses/rust-crates.py ile üretilir.

The Rust crates linked into the app's native libraries, the license each declares in its Cargo.toml, and the text of its own license files, including those of the C/C++ code a -sys crate compiles in.

"""


# A copyright holder line such as "Copyright (c) 2019 Name", "Copyright 2008 Google" or "© 2024 Name".
HOLDER_LINE = re.compile(r"(?im)^.*(copyright\s*(\(c\)|©|\d)|©\s*\d|\(c\)\s*\d)")

# Licenses that require the copyright notice in binary distributions.
NOTICE_LICENSES = {"MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC"}


def needs_notice(expression: str) -> bool:
    """True when every alternative of an SPDX expression ("A OR B", "A/B") requires the notice."""
    alternatives = [a.strip() for a in re.split(r"\s+OR\s+|/", expression)]
    return all(a in NOTICE_LICENSES for a in alternatives)


# Short texts (MIT, BSD, ISC notices) are printed under every crate so each keeps its copyright line.
SHORT_TEXT = 4000


def normalize(text: str) -> str:
    return " ".join(text.split())


def crates_of(root: Path, extra_args: list) -> tuple:
    cmd = ["cargo", "metadata", "--format-version", "1", "--locked",
           "--filter-platform", "aarch64-linux-android"] + extra_args
    meta = json.loads(subprocess.run(cmd, cwd=root, check=True, capture_output=True, text=True).stdout)
    packages = {p["id"]: p for p in meta["packages"]}
    nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
    start = meta["resolve"]["root"]
    seen, stack = set(), [start]
    while stack:
        pid = stack.pop()
        if pid in seen:
            continue
        seen.add(pid)
        for dep in nodes[pid]["deps"]:
            if any(kind["kind"] is None for kind in dep["dep_kinds"]):
                stack.append(dep["pkg"])
    seen.discard(start)
    return [packages[p] for p in seen]


def checkout_root(crate_dir: Path) -> Path:
    """The top of a cargo git checkout (`.../checkouts/<repo>/<rev>`), or the crate dir itself."""
    parts = crate_dir.parts
    if "checkouts" in parts:
        i = parts.index("checkouts")
        return Path(*parts[: i + 3])
    return crate_dir


def own_license_files(pkg: dict) -> list:
    crate_dir = Path(pkg["manifest_path"]).parent
    found = []
    if pkg.get("license_file"):
        found.append(crate_dir / pkg["license_file"])
    found += [crate_dir / f for f in sorted(os.listdir(crate_dir))
              if LICENSE_NAME.match(f) and (crate_dir / f).is_file()]
    if not found and pkg["name"] in SIBLING:
        found.append((crate_dir / SIBLING[pkg["name"]]).resolve())
    directory = crate_dir
    top = checkout_root(crate_dir)
    while not found and directory != top and top in directory.parents:
        directory = directory.parent
        found = [directory / f for f in sorted(os.listdir(directory))
                 if LICENSE_NAME.match(f) and (directory / f).is_file()]
    unique = []
    for path in found:
        if path.resolve() not in [u.resolve() for u in unique]:
            unique.append(path)
    return unique


def main() -> None:
    args = sys.argv[1:]
    shared = {normalize((ASSETS / f"{asset}.txt").read_text(encoding="utf-8")): label
              for asset, label in SHARED_TEXTS.items()}
    crates, libraries = {}, {}
    lock_lines = []
    for library, root in LIBRARIES:
        lock = root / "Cargo.lock"
        lock_lines.append(f"{lock.relative_to(ROOT)} {hashlib.sha256(lock.read_bytes()).hexdigest()}")
        for pkg in crates_of(root, args):
            key = (pkg["name"], pkg["version"])
            crates.setdefault(key, pkg)
            libraries.setdefault(key, []).append(library)

    rows = sorted(crates)
    width = max(len(f"{n} {v}") for n, v in rows)
    lines = []
    for key in rows:
        pkg = crates[key]
        lic = pkg["license"] or "lisans alanı yok / no license field"
        libs = "" if libraries[key] == ["libbindings.so"] else f"  [{', '.join(libraries[key])}]"
        lines.append(f"{f'{key[0]} {key[1]}':<{width}}  {lic}{libs}")

    seen_texts = {}
    blocks = []
    for key in rows:
        pkg = crates[key]
        crate_dir = Path(pkg["manifest_path"]).parent
        lic = pkg["license"] or "lisans alanı yok / no license field"
        out = ["=" * 66, f"{key[0]} {key[1]} — {lic}", "=" * 66]
        files = [(p, os.path.relpath(p, crate_dir), None) for p in own_license_files(pkg)]
        if key[0] in FETCHED:
            name, url = FETCHED[key[0]]
            files.append((EXTRA / name, url, None))
        files += [(crate_dir / rel, rel, label) for rel, label in VENDORED.get(key[0], [])]
        if key[0] in NOTES:
            out.append(NOTES[key[0]])
            out.append("")
        if not files:
            out.append("Pakette lisans dosyası yok / no license file in the package. "
                       f"Lisans (Cargo.toml): {lic}.")
            out.append("")
        for path, rel, label in files:
            title = f"--- {rel}" + (f" ({label})" if label else "") + " ---"
            text = path.read_text(encoding="utf-8", errors="replace").strip("\n")
            norm = normalize(text)
            out.append(title)
            if norm in shared:
                out.append(f"{shared[norm]} tam metni: Lisanslar ekranındaki {shared[norm]} metniyle aynı / "
                           f"identical to the {shared[norm]} text in the Licenses screen.")
            elif norm in seen_texts and len(norm) > SHORT_TEXT:
                out.append(f"Metin yukarıdakiyle aynı / same text as: {seen_texts[norm]}")
            else:
                seen_texts[norm] = f"{key[0]} {key[1]} {rel}"
                out.append(text)
            out.append("")
        body = "\n".join(out)
        if needs_notice(lic) and not HOLDER_LINE.search(body):
            authors = ", ".join(re.sub(r"\s*<[^>]*>", "", a) for a in pkg.get("authors") or [])
            missing = "Lisans dosyasında telif satırı yok; dosya kaynaktaki haliyle verilmiştir" if files \
                else "Kaynakta telif satırı yok"
            out.insert(3, missing + (f". Yazarlar / authors (Cargo.toml): {authors}." if authors else ".") + "\n")
        blocks.append("\n".join(out))

    OUT.write_text(HEADER + "\n".join(lines) + "\n\n" + "\n".join(blocks), encoding="utf-8")
    LOCK_OUT.write_text("# Cargo.lock files rust-crates.txt was generated from; "
                        "regenerate with tools/licenses/rust-crates.py\n" + "\n".join(lock_lines) + "\n",
                        encoding="utf-8")
    print(f"wrote {len(rows)} crates to {OUT} ({OUT.stat().st_size // 1024} KiB)")


if __name__ == "__main__":
    main()
