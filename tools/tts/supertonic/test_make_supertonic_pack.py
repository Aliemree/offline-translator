"""Tests for make_supertonic_pack.py: pinned inputs, manifest contents and a reproducible zip."""

import hashlib
import json
import sys
import zipfile
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import make_supertonic_pack as msp  # noqa: E402


@pytest.fixture
def inputs(tmp_path, monkeypatch):
    mnn = tmp_path / "mnn"
    mnn.mkdir()
    release = tmp_path / "release"
    pinned = {}
    for name in msp.GRAPHS:
        data = f"{name}-bytes".encode()
        (mnn / name).write_bytes(data)
        pinned[name] = hashlib.sha256(data).hexdigest()
    for name, rel in msp.RELEASE_FILES.items():
        data = f"{name} release".encode()
        (release / rel).parent.mkdir(parents=True, exist_ok=True)
        (release / rel).write_bytes(data)
        pinned[name] = hashlib.sha256(data).hexdigest()
    (tmp_path / "NOTICE").write_bytes(b"NOTICE text")
    pinned["NOTICE"] = hashlib.sha256(b"NOTICE text").hexdigest()
    monkeypatch.setattr(msp, "PINNED", pinned)
    return ["--mnn", str(mnn), "--release", str(release), "--notice", str(tmp_path / "NOTICE")]


def test_manifest_lists_every_file_with_size_and_digest(inputs, tmp_path):
    assert msp.main(inputs + ["--out", str(tmp_path / "out")]) == 0
    with zipfile.ZipFile(tmp_path / "out" / msp.ZIP_NAME) as z:
        names = sorted(z.namelist())
        manifest = json.loads(z.read(f"{msp.PACK_DIR}/manifest.json"))
        for name, entry in manifest["files"].items():
            data = z.read(f"{msp.PACK_DIR}/{name}")
            assert entry == {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
    expected = {*msp.GRAPHS, *msp.RELEASE_FILES, "NOTICE"}
    assert names == sorted(f"{msp.PACK_DIR}/{n}" for n in (*expected, "manifest.json"))
    assert manifest["formatVersion"].startswith("1.")
    assert manifest["license"] == "OpenRAIL-M"
    assert manifest["packId"] == "okumahane-tts-supertonic-v1"
    assert manifest["voices"] == ["M1", "F1"]
    assert manifest["provenance"]["model"]["machineGenerated"] is True
    assert set(manifest["files"]) == expected


def test_the_same_input_gives_the_same_zip(inputs, tmp_path):
    msp.main(inputs + ["--out", str(tmp_path / "a")])
    msp.main(inputs + ["--out", str(tmp_path / "b")])
    assert (tmp_path / "a" / msp.ZIP_NAME).read_bytes() == (tmp_path / "b" / msp.ZIP_NAME).read_bytes()


def test_an_input_other_than_the_pinned_one_is_refused(inputs, tmp_path):
    (Path(inputs[1]) / "vector_estimator.mnn").write_bytes(b"other")
    assert msp.main(inputs + ["--out", str(tmp_path / "out")]) == 1
    assert not (tmp_path / "out" / msp.ZIP_NAME).exists()
