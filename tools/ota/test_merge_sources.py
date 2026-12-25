"""Tests for the Ottoman lexicon merge (spec 8.5, 19.1, 19.2, 19.4).

Run: python -m pytest tools/ota
The merge turns per-source TSV files into the input directory of
`ota_lex_build`. These tests pin the rules the pack depends on: the S5a
held-out set never reaches the pack under any source or spelling, source
priority, the `unverified` and `safe_replace` flags, the frequency formula,
and the share-alike licence when Vikisözlük data is merged.
"""

import csv
import json
import math
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent))

import merge_sources as ms  # noqa: E402
import parse_redhouse as pr  # noqa: E402
import parse_wiktionary as pw  # noqa: E402

TOOLS = Path(__file__).resolve().parent


def redhouse_rows(n, level="OK", start=0):
    """`n` distinct Redhouse rows: Arabic key `ب` + n letters of `س`."""
    rows = []
    for i in range(start, start + n):
        rows.append(
            {
                "arabic": "ب" + "س" * (i + 1),
                "latin_scholarly": f"bes{i}",
                "latin": f"bes{i}",
                "gloss_en": f"gloss {i}",
                "ocr_level": level,
                "page": "12",
            }
        )
    return rows


def merge(redhouse=(), wiktionary=(), fallback=(), freq=None, o2t=None, kamus=None, holdout=0, seed=24):
    return ms.merge(
        redhouse=list(redhouse),
        wiktionary=list(wiktionary),
        fallback=list(fallback),
        latin_counts=freq or {},
        o2t=o2t or {},
        kamus=kamus or {},
        holdout=holdout,
        seed=seed,
    )


def pack_keys(result):
    return {ms.leak_key(e.key) for e in result.entries}


def test_holdout_never_in_pack_entries():
    result = merge(redhouse=redhouse_rows(50), holdout=20)
    held = {ms.leak_key(r["arabic"]) for r in result.holdout}
    assert len(held) == 20
    assert not held & pack_keys(result)
    assert len(result.entries) == 30


def test_holdout_is_deterministic():
    rows = redhouse_rows(200)
    a = merge(redhouse=rows, holdout=50)
    b = merge(redhouse=list(reversed(rows)), holdout=50)
    assert [r["arabic"] for r in a.holdout] == [r["arabic"] for r in b.holdout]
    c = merge(redhouse=rows, holdout=50, seed=25)
    assert [r["arabic"] for r in a.holdout] != [r["arabic"] for r in c.holdout]


def test_holdout_takes_only_ok_redhouse_rows():
    rows = redhouse_rows(10, level="CHECK") + redhouse_rows(10, start=10)
    result = merge(redhouse=rows, holdout=100)
    assert len(result.holdout) == 10
    assert all(r["ocr_level"] == "OK" for r in result.holdout)


def test_holdout_from_wiktionary_when_asked():
    wikt = [{"arabic": "ک" + "ت" * (i + 1), "latin": f"kit{i}", "gloss": "", "origin": ""} for i in range(30)]
    wikt.append({"arabic": "ملت اسلام", "latin": "millet-i islâm", "gloss": "", "origin": ""})
    result = ms.merge(redhouse=redhouse_rows(5), wiktionary=wikt, fallback=[], latin_counts={}, o2t={},
                      kamus={}, holdout=10, seed=24, holdout_source="wiktionary")
    held = {ms.leak_key(r["arabic"]) for r in result.holdout}
    assert len(held) == 10
    assert all(r["latin"].startswith("kit") for r in result.holdout)
    assert not held & pack_keys(result)
    assert len(result.entries) == 5 + 20


def test_holdout_skips_one_letter_headwords():
    wikt = [{"arabic": "آ", "latin": "medli elif", "gloss": "", "origin": ""},
            {"arabic": "ب", "latin": "be", "gloss": "", "origin": ""},
            {"arabic": "کتاب", "latin": "kitâb", "gloss": "", "origin": ""}]
    result = ms.merge(redhouse=[], wiktionary=wikt, fallback=[], latin_counts={}, o2t={},
                      kamus={}, holdout=10, seed=24, holdout_source="wiktionary")
    assert [r["arabic"] for r in result.holdout] == ["کتاب"]


def test_freq_formula_matches_spec():
    assert ms.freq(0) == 0
    assert ms.freq(1) == round(1000 * math.log(2))
    assert ms.freq(10**40) == 65535
    result = merge(redhouse=redhouse_rows(1), freq={"bes0": 99})
    assert result.entries[0].freq == round(1000 * math.log(100))


def test_redhouse_beats_fallback_pair():
    fallback = [{"arabic": "بس", "latin": "bas"}, {"arabic": "کتاب", "latin": "kitab"}]
    wikt = [{"arabic": "بس", "latin": "bis", "gloss": "yeter", "origin": ""}]
    result = merge(redhouse=redhouse_rows(1), wiktionary=wikt, fallback=fallback)
    by_key = {}
    for e in result.entries:
        by_key.setdefault(e.key, []).append(e)
    assert [e.latin for e in by_key["بس"]] == ["bes0"]
    assert [e.latin for e in by_key["کتاب"]] == ["kitab"]


def test_wiktionary_beats_fallback_pair():
    fallback = [{"arabic": "کتاب", "latin": "kitab"}]
    wikt = [{"arabic": "كتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}]
    result = merge(wiktionary=wikt, fallback=fallback)
    assert [(e.latin, e.unverified) for e in result.entries] == [("kitâb", False)]


def test_fallback_pairs_always_unverified():
    fallback = [{"arabic": "کتاب", "latin": "kitab"}]
    result = merge(fallback=fallback, o2t={"kitab": ["kitap"]})
    (entry,) = result.entries
    assert entry.unverified
    assert not entry.safe_replace


def test_check_headwords_unverified():
    result = merge(redhouse=redhouse_rows(1, level="CHECK"))
    assert result.entries[0].unverified


def test_redhouse_all_unverified_when_sample_fails():
    result = ms.merge(
        redhouse=redhouse_rows(3),
        wiktionary=[],
        fallback=[],
        latin_counts={},
        o2t={},
        kamus={},
        holdout=0,
        seed=24,
        redhouse_unverified=True,
    )
    assert all(e.unverified for e in result.entries)


def test_modern_capped_at_three():
    o2t = {"bes0": ["bir", "iki", "üç", "dört"]}
    kamus = {"بس": "beş"}
    result = merge(redhouse=redhouse_rows(1), o2t=o2t, kamus=kamus)
    assert result.entries[0].modern == ["bir", "iki", "üç"]


def test_modern_order_o2t_then_kamus_then_wiktionary():
    o2t = {"bes0": ["bir"]}
    kamus = {"بس": "kısa karşılık; uzun bir tanım burada devam eder"}
    wikt = [{"arabic": "بس", "latin": "bes0", "gloss": "yeter", "origin": ""}]
    result = merge(redhouse=redhouse_rows(1), o2t=o2t, kamus=kamus, wiktionary=wikt)
    assert result.entries[0].modern == ["bir", "kısa karşılık", "yeter"]


def test_meaning_with_arabic_or_brackets_gives_no_modern():
    wikt = [{"arabic": "اسنان", "latin": "esnân", "gloss": "(سن [sinn] C.); تصفیق اسنان", "origin": ""},
            {"arabic": "بس", "latin": "bes", "gloss": "[[yeter]]", "origin": ""}]
    result = merge(wiktionary=wikt)
    assert {e.latin: e.modern for e in result.entries} == {"esnân": [], "bes": []}


def test_kamus_long_definition_gives_no_modern():
    kamus = {"بس": "dört kelimelik uzun tanım"}
    result = merge(redhouse=redhouse_rows(1), kamus=kamus)
    assert result.entries[0].modern == []


def test_safe_replace_only_single_word_verified():
    rows = redhouse_rows(3)
    o2t = {"bes0": ["tek"], "bes1": ["iki kelime"]}
    rows[2]["ocr_level"] = "CHECK"
    o2t["bes2"] = ["tek"]
    result = merge(redhouse=rows, o2t=o2t)
    flags = {e.latin: e.safe_replace for e in result.entries}
    assert flags == {"bes0": True, "bes1": False, "bes2": False}


def test_holdout_keys_removed_from_all_sources():
    rows = redhouse_rows(30)
    first = merge(redhouse=rows, holdout=5)
    held = [r["arabic"] for r in first.holdout]
    # The same words under Vikisözlük and fallback spellings: Arabic kaf/ye,
    # harakat and a presentation form must all fold onto the held-out key.
    wikt = [{"arabic": "ﺏ" + w[1:] + "َ", "latin": "x", "gloss": "", "origin": ""} for w in held]
    fallback = [{"arabic": w + "ـ", "latin": "y"} for w in held]
    result = merge(redhouse=rows, wiktionary=wikt, fallback=fallback, holdout=5)
    assert [r["arabic"] for r in result.holdout] == held
    assert not {ms.leak_key(w) for w in held} & pack_keys(result)


def test_variant_readings_become_a_clean_list(tmp_path):
    wikt = [{"arabic": "آناطولی", "latin": "Anadolı, Anadolu", "gloss": "Anadolu", "origin": ""}]
    result = merge(wiktionary=wikt)
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
    row = (tmp_path / "entries.tsv").read_text(encoding="utf-8").splitlines()[1].split("\t")
    assert row[1] == "Anadolı,Anadolu"


def test_wiktionary_tsv_keeps_quotes_plain(tmp_path):
    out = tmp_path / "w.tsv"
    pw.write_rows(out, [{"arabic": "آ", "latin": "medli elif", "gloss": 'sesi "a"', "origin": ""}])
    assert out.read_text(encoding="utf-8").splitlines()[1].split("\t")[2] == 'sesi "a"'


def test_phrase_over_eight_words_dropped():
    long = " ".join(["کلمه"] * 9)
    wikt = [{"arabic": long, "latin": "x y", "gloss": "", "origin": ""},
            {"arabic": "ب َ", "latin": "be", "gloss": "", "origin": ""}]
    result = merge(wiktionary=wikt)
    assert result.phrases == []
    assert [e.key for e in result.entries] == ["ب"]


def test_phrase_rows_go_to_phrases():
    wikt = [{"arabic": "ملت اسلام", "latin": "millet-i islâm", "gloss": "", "origin": ""}]
    result = merge(wiktionary=wikt)
    assert result.entries == []
    assert [p.key for p in result.phrases] == ["ملت اسلام"]


def test_wiktionary_makes_pack_cc_by_sa_with_attribution(tmp_path):
    wikt = [{"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}]
    result = merge(redhouse=redhouse_rows(2), wiktionary=wikt)
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
    pack = json.loads((tmp_path / "sources.json").read_text(encoding="utf-8"))
    assert pack["license"] == "CC-BY-SA-4.0"
    assert "Vikisözlük" in pack["attribution"]
    assert "CC BY-SA 4.0" in pack["attribution"]
    lic = [f for f in pack["extraFiles"] if f.startswith("LICENSES/")]
    assert lic
    assert all((tmp_path / f).is_file() for f in lic)
    assert any("Vikisözlük" in (tmp_path / f).read_text(encoding="utf-8") for f in lic)
    names = [s["name"] for s in pack["sources"]]
    assert any("Vikisözlük" in n for n in names)
    assert any("Redhouse" in n for n in names)


def test_without_wiktionary_pack_is_public_domain(tmp_path):
    result = merge(redhouse=redhouse_rows(2))
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
    pack = json.loads((tmp_path / "sources.json").read_text(encoding="utf-8"))
    assert pack["license"] == "public-domain"


def test_build_input_is_byte_stable(tmp_path):
    wikt = [{"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}]
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    outs = []
    for i, rows in enumerate([redhouse_rows(40), list(reversed(redhouse_rows(40)))]):
        d = tmp_path / str(i)
        ms.write_build_input(merge(redhouse=rows, wiktionary=wikt, holdout=10), sources, d, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
        outs.append({p.name: p.read_bytes() for p in sorted(d.rglob("*")) if p.is_file()})
    assert outs[0] == outs[1]


def test_entries_tsv_matches_builder_header(tmp_path):
    result = merge(redhouse=redhouse_rows(2))
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
    header = (tmp_path / "entries.tsv").read_text(encoding="utf-8").splitlines()[0]
    assert header == "key\tlatin\tlatin_scholarly\tpos\torigin\tharmony\tfreq\tmodern\tgloss\tsource_ids\tsafe_replace\tunverified"
    phrases = (tmp_path / "phrases.tsv").read_text(encoding="utf-8").splitlines()[0]
    assert phrases.startswith("words\t")
    rows = list(csv.reader((tmp_path / "entries.tsv").open(encoding="utf-8"), delimiter="\t"))
    assert all(len(r) == 12 for r in rows)


def test_suffix_table_covers_required_groups():
    rows = list(csv.DictReader((TOOLS / "suffixes.tsv").open(encoding="utf-8"), delimiter="\t"))
    assert list(rows[0].keys()) == ["arabic", "latin", "harmony", "slot", "after"]
    latin = {form for r in rows for form in r["latin"].split(",")}
    for form in ["lar", "ler", "ım", "ın", "ı", "sı", "ımız", "ınız", "ları", "a", "da", "dan", "dır", "dı", "ile", "ki"]:
        assert form in latin, form
    assert {r["slot"] for r in rows} >= {"1", "2", "3", "4"}


# parse_redhouse


@pytest.mark.parametrize(
    "scholarly, plain",
    [
        ("ḳalem", "kalem"),
        ("ḥāl", "hâl"),
        ("ṣabr", "sabr"),
        ("żarar", "zarar"),
        ("ʿālem", "âlem"),
        ("ḳātib", "kâtib"),
        ("bāb", "bab"),
        ("ʿaḳl", "akl"),
        ("maʿnā", "ma'na"),
        ("ĕhvĕl", "ehvel"),
        ("ānenin-dūsh", "anenin-duş"),
        ("chārshū", "çarşu"),
        ("qabā", "kaba"),
        ("ghāib", "ğaib"),
    ],
)
def test_scholarly_to_plain(scholarly, plain):
    assert pr.plain_latin(scholarly) == plain


def test_parse_entry_splits_reading_pos_and_gloss():
    entry = pr.parse_entry("A.", "اهول", "ĕhvĕl, a. Very or most frightful, terrific.")
    assert entry == {
        "arabic": "اهول",
        "latin_scholarly": "ĕhvĕl",
        "latin": "ehvel",
        "origin": "AR",
        "gloss_en": "Very or most frightful, terrific",
    }


def test_parse_entry_numbered_senses_keep_first():
    entry = pr.parse_entry("T.", "آی", "ay, s. 1. The moon. 2. A month.")
    assert (entry["latin"], entry["origin"], entry["gloss_en"]) == ("ay", "TR", "The moon")


def test_parse_entry_refuses_line_without_reading():
    assert pr.parse_entry("A.", "اهول", ", a. Very") is None
    assert pr.parse_entry("A.", "", "ĕhvĕl, a. Very") is None


def test_entries_from_ocr_lines():
    page = {
        "page": 282,
        "lines": [
            {"segments": [
                {"script": "latin", "text": "A.", "level": "OK"},
                {"script": "arabic", "text": "اهول", "level": "OK"},
                {"script": "latin", "text": "ĕhvĕl, a. Very or most", "level": "OK"},
            ]},
            {"segments": [{"script": "latin", "text": "frightful, terrific.", "level": "OK"}]},
            {"segments": [
                {"script": "latin", "text": "P.", "level": "OK"},
                {"script": "arabic", "text": "آهون", "level": "CHECK"},
                {"script": "latin", "text": "āhūn, s. An underground shaft.", "level": "OK"},
            ]},
        ],
    }
    rows = pr.entries_from_page(page)
    assert [(r["arabic"], r["latin"], r["ocr_level"], r["page"]) for r in rows] == [
        ("اهول", "ehvel", "OK", "282"),
        ("آهون", "ahun", "CHECK", "282"),
    ]
    assert rows[0]["gloss_en"] == "Very or most frightful, terrific"


# parse_wiktionary


WIKT_PAGE = """==Osmanlı Türkçesi==
{{düzenle|alfabe=Osmanlı Türkçesi|kaynaksız=e}}
===Ad===
{{ota-ad|kitâb}}

# [[kitap]]
# [[yazı]], {{mecaz|dil=tr}} mektup.

====Köken====
{{köken|ar|dil=ota}}

==Arapça==
# [[book]]
"""


def test_wiktionary_reads_reading_gloss_origin():
    rows = pw.parse_page("كتاب", WIKT_PAGE)
    assert rows == [{"arabic": "كتاب", "latin": "kitâb", "gloss": "kitap; yazı, mektup", "origin": "AR"}]


def test_wiktionary_latin_title_takes_spellings():
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|evveliyyât}}\n\n# daha öncesi.\n\n====Yazılışlar====\n: {{l|ota|اوليات}}\n"
    assert pw.parse_page("evveliyyat", page) == [
        {"arabic": "اوليات", "latin": "evveliyyât", "gloss": "daha öncesi", "origin": ""}
    ]


def test_wiktionary_spelling_links_unwrapped_and_mixed_script_dropped():
    page = ("==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|zulm}}\n# zulüm\n"
            "====Yazılışlar====\n: {{l|ota|[[ظلم]]}}\n: {{l|ota|ظلمi}}\n")
    assert [r["arabic"] for r in pw.parse_page("zulm", page)] == ["ظلم"]


def test_wiktionary_skips_one_letter_reading():
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|ç}}\n# ekipman\n"
    assert pw.parse_page("تجهیزات", page) == []


def test_wiktionary_reading_apostrophe_is_ascii():
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|irâ’e}}\n# gösterme\n"
    assert pw.parse_page("ارائه", page)[0]["latin"] == "irâ'e"


@pytest.mark.parametrize(
    "written, plain",
    [("soŋ", "son"), ("iʿtirâf", "i'tirâf"), ("taayYün", "taayyün"), ("Anadolı", "Anadolı"), ("İstanbul", "İstanbul")],
)
def test_wiktionary_reading_in_plain_latin(written, plain):
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|" + written + "}}\n# anlam\n"
    assert pw.parse_page("صوک", page)[0]["latin"] == plain


def test_wiktionary_skips_page_without_ottoman_section():
    assert pw.parse_page("book", "== {{dil|İngilizce}} ==\n# [[kitap]]\n") == []
