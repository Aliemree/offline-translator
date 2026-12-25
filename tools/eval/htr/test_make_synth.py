"""Tests of the synthetic Turkish handwriting set generator.

The fonts are built here with fontTools (one box glyph per character), so
the tests need no network and no system font.
"""

import json
import sys
from pathlib import Path

import pytest
from fontTools.fontBuilder import FontBuilder
from fontTools.pens.ttGlyphPen import TTGlyphPen

sys.path.insert(0, str(Path(__file__).resolve().parent))

import make_synth  # noqa: E402


def text_chars():
    chars = set(make_synth.TURKISH_GLYPHS)
    for group in make_synth.load_text_groups(make_synth.TEXTS):
        for line in group["lines"]:
            chars.update(ch for ch in line if not ch.isspace())
    return chars


def build_font(path, chars, family="Box"):
    """A TrueType font with one filled rectangle glyph per character; the
    advance depends on the code point, so lines differ in width."""
    chars = sorted(chars)
    names = [".notdef", "space"] + [f"u{ord(ch):04X}" for ch in chars]
    fb = FontBuilder(1000, isTTF=True)
    fb.setupGlyphOrder(names)
    cmap = {32: "space"}
    cmap.update({ord(ch): f"u{ord(ch):04X}" for ch in chars})
    fb.setupCharacterMap(cmap)
    glyphs, metrics = {}, {}
    for name in names:
        pen = TTGlyphPen(None)
        if name == "space":
            width = 300
        else:
            width = 400 + (sum(map(ord, name)) % 5) * 60
            pen.moveTo((50, 0))
            pen.lineTo((50, 600))
            pen.lineTo((width - 50, 600))
            pen.lineTo((width - 50, 0))
            pen.closePath()
        glyphs[name] = pen.glyph()
        metrics[name] = (width, 50 if name != "space" else 0)
    fb.setupGlyf(glyphs)
    fb.setupHorizontalMetrics(metrics)
    fb.setupHorizontalHeader(ascent=800, descent=-200)
    fb.setupNameTable({"familyName": family, "styleName": "Regular"})
    fb.setupOS2(sTypoAscender=800, sTypoDescender=-200, usWinAscent=800, usWinDescent=200)
    fb.setupPost()
    fb.save(str(path))
    return Path(path)


@pytest.fixture(scope="module")
def box_fonts(tmp_path_factory):
    folder = tmp_path_factory.mktemp("fonts")
    chars = text_chars()
    return [build_font(folder / f"box{i}.ttf", chars, family=f"Box{i}") for i in range(4)]


def run(out, fonts, count=3, seed=5):
    make_synth.main(["--count", str(count), "--seed", str(seed), "--out", str(out)]
                    + [arg for f in fonts for arg in ("--font", str(f))])
    return Path(out)


def test_same_seed_same_output(tmp_path, box_fonts):
    a = run(tmp_path / "a", box_fonts)
    b = run(tmp_path / "b", box_fonts)
    names = sorted(p.name for p in a.iterdir())
    assert names == sorted(p.name for p in b.iterdir())
    assert "manifest.json" in names
    assert len([n for n in names if n.endswith(".jpg")]) == 3
    for name in names:
        assert (a / name).read_bytes() == (b / name).read_bytes(), name
    c = run(tmp_path / "c", box_fonts, seed=6)
    assert (a / "page_0001.jpg").read_bytes() != (c / "page_0001.jpg").read_bytes()


def test_rejects_font_without_turkish_glyphs(tmp_path, box_fonts):
    lacking = build_font(tmp_path / "no_g_breve.ttf", text_chars() - {"ğ"}, family="NoGBreve")
    missing = make_synth.missing_glyphs(lacking, make_synth.TURKISH_GLYPHS)
    assert missing == "ğ"
    assert make_synth.missing_glyphs(box_fonts[0], make_synth.TURKISH_GLYPHS) == ""
    # Three usable fonts and the refused one: below the four-font minimum.
    with pytest.raises(make_synth.SynthError, match="ğ"):
        run(tmp_path / "out", box_fonts[:3] + [lacking], count=1)
    # The refused font never reaches the set.
    out = run(tmp_path / "ok", box_fonts + [lacking], count=4)
    manifest = json.loads((out / "manifest.json").read_text(encoding="utf-8"))
    assert [f["file"] for f in manifest["fonts"]] == [f.name for f in box_fonts]
    assert {f["file"] for f in manifest["refusedFonts"]} == {"no_g_breve.ttf"}
    assert all(item["font"] != "no_g_breve.ttf" for item in manifest["items"])


def test_writes_ground_truth_per_line(tmp_path, box_fonts):
    out = run(tmp_path / "set", box_fonts, count=3, seed=9)
    manifest = json.loads((out / "manifest.json").read_text(encoding="utf-8"))
    assert manifest["label"] == "synthetic"
    assert manifest["seed"] == 9 and manifest["count"] == 3
    groups = {g["id"]: g for g in make_synth.load_text_groups(make_synth.TEXTS)}
    for item in manifest["items"]:
        gt = (out / item["gt"]).read_text(encoding="utf-8")
        assert gt.endswith("\n")
        lines = gt[:-1].split("\n")
        assert len(lines) == item["lines"] == len(item["slopeDeg"]) >= 3
        assert all(line.strip() == line and line for line in lines)
        assert all(abs(s) <= 6.0 for s in item["slopeDeg"])
        # The lines are consecutive words of one text group, in reading order.
        words = " ".join(groups[item["text"]]["lines"]).split()
        page_words = " ".join(lines).split()
        start = item["firstWord"]
        assert words[start:start + len(page_words)] == page_words
        assert 70 <= item["jpegQuality"] <= 90
        assert item["paper"] in ("ruled", "squared", "blank")
        assert len(item["quad"]) == 4


def test_interrupted_run_leaves_no_set(tmp_path, box_fonts, monkeypatch):
    out = tmp_path / "set"
    real = make_synth.make_page
    calls = {"n": 0}

    def failing_page(*args):
        calls["n"] += 1
        if calls["n"] == 3:
            raise KeyboardInterrupt
        return real(*args)

    monkeypatch.setattr(make_synth, "make_page", failing_page)
    with pytest.raises(KeyboardInterrupt):
        run(out, box_fonts, count=5)
    assert not out.exists()
    # The next complete run replaces the leftover partial folder.
    monkeypatch.setattr(make_synth, "make_page", real)
    run(out, box_fonts, count=2)
    assert (out / "manifest.json").is_file()
    assert not (tmp_path / "set.part").exists()


def test_download_retries_transient_failures_and_leaves_out_a_dead_font(tmp_path, monkeypatch):
    import http.client
    import ssl

    payload = b"font-bytes"
    good = {"file": "good.ttf", "url": "https://example.invalid/good.ttf",
            "sizeBytes": len(payload), "sha256": make_synth.hashlib.sha256(payload).hexdigest()}
    dead = {**good, "file": "dead.ttf", "url": "https://example.invalid/dead.ttf"}
    failures = {"good.ttf": [ssl.SSLError("tls reset"), http.client.IncompleteRead(b"")]}
    sleeps = []

    class Response:
        def __enter__(self):
            return self

        def __exit__(self, *exc):
            return False

        def read(self):
            return payload

    def fake_urlopen(request, timeout, context):
        name = request.full_url.rsplit("/", 1)[1]
        if name == "dead.ttf":
            raise ssl.SSLError("certificate verify failed")
        if failures[name]:
            raise failures[name].pop(0)
        return Response()

    monkeypatch.setattr(make_synth.urllib.request, "urlopen", fake_urlopen)
    monkeypatch.setattr(make_synth.time, "sleep", sleeps.append)
    fetched, refused = make_synth.fetch_fonts([good, dead], tmp_path)
    assert [e["file"] for e in fetched] == ["good.ttf"]
    assert (tmp_path / "good.ttf").read_bytes() == payload
    assert [r["file"] for r in refused] == ["dead.ttf"]
    assert "--font-dir" in refused[0]["reason"]
    # Two waits for good.ttf, then the full back-off for dead.ttf.
    assert sleeps == [2, 5, 2, 5, 10]
