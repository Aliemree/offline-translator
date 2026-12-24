"""Tests for the synthetic Ottoman generators.

Run: python -m pytest tools/eval/ota
Fonts are built here with fontTools, so the tests need no network and no
downloaded font: every glyph is a box whose size depends on its code point.
"""

import hashlib
import json
import sys
import unicodedata
from pathlib import Path

import pytest
from fontTools.fontBuilder import FontBuilder
from fontTools.pens.ttGlyphPen import TTGlyphPen

sys.path.insert(0, str(Path(__file__).resolve().parent))

import make_synth  # noqa: E402
import make_synth_pdf  # noqa: E402
import ota_shaping  # noqa: E402

OTTOMAN_LETTERS = "ڭۋپچژگ"
FULL_RANGES = (
    range(0x20, 0x7F),
    (0xAB, 0xBB),
    range(0x0600, 0x0700),
    range(0xFB50, 0xFE00),
    range(0xFE70, 0xFEFF),
)


def _box(cp):
    pen = TTGlyphPen(None)
    width = 200 + (cp % 7) * 60
    top = 300 + (cp % 5) * 80
    pen.moveTo((40, 0))
    pen.lineTo((40, top))
    pen.lineTo((40 + width, top))
    pen.lineTo((40 + width, 0))
    pen.closePath()
    return pen.glyph(), width + 80


def build_font(path, codepoints, extra_glyphs=(), features=None):
    """Writes a TrueType font with one box glyph per code point.

    `extra_glyphs` are glyph names without a cmap entry (for GSUB targets);
    `features` is feature-file text compiled into GSUB.
    """
    cps = sorted(set(codepoints))
    names = [".notdef"] + [f"uni{cp:04X}" for cp in cps] + list(extra_glyphs)
    fb = FontBuilder(1000, isTTF=True)
    fb.setupGlyphOrder(names)
    fb.setupCharacterMap({cp: f"uni{cp:04X}" for cp in cps})
    glyphs, metrics = {}, {}
    for i, name in enumerate(names):
        glyph, advance = _box(i)
        glyphs[name] = glyph
        metrics[name] = (advance, 40)
    fb.setupGlyf(glyphs)
    fb.setupHorizontalMetrics(metrics)
    fb.setupHorizontalHeader(ascent=900, descent=-300)
    fb.setupNameTable({"familyName": "Fixture", "styleName": "Regular"})
    fb.setupOS2(sTypoAscender=900, sTypoDescender=-300, usWinAscent=900, usWinDescent=300)
    fb.setupPost()
    if features:
        fb.addOpenTypeFeatures(features)
    fb.save(str(path))
    return path


def full_codepoints(exclude=""):
    skip = {ord(c) for c in exclude}
    for c in exclude:
        skip.update(ota_shaping.forms_of(ord(c)))
    out = []
    for block in FULL_RANGES:
        out.extend(cp for cp in block if cp not in skip)
    return out


@pytest.fixture(scope="module")
def good_font(tmp_path_factory):
    return build_font(tmp_path_factory.mktemp("fonts") / "good.ttf", full_codepoints())


@pytest.fixture(scope="module")
def font_without_ottoman(tmp_path_factory):
    return build_font(
        tmp_path_factory.mktemp("fonts") / "no_ottoman.ttf", full_codepoints(exclude="ڭۋ")
    )


def _digests(folder):
    return {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(folder.iterdir())}


def test_same_seed_same_output(tmp_path, good_font):
    args = ["--count", "6", "--pages", "1", "--seed", "5", "--kind", "printed", "--font", str(good_font)]
    assert make_synth.main(args + ["--out", str(tmp_path / "a")]) == 0
    assert make_synth.main(args + ["--out", str(tmp_path / "b")]) == 0
    first, second = _digests(tmp_path / "a"), _digests(tmp_path / "b")
    assert first == second
    assert "line_0006.png" in first and "page_0001.jpg" in first
    other = ["--count", "6", "--pages", "1", "--seed", "6", "--kind", "printed", "--font", str(good_font)]
    assert make_synth.main(other + ["--out", str(tmp_path / "c")]) == 0
    assert _digests(tmp_path / "c") != first


def test_rejects_font_without_ottoman_glyphs(tmp_path, font_without_ottoman):
    with pytest.raises(ota_shaping.FontRejected) as err:
        ota_shaping.prepare_font(font_without_ottoman, set(), tmp_path)
    assert "ڭ" in str(err.value) and "ۋ" in str(err.value)
    code = make_synth.main(
        ["--count", "2", "--seed", "1", "--kind", "printed", "--font", str(font_without_ottoman), "--out", str(tmp_path / "x")]
    )
    assert code != 0
    assert not list(tmp_path.glob("x/line_*.png"))


def test_rejects_font_without_an_emitted_presentation_form(tmp_path):
    missing = {0xFEFB, 0xFEFC}
    font = build_font(tmp_path / "no_lamalef.ttf", [cp for cp in full_codepoints() if cp not in missing])
    with pytest.raises(ota_shaping.FontRejected) as err:
        ota_shaping.prepare_font(font, ota_shaping.emitted_forms(["سلام", "لا"]), tmp_path)
    assert "FEFB" in str(err.value)


def test_gsub_forms_fill_missing_presentation_cmap(tmp_path):
    base = [cp for cp in full_codepoints() if not 0xFB50 <= cp <= 0xFEFF]
    beh = [0xFE8F, 0xFE90, 0xFE91, 0xFE92]
    features = """
languagesystem arab dflt;
feature init { sub uni0628 by beh.init; } init;
feature medi { sub uni0628 by beh.medi; } medi;
feature fina { sub uni0628 by beh.fina; } fina;
"""
    pres = [cp for cp in full_codepoints() if 0xFB50 <= cp <= 0xFEFF and cp not in beh]
    font = build_font(tmp_path / "gsub.ttf", base + pres, ("beh.init", "beh.medi", "beh.fina"), features)
    prepared = ota_shaping.prepare_font(font, {0xFE8F, 0xFE90, 0xFE91, 0xFE92}, tmp_path / "cache")
    from fontTools.ttLib import TTFont

    cmap = TTFont(prepared.path).getBestCmap()
    assert cmap[0xFE91] == "beh.init"
    assert cmap[0xFE92] == "beh.medi"
    assert cmap[0xFE90] == "beh.fina"
    assert cmap[0xFE8F] == "uni0628"
    assert prepared.patched == 4


def test_writes_ground_truth_per_line(tmp_path, good_font):
    out = tmp_path / "s"
    assert make_synth.main(["--count", "5", "--pages", "1", "--seed", "2", "--kind", "printed", "--font", str(good_font), "--out", str(out)]) == 0
    source = {line for _, line in make_synth.load_texts(make_synth.TEXTS)}
    for i in range(1, 6):
        image = out / f"line_{i:04d}.png"
        gt = (out / f"line_{i:04d}.gt.txt").read_text(encoding="utf-8")
        assert image.is_file()
        assert gt in source
        assert "\n" not in gt
        assert not any(0xFB50 <= ord(c) <= 0xFEFF for c in gt), "ground truth must be logical letters"
    page_gt = (out / "page_0001.gt.txt").read_text(encoding="utf-8").split("\n")
    assert len(page_gt) >= 2 and all(line in source for line in page_gt)
    manifest = json.loads((out / "manifest.json").read_text(encoding="utf-8"))
    assert manifest["label"] == "synthetic"
    assert manifest["columns"] == 1
    assert "sentetik CER iyimserdir" in manifest["note"]
    assert len(manifest["items"]) == 6


def test_shaped_line_uses_contextual_forms():
    # س initial, ن medial, گ final; lam-alef final after a joining letter.
    assert ota_shaping.shape_visual("سنگ") == "ﮓﻨﺳ"
    assert ota_shaping.shape_visual("سلام") == "ﻡﻼﺳ"
    assert ota_shaping.shape_visual("لا") == "ﻻ"
    # Dal does not join forward, so ڭ starts a new joined run.
    assert ota_shaping.shape_visual("دڭز") == "ﺰﯕﺩ"
    # ZWNJ breaks the join and is not drawn.
    assert ota_shaping.shape_visual("ه‌س") == "ﺱﻩ"
    # Zhe does not join forward, so the waw after it stands alone.
    assert ota_shaping.shape_visual("پچژۋ") == "ﯞﮋﭽﭘ"


def test_visual_order_reverses_letters_keeps_digits():
    assert ota_shaping.shape_visual("ب ١٢٩٣") == "١٢٩٣ ﺏ"
    assert ota_shaping.shape_visual("ماده 12 و") == "ﻭ 12 ﻩﺩﺎﻣ"
    assert ota_shaping.shape_visual("(ب)") == "(ﺏ)"
    # A mark stays after its base letter in drawing order.
    assert ota_shaping.shape_visual("بَد") == "ﺪﺑَ"


def test_unshapeable_joining_letter_is_refused():
    with pytest.raises(ota_shaping.ShapingError):
        ota_shaping.shape_visual("بٮب")
    with pytest.raises(ota_shaping.ShapingError):
        ota_shaping.shape_visual("بࢠب")


def test_texts_file_groups_have_source_and_every_line_shapes():
    groups = make_synth.load_text_groups(make_synth.TEXTS)
    assert len(groups) >= 3
    for group in groups:
        assert group["url"].startswith("https://")
        assert "insan doğrulaması yok" in group["label"]
        assert group["lines"]
        for line in group["lines"]:
            ota_shaping.shape_visual(line)


def test_broken_pdf_maps_to_private_use_area(tmp_path, good_font):
    from pypdf import PdfReader

    assert make_synth_pdf.main(["--out", str(tmp_path), "--font", str(good_font)]) == 0
    broken = "".join(p.extract_text() for p in PdfReader(str(tmp_path / "ota_broken_tounicode.pdf")).pages)
    chars = [c for c in broken if not c.isspace()]
    assert chars
    pua = sum(1 for c in chars if 0xE000 <= ord(c) <= 0xF8FF)
    assert pua / len(chars) >= 0.5


def test_digital_pdf_text_layer_holds_presentation_forms_and_scanned_has_none(tmp_path, good_font):
    from pypdf import PdfReader

    assert make_synth_pdf.main(["--out", str(tmp_path), "--font", str(good_font)]) == 0
    digital = "".join(p.extract_text() for p in PdfReader(str(tmp_path / "ota_digital.pdf")).pages)
    letters = [c for c in digital if not c.isspace()]
    forms = sum(1 for c in letters if 0xFB50 <= ord(c) <= 0xFEFF)
    assert letters and forms / len(letters) >= 0.5
    assert not any(0xE000 <= ord(c) <= 0xF8FF for c in digital)
    folded = unicodedata.normalize("NFKC", digital)
    assert any("؀" <= c <= "ۿ" for c in folded)
    scanned = "".join(p.extract_text() for p in PdfReader(str(tmp_path / "ota_scanned.pdf")).pages)
    assert scanned.strip() == ""
    manifest = json.loads((tmp_path / "manifest.json").read_text(encoding="utf-8"))
    assert manifest["label"] == "synthetic"
    assert set(manifest["pdfs"]) == {"ota_digital.pdf", "ota_broken_tounicode.pdf", "ota_scanned.pdf"}


def test_pdfs_are_reproducible(tmp_path, good_font):
    assert make_synth_pdf.main(["--out", str(tmp_path / "a"), "--font", str(good_font)]) == 0
    assert make_synth_pdf.main(["--out", str(tmp_path / "b"), "--font", str(good_font)]) == 0
    assert _digests(tmp_path / "a") == _digests(tmp_path / "b")
