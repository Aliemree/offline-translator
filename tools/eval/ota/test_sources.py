"""Tests for the Ottoman source audit and the S3 page manifest.

Run: python -m pytest tools/eval/ota
`tools/ota/sources.json` and `eval-data/ota/s3/manifest.json` are the only
committed records of where dictionary scans and evaluation pages come from;
the scans and page images themselves stay out of the repository. These tests
check that every record names a real, checkable file (item id, SHA-256) and
that git keeps exactly one evaluation-data path: the S3 manifest.
"""

import hashlib
import json
import re
import subprocess
from collections import Counter
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[3]
SOURCES = ROOT / "tools" / "ota" / "sources.json"
S3_DIR = ROOT / "eval-data" / "ota" / "s3"
S3_MANIFEST = S3_DIR / "manifest.json"
SHA256 = re.compile(r"^[0-9a-f]{64}$")
SOURCE_KEYS = {"id", "title", "url", "itemId", "pages", "sha256", "terms", "license"}
REQUIRED_SOURCES = {
    "redhouse1890",
    "kamus-i-turki-1899",
    "lehce-i-osmani-1876",
    "ottoman2turkish-dictionary",
    "latoc",
    "akis-test",
    "trwiktionary-ota",
}


def _git(*args):
    return subprocess.run(
        ["git", *args], cwd=ROOT, capture_output=True, text=True, check=False
    )


def test_sources_name_a_checkable_file_and_licence():
    sources = json.loads(SOURCES.read_text(encoding="utf-8"))["sources"]
    ids = [s["id"] for s in sources]
    assert len(ids) == len(set(ids))
    assert REQUIRED_SOURCES <= set(ids)
    for s in sources:
        assert SOURCE_KEYS <= set(s), s["id"]
        for key in SOURCE_KEYS:
            value = s[key]
            assert isinstance(value, str) and value.strip(), (s["id"], key)
            assert "…" not in value, (s["id"], key)
        assert SHA256.match(s["sha256"]), s["id"]
        assert s["url"].startswith("https://"), s["id"]


def test_share_alike_and_non_commercial_sources_carry_attribution_or_a_restriction():
    sources = json.loads(SOURCES.read_text(encoding="utf-8"))["sources"]
    for s in sources:
        if "SA" in s["license"]:
            assert s.get("attribution", "").strip(), s["id"]
        if "NC" in s["license"] or "no-text" in s["license"]:
            assert s.get("use", "").strip(), s["id"]


def test_sources_sharing_an_item_each_carry_their_own_restriction():
    sources = json.loads(SOURCES.read_text(encoding="utf-8"))["sources"]
    urls = [s["url"] for s in sources]
    assert len(urls) == len(set(urls))
    per_item = Counter(s["itemId"] for s in sources)
    for s in sources:
        if per_item[s["itemId"]] > 1:
            assert s.get("use", "").strip(), s["id"]


def test_s3_page_selection_follows_the_selection_rule():
    # Selection only: the pages chosen under spec 19.3. Ground truth, and so
    # every S3 number, covers only the pages in `groundTruth`.
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    assert manifest["label"] == "no-human-check"
    items = manifest["items"]
    counted = [i for i in items if not i.get("layoutCase")]
    assert 30 <= len(counted) <= 50
    # A scanned volume can bind several works, so works are counted by name.
    per_work = Counter(i["work"] for i in counted)
    assert len(per_work) >= 5
    assert max(per_work.values()) <= 10
    keys = [(i["itemId"], i["page"]) for i in items]
    assert len(keys) == len(set(keys))
    for i in items:
        assert i["source"] in ("loc", "ia")
        assert isinstance(i["page"], int) and i["page"] > 0
        assert 1870 <= i["year"] <= 1928, i
        assert SHA256.match(i["sha256"]), i
        assert SHA256.match(i["imageSha256"]), i
        assert i["itemId"].strip()
        assert i["work"].strip()
    images = [i["imageSha256"] for i in items]
    assert len(images) == len(set(images))


def test_s3_years_not_printed_in_the_copy_name_their_source():
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    intibah = [i for i in manifest["items"] if i["itemId"] == "ntibhnam00namkuoft"]
    assert intibah
    for i in intibah:
        assert i["year"] >= 1876, i
        assert i["yearSource"].strip()
        assert "İntibâh" in i["work"]


def test_s3_ground_truth_pages_record_how_they_were_built():
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    pages = {(i["itemId"], i["page"]) for i in manifest["items"]}
    gt = manifest["groundTruth"]
    assert gt, "no ground-truth page listed"
    items = {(i["itemId"], i["page"]): i for i in manifest["items"]}
    for g in gt:
        assert (g["itemId"], g["page"]) in pages
        assert isinstance(g["fromOcrDraft"], bool)
        assert g["reading"].strip()
        item = items[(g["itemId"], g["page"])]
        assert g["file"] == item["image"].removesuffix(".png") + ".gt.txt"
        assert SHA256.match(g["sha256"]), g
        assert g["imageSha256"] == item["imageSha256"]


def test_local_s3_files_match_their_recorded_hashes():
    # The texts and images stay local; when they are present they must be
    # the ones the recorded S3 numbers were measured on.
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    checked = 0
    for g in manifest["groundTruth"]:
        text = S3_DIR / g["file"]
        if text.exists():
            assert hashlib.sha256(text.read_bytes()).hexdigest() == g["sha256"], g["file"]
            checked += 1
    for i in manifest["items"]:
        image = S3_DIR / i["image"]
        if image.exists():
            assert hashlib.sha256(image.read_bytes()).hexdigest() == i["imageSha256"], i["image"]
            checked += 1
    if not checked:
        pytest.skip("S3 files are not present locally")


@pytest.mark.xfail(
    strict=True,
    reason="S3 ground truth covers 5 pages; the O5 S3 gate needs at least 30",
)
def test_s3_ground_truth_reaches_the_gate_size():
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    assert len(manifest["groundTruth"]) >= 30


def test_git_keeps_only_the_s3_manifest_of_the_evaluation_data():
    assert _git("check-ignore", "-q", "eval-data/ota/s3/manifest.json").returncode == 1
    for ignored in (
        "eval-data/ota/s3/mecelle_p040.png",
        "eval-data/ota/s3/mecelle_p040.gt.txt",
        "eval-data/ota/s1-smoke/manifest.json",
        "eval-data/ota/models/SHA256SUMS",
        "eval-data/scan/report.json",
        "eval-data/other.txt",
        "app/src/main/bindings/eval-data/ota/s3/report.json",
        "tools/eval-data/x.json",
    ):
        assert _git("check-ignore", "-q", ignored).returncode == 0, ignored


def test_ci_guard_accepts_the_manifest_and_nothing_else():
    workflow = (ROOT / ".github" / "workflows" / "build.yml").read_text(encoding="utf-8")
    assert "git ls-files | grep -E '(^|/)eval-data/'" in workflow
    assert "grep -vx 'eval-data/ota/s3/manifest.json'" in workflow
    tracked = _git("ls-files").stdout.splitlines()
    in_eval_data = [p for p in tracked if re.search(r"(^|/)eval-data/", p)]
    assert [p for p in in_eval_data if p != "eval-data/ota/s3/manifest.json"] == []
