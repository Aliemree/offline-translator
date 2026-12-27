"""Tests for make_antalia_pack.py: pinned inputs, manifest contents and a reproducible zip."""

import hashlib
import json
import sys
import zipfile
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import make_antalia_pack as map_  # noqa: E402

GRAPHS = ("text.mnn", "cond.mnn", "flow.mnn", "vocoder.mnn")


@pytest.fixture
def inputs(tmp_path, monkeypatch):
    mnn = tmp_path / "mnn"
    mnn.mkdir()
    pinned = {}
    for name in GRAPHS:
        data = f"{name}-bytes".encode()
        (mnn / name).write_bytes(data)
        pinned[name] = hashlib.sha256(data).hexdigest()
    for name in ("LICENSE", "NOTICE"):
        data = f"{name} text".encode()
        (tmp_path / name).write_bytes(data)
        pinned[name] = hashlib.sha256(data).hexdigest()
    monkeypatch.setattr(map_, "PINNED", pinned)
    return ["--mnn", str(mnn), "--license", str(tmp_path / "LICENSE"), "--notice", str(tmp_path / "NOTICE")]


def test_manifest_lists_every_file_with_size_and_digest(inputs, tmp_path):
    assert map_.main(inputs + ["--out", str(tmp_path / "out")]) == 0
    with zipfile.ZipFile(tmp_path / "out" / map_.ZIP_NAME) as z:
        names = sorted(z.namelist())
        manifest = json.loads(z.read(f"{map_.PACK_DIR}/manifest.json"))
        for name, entry in manifest["files"].items():
            data = z.read(f"{map_.PACK_DIR}/{name}")
            assert entry == {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
    assert names == sorted(f"{map_.PACK_DIR}/{n}" for n in (*GRAPHS, "LICENSE", "NOTICE", "manifest.json"))
    assert manifest["formatVersion"].startswith("1.")
    assert manifest["license"] == "Apache-2.0"
    assert manifest["packId"] == "okumahane-tts-antalia-v1"
    assert set(manifest["files"]) == {*GRAPHS, "LICENSE", "NOTICE"}


def test_the_same_input_gives_the_same_zip(inputs, tmp_path):
    map_.main(inputs + ["--out", str(tmp_path / "a")])
    map_.main(inputs + ["--out", str(tmp_path / "b")])
    assert (tmp_path / "a" / map_.ZIP_NAME).read_bytes() == (tmp_path / "b" / map_.ZIP_NAME).read_bytes()


def test_an_input_other_than_the_pinned_one_is_refused(inputs, tmp_path):
    (Path(inputs[1]) / "flow.mnn").write_bytes(b"other")
    assert map_.main(inputs + ["--out", str(tmp_path / "out")]) == 1
    assert not (tmp_path / "out" / map_.ZIP_NAME).exists()
