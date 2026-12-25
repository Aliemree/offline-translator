"""Tests for make_rec_dataset.py: what may enter the Ottoman recognizer's
training set, the label alphabet, and reproducibility."""

import hashlib
import json
import sys
from pathlib import Path

import pytest
from PIL import Image

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import make_rec_dataset as mrd  # noqa: E402

REPO = HERE.parents[2]
UPSTREAM_KEYS = REPO / "tools" / "ota" / "train" / "arabic_PP-OCRv5_keys.txt"
FONT = REPO / "eval-data" / "ota" / "fonts" / "Amiri-Regular.ttf"


def make_source(root, source_id, licence, lines, split="train", extra=None):
    """A source folder in the builder's input layout: source.json plus
    NNNN.png / NNNN.gt.txt pairs."""
    folder = root / source_id
    folder.mkdir(parents=True)
    meta = {"id": source_id, "license": licence, "split": split, "url": "https://example.org/" + source_id}
    meta.update(extra or {})
    (folder / "source.json").write_text(json.dumps(meta), encoding="utf-8")
    for i, text in enumerate(lines):
        shade = 40 + 7 * i
        Image.new("L", (64 + i, 32), shade).save(folder / f"{i:04d}.png")
        (folder / f"{i:04d}.gt.txt").write_text(text + "\n", encoding="utf-8")
    return folder


def s3_manifest(root, image_hashes=(), gt_lines=()):
    """A minimal S3 manifest with one ground-truth page and its SHA-256."""
    root.mkdir(parents=True, exist_ok=True)
    gt = root / "page.gt.txt"
    gt.write_text("\n".join(gt_lines) + "\n", encoding="utf-8")
    manifest = {
        "items": [{"image": f"p{i}.png", "imageSha256": h} for i, h in enumerate(image_hashes)],
        "groundTruth": [{"file": "page.gt.txt", "sha256": hashlib.sha256(gt.read_bytes()).hexdigest()}],
    }
    path = root / "manifest.json"
    path.write_text(json.dumps(manifest), encoding="utf-8")
    return path


def build(tmp_path, *, sources=(), akis=None, kraken=None, s3=None, seed=7, out="out", synthetic=0, texts=None, fonts=(),
          exclude=()):
    out_dir = tmp_path / out
    if s3 is None:
        # The repository manifest names local-only ground-truth files; tests
        # use their own S3 set.
        s3 = s3_manifest(tmp_path / f"s3-empty-{out}")
    args = mrd.parse_args(
        ["--synthetic", str(synthetic), "--out", str(out_dir), "--manifest", str(out_dir / "data_manifest.json"),
         "--seed", str(seed), "--keys", str(UPSTREAM_KEYS)]
        + (["--akis-train", str(akis)] if akis else [])
        + (["--kraken-pseudo", str(kraken)] if kraken else [])
        + [a for s in sources for a in ("--source", str(s))]
        + ["--s3-manifest", str(s3)]
        + (["--texts", str(texts)] if texts else [])
        + [a for f in fonts for a in ("--font", str(f))]
        + [a for e in exclude for a in ("--exclude-text", str(e))]
    )
    return mrd.build(args), out_dir


def test_akis_test_split_never_in_training(tmp_path):
    akis = make_source(tmp_path / "in", "akis", "Apache-2.0", ["کتاب"], split="test")
    with pytest.raises(mrd.DatasetError, match="test split"):
        build(tmp_path, akis=akis)

    # The test parquet is refused by its digest even when its folder claims "train".
    disguised = make_source(
        tmp_path / "in2", "akis-copy", "Apache-2.0", ["کتاب"], extra={"sha256": mrd.AKIS_TEST_SHA256}
    )
    with pytest.raises(mrd.DatasetError, match="Akis test"):
        build(tmp_path, akis=disguised, out="out2")


def test_s3_pages_and_text_never_in_training(tmp_path):
    src = make_source(tmp_path / "in", "pd-pages", "public-domain", ["بو کتاب کوزلدر", "شك ایله یقین زائل اولماز"])
    image_sha = hashlib.sha256((src / "0000.png").read_bytes()).hexdigest()
    manifest = s3_manifest(tmp_path / "s3", image_hashes=[image_sha], gt_lines=["شك ایله یقین زائل اولماز"])
    report, out = build(tmp_path, sources=[src], s3=manifest)
    labels = (out / "train_list.txt").read_text(encoding="utf-8") + (out / "val_list.txt").read_text(encoding="utf-8")
    assert labels == ""
    dropped = report["sources"][0]["dropped"]
    assert dropped["s3Image"] == 1 and dropped["s3Text"] == 1

    s3_named = make_source(tmp_path / "in3", "s3", "public-domain", ["کتاب"])
    with pytest.raises(mrd.DatasetError, match="evaluation set"):
        build(tmp_path, sources=[s3_named], out="out3")


def test_default_run_excludes_s3_and_s1_text(tmp_path, monkeypatch):
    # Without --s3-manifest / --exclude-text the evaluation texts still apply.
    s3 = s3_manifest(tmp_path / "s3", gt_lines=["شك ایله یقین زائل اولماز"])
    s1 = tmp_path / "s1.txt"
    s1.write_text("## s1 | t | u | public-domain\nبو کتاب کوزلدر\n", encoding="utf-8")
    monkeypatch.setattr(mrd, "DEFAULT_S3_MANIFEST", s3)
    monkeypatch.setattr(mrd, "DEFAULT_S1_TEXTS", s1)
    src = make_source(tmp_path / "in", "pd", "public-domain", ["شك ایله یقین زائل اولماز", "بو کتاب کوزلدر", "دولت"])
    out = tmp_path / "out"
    args = mrd.parse_args(["--out", str(out), "--manifest", str(out / "data_manifest.json"), "--source", str(src)])
    report = mrd.build(args)
    assert report["sources"][0]["dropped"] == {"s3Text": 1, "s1Text": 1}
    assert report["sources"][0]["kept"] == 1
    assert report["excluded"]["s3Manifest"] == str(s3)
    assert report["excluded"]["s3Lines"] == 1
    assert report["excluded"]["excludeText"] == ["s1.txt"]


def test_missing_or_changed_s3_ground_truth_stops_the_build(tmp_path):
    src = make_source(tmp_path / "in", "pd", "public-domain", ["دولت"])
    manifest = s3_manifest(tmp_path / "s3", gt_lines=["شك ایله یقین زائل اولماز"])
    gt = manifest.parent / "page.gt.txt"
    gt.write_text("شك ایله یقین\n", encoding="utf-8")
    with pytest.raises(mrd.DatasetError, match="SHA-256"):
        build(tmp_path, sources=[src], s3=manifest)
    gt.unlink()
    with pytest.raises(mrd.DatasetError, match="ground truth missing"):
        build(tmp_path, sources=[src], s3=manifest, out="out2")
    with pytest.raises(mrd.DatasetError, match="manifest not found"):
        build(tmp_path, sources=[src], s3=tmp_path / "nowhere.json", out="out3")


def test_exclusion_and_labels_fold_kef_and_ye_variants(tmp_path):
    excluded = mrd.Excluded()
    excluded.add("شك ایله یقین زائل اولماز دیرلر", "s1Text")
    assert excluded.hit("شك ايله يقين زائل اولماز ديرلر") == "s1Text"
    assert excluded.hit("شک ایلە یقین زائل") is None  # different letter (ە), no shingle
    assert excluded.hit("شَكّ ایله یقین زائل") == "s1Text"  # harakat ignored

    src = make_source(tmp_path / "in", "pd", "public-domain", ["كتابي", "مبنى"])
    _, out = build(tmp_path, sources=[src])
    labels = sorted(
        row.split("\t", 1)[1]
        for name in ("train_list.txt", "val_list.txt")
        for row in (out / name).read_text(encoding="utf-8").splitlines()
    )
    assert labels == sorted([mrd.to_visual("کتابی"), mrd.to_visual("مبنی")])


def test_out_folder_without_manifest_is_not_replaced(tmp_path):
    src = make_source(tmp_path / "in", "pd", "public-domain", ["دولت"])
    foreign = tmp_path / "out"
    foreign.mkdir()
    (foreign / "notes.txt").write_text("keep", encoding="utf-8")
    with pytest.raises(mrd.DatasetError, match="refusing"):
        build(tmp_path, sources=[src])
    assert (foreign / "notes.txt").read_text(encoding="utf-8") == "keep"
    # An earlier build's folder is replaced.
    (foreign / "notes.txt").unlink()
    build(tmp_path, sources=[src])
    report, _ = build(tmp_path, sources=[src])
    assert report["counts"]["train"] + report["counts"]["val"] == 1


@pytest.mark.parametrize(
    "licence",
    ["CC-BY-NC-4.0", "CC BY-NC-ND 4.0", "cc-by-nc-sa-4.0", "CC-BY-SA-4.0", "unknown", ""],
)
def test_nc_sources_rejected(tmp_path, licence):
    src = make_source(tmp_path / "in", "s4-like", licence, ["کتاب"])
    with pytest.raises(mrd.DatasetError, match="licence"):
        build(tmp_path, sources=[src])


def test_s4_rejected_whatever_its_licence(tmp_path):
    src = make_source(tmp_path / "in", "s4", "public-domain", ["کتاب"])
    with pytest.raises(mrd.DatasetError, match="evaluation set"):
        build(tmp_path, sources=[src])


@pytest.mark.parametrize("licence", ["CC0-1.0", "Apache-2.0", "CC-BY-4.0", "public-domain"])
def test_allowed_licences_accepted(tmp_path, licence):
    src = make_source(tmp_path / "in", "ok", licence, ["کتاب"])
    report, _ = build(tmp_path, sources=[src])
    assert report["sources"][0]["license"] == licence
    assert report["counts"]["train"] + report["counts"]["val"] == 1


def test_charset_subset_of_upstream_keys(tmp_path):
    lines = [
        "کتاب‌لر",  # ZWNJ is not a class: removed, the line stays
        "abc ☃ کتاب",  # snowman is not a class: line dropped
        "دولت ۱۲۹۳",
        "x" * 30,  # longer than the CTC label limit: dropped
    ]
    src = make_source(tmp_path / "in", "mixed", "public-domain", lines)
    report, out = build(tmp_path, sources=[src])
    keys = set((out / "dict.txt").read_text(encoding="utf-8").split("\n")) - {""}
    labels = [
        row.split("\t", 1)[1]
        for name in ("train_list.txt", "val_list.txt")
        for row in (out / name).read_text(encoding="utf-8").splitlines()
    ]
    assert len(labels) == 2
    assert all(ch == " " or ch in keys for label in labels for ch in label)
    assert report["sources"][0]["dropped"]["charset"] == 1
    assert report["sources"][0]["dropped"]["tooLong"] == 1
    # keys.txt is the upstream file byte for byte; the training copy carries no
    # "arabic" in its name, so PaddleOCR does not reverse the visual labels again.
    assert (out / "keys.txt").read_bytes() == UPSTREAM_KEYS.read_bytes()
    assert (out / "dict.txt").read_bytes() == UPSTREAM_KEYS.read_bytes()
    assert report["keysSha256"] == hashlib.sha256(UPSTREAM_KEYS.read_bytes()).hexdigest()


def test_labels_are_visual_order_like_the_runtime_reversal():
    # The runtime reverses units (single characters, or ASCII runs with space and
    # : * . / % + -); the label must be the order the model reads on the strip.
    assert mrd.to_visual("کتاب") == "باتک"
    assert mrd.to_visual("ماده 12 دن") == "ند 12 هدام"
    # A space at the edge of a number run sits between it and the Arabic word,
    # where the strip shows it.
    assert mrd.to_visual("ماده 12") == "12 هدام"
    # Arabic-Indic and Persian digit runs are drawn left to right like ASCII
    # ones, so they keep their order in the label as the base model emits them.
    assert mrd.to_visual("دولت ۱۲۹۳") == "۱۲۹۳ تلود"
    assert mrd.to_visual(mrd.to_visual("سنه ۱۲۹۳ de 5/6")) == "سنه ۱۲۹۳ de 5/6"


def test_deterministic_with_seed(tmp_path):
    src = make_source(tmp_path / "in", "pd", "public-domain", [f"کتاب {i}" for i in range(40)])
    first, out1 = build(tmp_path, sources=[src], seed=11, out="a")
    second, out2 = build(tmp_path, sources=[src], seed=11, out="b")
    other, out3 = build(tmp_path, sources=[src], seed=12, out="c")
    for name in ("train_list.txt", "val_list.txt"):
        assert (out1 / name).read_bytes() == (out2 / name).read_bytes()
    assert first["listsSha256"] == second["listsSha256"]
    assert other["listsSha256"] != first["listsSha256"]


@pytest.mark.skipif(not FONT.exists(), reason="local OFL font not downloaded (eval-data/ota/fonts)")
def test_synthetic_lines_deterministic_and_text_disjoint_from_s1(tmp_path):
    pytest.importorskip("uharfbuzz")
    pytest.importorskip("fontTools")
    s1 = tmp_path / "s1.txt"
    s1.write_text("شك ایله یقین زائل اولماز دیرلر\n", encoding="utf-8")
    texts = tmp_path / "texts.txt"
    texts.write_text(
        "## pd-test | Test metni | https://example.org/t | public-domain\n"
        "بو کتاب کوزلدر و هر کس اوقویه بیلور\n"
        "شك ایله یقین زائل اولماز دیرلر\n",
        encoding="utf-8",
    )
    first, out1 = build(tmp_path, synthetic=6, texts=texts, fonts=[FONT], seed=3, out="a", exclude=[s1])
    second, out2 = build(tmp_path, synthetic=6, texts=texts, fonts=[FONT], seed=3, out="b", exclude=[s1])
    assert first["counts"]["synthetic"] == 6
    assert first["listsSha256"] == second["listsSha256"]
    for row in (out1 / "train_list.txt").read_text(encoding="utf-8").splitlines():
        image = row.split("\t", 1)[0]
        assert (out1 / image).read_bytes() == (out2 / image).read_bytes()
    assert first["synthetic"]["note"].startswith("sentetik")
    # Every synthetic label comes from the line that is not an S1 test line.
    allowed = mrd.to_visual("بو کتاب کوزلدر و هر کس اوقویه بیلور")
    for row in (out1 / "train_list.txt").read_text(encoding="utf-8").splitlines():
        assert row.split("\t", 1)[1] in allowed
