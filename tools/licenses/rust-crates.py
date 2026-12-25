#!/usr/bin/env python3
"""Writes the Rust crates linked into libbindings.so and their declared licenses.

Reads `cargo metadata` for app/src/main/bindings (default features, aarch64-linux-android),
follows normal dependencies only (build scripts and dev dependencies are not shipped) and
writes app/src/main/assets/licenses/rust-crates.txt. The license column is the SPDX expression
from each crate's own Cargo.toml. Usage: tools/licenses/rust-crates.py [--offline]
"""
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BINDINGS = ROOT / "app/src/main/bindings"
OUT = ROOT / "app/src/main/assets/licenses/rust-crates.txt"

HEADER = """Rust kütüphaneleri (crate) / Rust crates

Uygulamanın yerel kütüphanesine (libbindings.so) bağlanan Rust kütüphaneleri ve her birinin
kendi Cargo.toml dosyasında yazdığı lisans. "A OR B" iki lisanstan birinin seçilebildiğini
gösterir. MIT, Apache-2.0, MPL-2.0, AGPL-3.0, Unicode-3.0 ve diğer lisansların tam metni
Lisanslar ekranında ayrı satırlarda yer alır. Liste tools/licenses/rust-crates.py ile üretilir.

The Rust crates linked into the app's native library and the license each declares in its
own Cargo.toml.

"""


def main() -> None:
    cmd = ["cargo", "metadata", "--format-version", "1", "--locked",
           "--filter-platform", "aarch64-linux-android"] + sys.argv[1:]
    meta = json.loads(subprocess.run(cmd, cwd=BINDINGS, check=True, capture_output=True, text=True).stdout)
    packages = {p["id"]: p for p in meta["packages"]}
    nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
    root = meta["resolve"]["root"]
    seen, stack = set(), [root]
    while stack:
        pid = stack.pop()
        if pid in seen:
            continue
        seen.add(pid)
        for dep in nodes[pid]["deps"]:
            if any(kind["kind"] is None for kind in dep["dep_kinds"]):
                stack.append(dep["pkg"])
    seen.discard(root)
    rows = sorted(
        (packages[p]["name"], packages[p]["version"],
         packages[p]["license"] or "lisans alanı yok / no license field")
        for p in seen
    )
    width = max(len(f"{n} {v}") for n, v, _ in rows)
    lines = [f"{f'{n} {v}':<{width}}  {lic}" for n, v, lic in rows]
    OUT.write_text(HEADER + "\n".join(lines) + "\n", encoding="utf-8")
    print(f"wrote {len(rows)} crates to {OUT}")


if __name__ == "__main__":
    main()
