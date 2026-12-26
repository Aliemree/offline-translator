"""Tests for make_kraken_pack.py: codec check, manifest contents, pinned
inputs and a reproducible zip."""

import hashlib
import json
import sys
import zipfile
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import make_kraken_pack as mkp  # noqa: E402


def write(path, data):
    path.write_bytes(data)
    return path


@pytest.fixture
def inputs(tmp_path):
    codec = {"1": " ", "2": "ا", "3": "ب"}
    return {
        "model": write(tmp_path / "m.mnn", b"model-bytes"),
        "codec": write(tmp_path / "c.json", json.dumps(codec, ensure_ascii=False).encode()),
        "source": write(tmp_path / "s.mlmodel", b"source"),
        "onnx": write(tmp_path / "s.onnx", b"onnx"),
    }


def test_codec_must_be_contiguous_from_one():
    assert mkp.check_codec('{"1": "a", "2": "b"}') == 2
    for bad in ('{"0": "a"}', '{"1": "a", "3": "b"}', '{"1": ""}', "{}", "[1]"):
        with pytest.raises(ValueError):
            mkp.check_codec(bad)


def test_pack_manifest_lists_files_and_provenance(inputs, tmp_path):
    zip_path, man = mkp.build(out=tmp_path / "out", pins=False, **inputs)
    assert man["formatVersion"].split(".")[0] == "1"
    assert man["license"] == "CC0-1.0"
    assert man["classes"] == 4
    assert set(man["files"]) == {"recognizer.mnn", "codec.json", mkp.LICENSE_FILE}
    assert man["files"]["recognizer.mnn"] == {
        "size": len(b"model-bytes"),
        "sha256": hashlib.sha256(b"model-bytes").hexdigest(),
    }
    prov = man["provenance"]
    assert prov["model"]["doi"] == "10.5281/zenodo.7050270"
    assert prov["model"]["sha256"] == mkp.SOURCE_SHA256
    assert prov["conversion"]["onnxSha256"] == mkp.ONNX_SHA256
    assert "--weightQuantBits 8" in " ".join(prov["conversion"]["steps"])
    with zipfile.ZipFile(zip_path) as z:
        names = z.namelist()
        assert names == sorted(names)
        assert f"{mkp.PACK_DIR}/manifest.json" in names
        unpacked = json.loads(z.read(f"{mkp.PACK_DIR}/manifest.json"))
        assert unpacked == man
        licence = z.read(f"{mkp.PACK_DIR}/{mkp.LICENSE_FILE}").decode()
        assert "CC0 1.0 Universal" in licence


def test_zip_is_reproducible(inputs, tmp_path):
    a, _ = mkp.build(out=tmp_path / "a", pins=False, **inputs)
    b, _ = mkp.build(out=tmp_path / "b", pins=False, **inputs)
    assert a.read_bytes() == b.read_bytes()


def test_pinned_hashes_refuse_other_files(inputs, tmp_path):
    with pytest.raises(ValueError, match="source model"):
        mkp.build(out=tmp_path / "out", pins=True, **inputs)
