"""Tests for the Ottoman source audit and the S3 page manifest.

Run: python -m pytest tools/eval/ota
`tools/ota/sources.json` and `eval-data/ota/s3/manifest.json` are the only
committed records of where dictionary scans and evaluation pages come from;
the scans and page images themselves stay out of the repository. These tests
check that every record names a real, checkable file (item id, SHA-256) and
that git keeps exactly one evaluation-data path: the S3 manifest.
"""

import json
import re
import subprocess
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SOURCES = ROOT / "tools" / "ota" / "sources.json"
S3_MANIFEST = ROOT / "eval-data" / "ota" / "s3" / "manifest.json"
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


def test_s3_manifest_follows_the_selection_rule():
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    assert manifest["label"] == "no-human-check"
    items = manifest["items"]
    counted = [i for i in items if not i.get("layoutCase")]
    assert 30 <= len(counted) <= 50
    per_work = Counter(i["itemId"] for i in counted)
    assert len(per_work) >= 5
    assert max(per_work.values()) <= 10
    keys = [(i["itemId"], i["page"]) for i in items]
    assert len(keys) == len(set(keys))
    for i in items:
        assert i["source"] in ("loc", "ia")
        assert isinstance(i["page"], int) and i["page"] > 0
        assert 1870 <= i["year"] <= 1928, i
        assert SHA256.match(i["sha256"]), i
        assert i["itemId"].strip()


def test_s3_ground_truth_pages_record_how_they_were_built():
    manifest = json.loads(S3_MANIFEST.read_text(encoding="utf-8"))
    pages = {(i["itemId"], i["page"]) for i in manifest["items"]}
    gt = manifest["groundTruth"]
    assert gt, "no ground-truth page listed"
    for g in gt:
        assert (g["itemId"], g["page"]) in pages
        assert isinstance(g["fromOcrDraft"], bool)
        assert g["reading"].strip()


def test_git_keeps_only_the_s3_manifest_of_the_evaluation_data():
    assert _git("check-ignore", "-q", "eval-data/ota/s3/manifest.json").returncode == 1
    for ignored in (
        "eval-data/ota/s3/mecelle_p040.png",
        "eval-data/ota/s3/mecelle_p040.gt.txt",
        "eval-data/ota/s1-smoke/manifest.json",
        "eval-data/ota/models/SHA256SUMS",
        "eval-data/scan/report.json",
        "eval-data/other.txt",
    ):
        assert _git("check-ignore", "-q", ignored).returncode == 0, ignored


def test_ci_guard_accepts_the_manifest_and_nothing_else():
    workflow = (ROOT / ".github" / "workflows" / "build.yml").read_text(encoding="utf-8")
    assert "grep -vx 'eval-data/ota/s3/manifest.json'" in workflow
    tracked = _git("ls-files", "eval-data").stdout.split()
    assert [p for p in tracked if p != "eval-data/ota/s3/manifest.json"] == []
