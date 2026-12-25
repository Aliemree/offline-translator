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
    rows = redhouse_rows(3, start=1)
    o2t = {"bes1": ["tek"], "bes2": ["iki kelime"]}
    rows[2]["ocr_level"] = "CHECK"
    o2t["bes3"] = ["tek"]
    result = merge(redhouse=rows, o2t=o2t)
    flags = {e.latin: e.safe_replace for e in result.entries}
    assert flags == {"bes1": True, "bes2": False, "bes3": False}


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
            {"arabic": "بس َ", "latin": "bes", "gloss": "", "origin": ""}]
    result = merge(wiktionary=wikt)
    assert result.phrases == []
    assert [e.key for e in result.entries] == ["بس"]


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


def test_pack_licence_covers_every_listed_source(tmp_path):
    """A Redhouse-only build with the default closed-class list: the pack
    licence is at least as strict as every source it lists, the
    share-alike text ships, and SOURCES.txt states the licence chosen."""
    redhouse = [{"arabic": "کتاب", "latin_scholarly": "kitāb", "latin": "kitâb", "gloss_en": "book",
                 "ocr_level": "OK", "page": "1500"}]
    result = ms.merge(redhouse=redhouse, wiktionary=[], fallback=[], latin_counts={}, o2t={}, kamus={},
                      holdout=0, seed=24, closed=ms._read(str(TOOLS / "closed_class.tsv")))
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
    pack = json.loads((tmp_path / "sources.json").read_text(encoding="utf-8"))
    licences = {s["license"] for s in pack["sources"]}
    assert "public-domain" in licences and "CC-BY-SA-4.0" in licences
    assert pack["license"] == ms.pack_licence(sorted(licences)) == "CC-BY-SA-4.0"
    assert "LICENSES/CC-BY-SA-4.0.txt" in pack["extraFiles"]
    assert (tmp_path / "LICENSES/CC-BY-SA-4.0.txt").is_file()
    assert "Pack licence: CC-BY-SA-4.0" in (tmp_path / "LICENSES/SOURCES.txt").read_text(encoding="utf-8")


def test_pack_licence_is_strictest_source_licence():
    assert ms.pack_licence(["public-domain"]) == "public-domain"
    assert ms.pack_licence(["public-domain", "CC-BY-4.0"]) == "CC-BY-4.0"
    assert ms.pack_licence(["CC-BY-4.0", "CC-BY-SA-4.0", "public-domain"]) == "CC-BY-SA-4.0"


@pytest.mark.parametrize("licence", ["CC-BY-NC-4.0", "CC-BY-NC-SA-4.0", "CC-BY-ND-4.0", "unknown",
                                     "All rights reserved", "CC-BY-SA-3.0"])
def test_pack_licence_rejects_a_licence_outside_the_allow_list(licence):
    with pytest.raises(SystemExit):
        ms.pack_licence(["public-domain", licence])


def test_own_data_record_url_does_not_name_a_branch():
    rec = ms.own_data_record(ms.CLOSED, TOOLS / "closed_class.tsv", "closed-class list")
    assert "/blob/" not in rec["url"] and "develop" not in rec["url"]
    assert "tools/ota/closed_class.tsv" in rec["title"]
    assert len(rec["sha256"]) == 64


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
    assert rows == [{"arabic": "كتاب", "latin": "kitâb", "gloss": "kitap; yazı, mektup", "origin": "AR", "unsourced": "1"}]


def test_wiktionary_latin_title_takes_spellings():
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|evveliyyât}}\n\n# daha öncesi.\n\n====Yazılışlar====\n: {{l|ota|اوليات}}\n"
    assert pw.parse_page("evveliyyat", page) == [
        {"arabic": "اوليات", "latin": "evveliyyât", "gloss": "daha öncesi", "origin": "", "unsourced": "0"}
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


# closed-class list, homographs, letter names, shown-only meanings


def closed_rows():
    return ms._read(str(TOOLS / "closed_class.tsv"))


def merge_closed(wiktionary=(), o2t=None, closed=None, holdout=0, seed=24, holdout_source="redhouse"):
    return ms.merge(redhouse=[], wiktionary=list(wiktionary), fallback=[], latin_counts={}, o2t=o2t or {},
                    kamus={}, holdout=holdout, seed=seed, holdout_source=holdout_source,
                    closed=closed_rows() if closed is None else closed)


def by_key(result):
    out = {}
    for e in result.entries:
        out.setdefault(e.key, []).append(e)
    return out


def test_closed_class_beats_wiktionary_homograph():
    wikt = [{"arabic": "بو", "latin": "bû", "gloss": "koku", "origin": "FA"},
            {"arabic": "ده", "latin": "dih", "gloss": "köy", "origin": "FA"},
            {"arabic": "ایله", "latin": "ile", "gloss": "ile, birlikte", "origin": "TR"}]
    keys = by_key(merge_closed(wikt))
    assert [(e.latin, e.modern) for e in keys["بو"]] == [("bu", ["bu"])]
    assert [(e.latin, e.safe_replace) for e in keys["ده"]] == [("de,da", False), ("dih", False)]
    assert [(e.source_ids, e.gloss) for e in keys["ایله"]] == [([ms.CLOSED], "")]


def test_short_keys_never_safe_replace():
    keys = by_key(merge_closed())
    for word in ["و", "بو", "او", "ده", "بن", "که"]:
        assert not keys[word][0].safe_replace, word
    # ایله is also "eyle" (imperative of eylemek): never replaced.
    assert not keys["ایله"][0].safe_replace
    assert keys["اولدی"][0].modern == ["oldu"] and keys["اولدی"][0].safe_replace


def test_homograph_never_safe_replace():
    wikt = [{"arabic": "کلمه", "latin": "kelime", "gloss": "söz", "origin": "AR"},
            {"arabic": "کلمه", "latin": "gülme", "gloss": "gülmek", "origin": "TR"},
            {"arabic": "قلمی", "latin": "kalemî", "gloss": "yazı", "origin": "AR"},
            {"arabic": "قلمی", "latin": "kalemî", "gloss": "kalem", "origin": "FA"}]
    o2t = {"kelime": ["söz"], "gülme": ["gülme"], "kalemi": ["yazılı"]}
    keys = by_key(merge_closed(wikt, o2t=o2t, closed=[]))
    assert {e.latin: e.safe_replace for e in keys["کلمه"]} == {"kelime": False, "gülme": False}
    assert [e.safe_replace for e in keys["قلمی"]] == [False]


def test_one_letter_headwords_only_from_closed_class():
    wikt = [{"arabic": "ا", "latin": "elif", "gloss": "elif", "origin": ""},
            {"arabic": "و", "latin": "vav", "gloss": "Osmanlı alfabesindeki 29. harf", "origin": ""},
            {"arabic": "ه", "latin": "he", "gloss": "h", "origin": ""}]
    keys = by_key(merge_closed(wikt))
    assert "ا" not in keys and "ه" not in keys
    assert [(e.latin, e.modern) for e in keys["و"]] == [("ve", ["ve"])]
    assert merge_closed(wikt).counts["one_letter_rows_dropped"] == 3


def test_wiktionary_meaning_shown_never_safe_replace():
    wikt = [{"arabic": "نوین", "latin": "nevîn", "gloss": "Yeni", "origin": "FA"},
            {"arabic": "ابیض", "latin": "ebyaz", "gloss": "Beyaz; ak", "origin": "AR"},
            {"arabic": "استانبول", "latin": "İstanbul", "gloss": "İstanbul", "origin": ""},
            {"arabic": "تازه", "latin": "tâze", "gloss": "Taze, yeni ve beyaz", "origin": "FA"}]
    keys = by_key(merge_closed(wikt, closed=[]))
    assert [(e.modern, e.safe_replace) for e in keys["نوین"]] == [(["yeni"], False)]
    assert keys["ابیض"][0].modern == ["beyaz"]
    assert keys["استانبول"][0].modern == ["İstanbul"]


@pytest.mark.parametrize("gloss", ["Osmanlı alfabesindeki 29. harf", "29", "sıra sayısı", "harf adı"])
def test_alphabet_and_number_meanings_are_no_equivalent(gloss):
    assert ms.short_part(gloss) is None


def test_closed_class_never_held_out():
    wikt = [{"arabic": "ک" + "ت" * (i + 1), "latin": f"kit{i}", "gloss": "", "origin": ""} for i in range(5)]
    wikt.append({"arabic": "ایله", "latin": "ile", "gloss": "", "origin": ""})
    result = merge_closed(wikt, holdout=100, holdout_source="wiktionary")
    assert "ایله" not in {r["arabic"] for r in result.holdout}
    assert len(result.holdout) == 5


def test_phrases_with_a_held_out_word_dropped():
    wikt = [{"arabic": "ک" + "ت" * (i + 1), "latin": f"kit{i}", "gloss": "", "origin": ""} for i in range(10)]
    phrases = [{"arabic": "احقاق " + r["arabic"], "latin": "ihkâk-ı " + r["latin"], "gloss": "", "origin": ""}
               for r in wikt]
    result = merge_closed(wikt + phrases, closed=[], holdout=4, holdout_source="wiktionary")
    held = {ms.leak_key(r["arabic"]) for r in result.holdout}
    assert len(result.phrases) == 6
    assert not any(ms.leak_key(w) in held for p in result.phrases for w in p.key.split())
    assert result.counts["phrases_dropped_for_holdout"] == 4


def test_missing_column_names_file_and_line(tmp_path):
    bad = tmp_path / "w.tsv"
    bad.write_text("arabic\tlatin\tgloss\torigin\nکتاب\tkitâb\tkitap\t\nکتاب\n", encoding="utf-8")
    with pytest.raises(SystemExit, match=r"w\.tsv:3"):
        ms._read(str(bad))


def test_pack_sources_name_own_data_licence(tmp_path):
    wikt = [{"arabic": "كتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}]
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(merge_closed(wikt), sources, tmp_path, "2026-12-25", TOOLS / "suffixes.tsv")
    text = (tmp_path / "LICENSES" / "SOURCES.txt").read_text(encoding="utf-8")
    assert text.count("GPL-3.0") == 1 and "also available\nunder GPL-3.0." in text
    assert "suffixes.tsv" in text and "licensed CC-BY-SA-4.0" in text
    pack = json.loads((tmp_path / "sources.json").read_text(encoding="utf-8"))
    assert {s["license"] for s in pack["sources"]} == {"CC-BY-SA-4.0"}


def test_pack_key_matches_shared_vectors():
    """The Python key equals `ota::lexicon::pack_key` on the vectors the
    Rust test `pack_key_matches_shared_tsv` reads, so S5a cannot leak through
    a folding difference between the two."""
    path = TOOLS.parent.parent / "app/src/test/resources/ota/pack_keys.tsv"
    rows = [line.split("\t") for line in path.read_text(encoding="utf-8").splitlines()
            if line.strip() and not line.startswith("#")]
    assert len(rows) >= 20
    hex_text = lambda h: "".join(chr(int(c, 16)) for c in h.split())  # noqa: E731
    for word, key, _note in rows:
        assert ms.match_key(hex_text(word)) == hex_text(key), word


# parse_wiktionary per etymology


WIKT_DUR = """==Osmanlı Türkçesi==

===Köken 1===
{{k|ar|dil=ota}} {{l|ar|دُرّ}}
====Ad====
{{ota-ad|dürr}}
# [[inci]]

====Eş anlamlılar====
* {{l|ota|اینجی|tr=inci}}

===Köken 2===
{{k|fa|dil=ota}} {{l|ar|در}}

====Ad====
{{ota-ad|der}}
# {{t|mimarlık|dil=ota}} [[kapı]]

===Köken 3===

===Son ek===
{{başlık başı|ota|son ek|baş=ـدر|tr=-dır|tr2=-dir}}
# [[-dır]], [[-dir]]
"""

WIKT_O = """==Osmanlı Türkçesi==

===Köken 1===
{{k|dil=ota|otk}} {{l|otk|𐰆𐰞|tr=ol}}.

====Adıl====
{{başlık başı|ota|adıl|tr=o}}
# {{t|dil=ota|şahıs zamirleri}} [[o]]
#:{{örnek|dil=ota|'''او''' نه دیدی؟ — '''O''' ne dedi?}}

===Köken 2===
{{k|dil=ota|otk}} {{l|otk|𐰋|tr=eb}}.

====Ad====
{{ota-ad|ev}}
# {{t|dil=ota|mimarlık}} [[ev]]

====Çekimleme====
{{ota-ad-tablo|ev}}
"""


def test_wiktionary_each_etymology_own_reading_and_meaning():
    assert pw.parse_page("در", WIKT_DUR) == [
        {"arabic": "در", "latin": "dürr", "gloss": "inci", "origin": "AR", "unsourced": "0"},
        {"arabic": "در", "latin": "der", "gloss": "kapı", "origin": "FA", "unsourced": "0"},
    ]
    # The one-letter reading `o` is refused (as `ç` is); the closed-class
    # list gives او `o`. `ev` keeps its own meaning, not the first sense.
    assert pw.parse_page("او", WIKT_O) == [
        {"arabic": "او", "latin": "ev", "gloss": "ev", "origin": "TR", "unsourced": "0"},
    ]


def test_wiktionary_letter_head_gives_no_row():
    page = "==Osmanlı Türkçesi==\n===Harf===\n{{başlık başı|ota|harf|baş=ـا / ا|tr=elif}}\n# [[elif]]\n"
    assert pw.parse_page("ا", page) == []


def test_wiktionary_homograph_page_turns_off_safe_replace():
    rows = pw.parse_page("در", WIKT_DUR)
    result = merge_closed(rows, o2t={"durr": ["inci"], "der": ["kapı"]}, closed=[])
    assert [(e.latin, e.safe_replace) for e in result.entries] == [("der", False), ("dürr", False)]


def test_shown_meaning_lowered_the_turkish_way():
    wikt = [{"arabic": "حکمت", "latin": "hikmet", "gloss": "İnsan; bilgi", "origin": "AR"},
            {"arabic": "قلمی", "latin": "kalemî", "gloss": "Işık", "origin": "AR"},
            {"arabic": "نور", "latin": "nûr", "gloss": "Aydınlık, ışık; insan yüzü", "origin": "AR"}]
    keys = by_key(merge_closed(wikt, closed=[]))
    assert keys["حکمت"][0].modern == ["insan"]
    assert keys["قلمی"][0].modern == ["ışık"]


def test_wiktionary_reading_drops_soft_hyphen():
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|hik­met}}\n# bilgelik\n"
    assert pw.parse_page("حکمت", page)[0]["latin"] == "hikmet"


def test_coverage_counts_words_without_punctuation():
    import lex_coverage as cv
    entries = [{"key": "کتاب", "latin": "kitâb", "modern": "kitap"}]
    out = cv.coverage(entries, ["كتاب، کتاب؛ قلم ١٢"], top=5)
    assert (out["tokens"], out["coveredTokens"], out["types"]) == (3, 2, 2)
    assert out["topUncovered"] == [["قلم", 1]]


def test_wiktionary_head_reading_is_first_positional_argument():
    page = "==Osmanlı Türkçesi==\n===Köken===\n{{devralınan|ota|trk-pro|*kẹl-}}.\n===Eylem===\n{{ota-eylem|baş=گلمك|gelmek}}\n# [[gelmek]]\n"
    assert pw.parse_page("كلمك", page) == [
        {"arabic": "كلمك", "latin": "gelmek", "gloss": "gelmek", "origin": "TR", "unsourced": "0"}]


def test_shown_meaning_keeps_capital_of_a_name():
    wikt = [{"arabic": "بحر اطلسی", "latin": "bahr-i atlasî", "gloss": "Atlas Okyanusu", "origin": "AR"}]
    assert merge_closed(wikt, closed=[]).phrases[0].modern == ["Atlas Okyanusu"]


def test_shown_meaning_keeps_capital_of_a_one_word_name():
    wikt = [{"arabic": "بیروت", "latin": "beyrut", "gloss": "Beyrut", "origin": ""},
            {"arabic": "اعراب", "latin": "a'râb", "gloss": "Araplar; bedeviler", "origin": "AR"},
            {"arabic": "عرب", "latin": "arab", "gloss": "Arap; Araplar ile ilgili", "origin": "AR"},
            {"arabic": "کتاب", "latin": "kitâb", "gloss": "Kitap; bir kitap", "origin": "AR"}]
    keys = by_key(merge_closed(wikt, closed=[]))
    assert keys["بیروت"][0].modern == ["Beyrut"]
    assert keys["اعراب"][0].modern == ["Araplar"]
    assert keys["کتاب"][0].modern == ["kitap"]


@pytest.mark.parametrize("gloss", ["harfiyen", "sayısız", "sayılı", "sayın", ])
def test_words_starting_with_harf_or_sayi_are_equivalents(gloss):
    assert ms.short_part(gloss) == gloss


@pytest.mark.parametrize("gloss", ["harfi", "harfler", "sayılar", "sayısı"])
def test_letter_and_number_word_forms_are_no_equivalent(gloss):
    assert ms.short_part(gloss) is None


def test_wiktionary_entity_in_wiki_source_decoded():
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|cem&#39;iyyet}}\n# dernek\n"
    assert pw.parse_page("جمعیت", page)[0]["latin"] == "cem'iyyet"
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|intifâ&#39}}\n# yararlanma\n"
    assert pw.parse_page("انتفاع", page)[0]["latin"] == "intifâ'"


@pytest.mark.parametrize("written", ["ta3mîm", "a#b", "re;y", "taxi"])
def test_wiktionary_reading_with_foreign_character_gives_no_row(written):
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|" + written + "}}\n# anlam\n"
    assert pw.parse_page("انتفاع", page) == []


@pytest.mark.parametrize(
    "written, plain",
    [("nisyān", "nisyân"), ("merḥabâ", "merhabâ"), ("taṣrîḥ", "tasrîh"), ("yañılmak", "yanılmak"), ("sôfî", "sofî")],
)
def test_wiktionary_scholarly_letters_folded(written, plain):
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|" + written + "}}\n# anlam\n"
    assert pw.parse_page("نسیان", page)[0]["latin"] == plain


@pytest.mark.parametrize(
    "title, written, plain",
    [("تعلم", "taal-lüm", "taallüm"), ("مشاییخ", "me-şâyih", "meşâyih"),
     ("انتهاء", "enderü'l-vukû", "enderü'l-vukû"), ("فجر کاذب", "fecr-i kâzib", "fecr-i kâzib")],
)
def test_wiktionary_syllable_hyphen_dropped_only_without_arabic_boundary(title, written, plain):
    page = "==Osmanlı Türkçesi==\n===Ad===\n{{ota-ad|" + written + "}}\n# anlam\n"
    assert pw.parse_page(title, page)[0]["latin"] == plain


def test_unsourced_wiktionary_rows_are_unverified():
    page = WIKT_PAGE
    rows = pw.parse_page("كتاب", page) + pw.parse_page("در", WIKT_DUR)
    keys = by_key(merge_closed(rows, closed=[]))
    assert [e.unverified for e in keys["کتاب"]] == [True]
    assert [e.unverified for e in keys["در"]] == [False, False]
    assert merge_closed(rows, closed=[]).counts["unverified_wiktionary_entries"] == 1


def test_closed_class_word_keeps_dictionary_reading_as_second_record(tmp_path):
    rows = pw.parse_page("او", WIKT_O)
    result = merge_closed(rows)
    assert [(e.latin, e.source_ids, e.safe_replace) for e in by_key(result)["او"]] == [
        ("o", [ms.CLOSED], False), ("ev", [ms.WIKTIONARY], False)]
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, "2026-12-25", TOOLS / "suffixes.tsv")
    lines = [line.split("\t")[:2] for line in (tmp_path / "entries.tsv").read_text(encoding="utf-8").splitlines()]
    assert [r for r in lines if r[0] == "او"] == [["او", "o"], ["او", "ev"]]


def test_gaf_spelling_not_folded_into_closed_class_kaf_word():
    wikt = [{"arabic": "گه", "latin": "geh", "gloss": "bazen", "origin": "FA"}]
    keys = by_key(merge_closed(wikt))
    assert [e.latin for e in keys["که"]] == ["ki"]
    assert [(e.latin, e.modern) for e in keys["گه"]] == [("geh", ["bazen"])]


def test_harmony_empty_when_variants_disagree():
    assert ms.harmony("de,da") == ""
    assert ms.harmony("ile,ilen") == "FRONT"


def test_langid_model_ships_with_its_scale_and_training_sources(tmp_path):
    """`--langid` copies the language model into the build input, lists it
    in `extraFiles` with the scale from the builder's summary, and names its
    training text in the pack's sources, attribution and SOURCES.txt."""
    model_dir = tmp_path / "model"
    model_dir.mkdir()
    model = model_dir / "langid.bin"
    model.write_bytes(b"OTAI" + bytes(20))
    (model_dir / "langid.bin.json").write_text(json.dumps({"langidScale": 0.125}), encoding="utf-8")
    training = [{"id": "wikipedia-fa", "title": "Vikipedi (fa), rastgele madde girişleri",
                 "license": "CC-BY-SA-4.0", "url": "https://fa.wikipedia.org",
                 "sha256": "ab" * 32, "attribution": "Wikipedia contributors (fa), CC BY-SA 4.0."},
                {"id": ms.WIKTIONARY, "title": "Vikisözlük baş kelimeleri", "license": "CC-BY-SA-4.0",
                 "url": "https://tr.wiktionary.org", "sha256": "cd" * 32}]
    wikt = [{"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}]
    result = merge(wiktionary=wikt)
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    out = tmp_path / "out"
    ms.write_build_input(result, sources, out, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv",
                         langid=model, langid_sources=training)
    pack = json.loads((out / "sources.json").read_text(encoding="utf-8"))
    assert "langid.bin" in pack["extraFiles"]
    assert (out / "langid.bin").read_bytes() == model.read_bytes()
    assert pack["langidScale"] == 0.125
    assert any(s["name"] == training[0]["title"] for s in pack["sources"])
    # The lexicon's own Vikisözlük record is not listed twice.
    assert not any(s["name"] == training[1]["title"] for s in pack["sources"])
    assert len({s["name"] for s in pack["sources"]}) == len(pack["sources"])
    assert "Wikipedia contributors (fa)" in pack["attribution"]
    text = (out / "LICENSES/SOURCES.txt").read_text(encoding="utf-8")
    assert "langid.bin" in text and training[0]["title"] in text



@pytest.mark.parametrize("training", [
    {"id": "wikipedia-fa-nc", "title": "NC metin", "license": "CC-BY-NC-SA-4.0",
     "url": "https://example.invalid", "sha256": "ab" * 32},
    {"id": "<wikt>", "title": "Vikisözlük, başka lisansla", "license": "CC-BY-4.0",
     "url": "https://tr.wiktionary.org", "sha256": "cd" * 32},
])
def test_langid_training_source_outside_the_audit_stops_the_build(tmp_path, training):
    """A training record under a licence the pack cannot carry, or one that
    reuses a catalog id under another licence, never reaches the pack."""
    training = dict(training)
    if training["id"] == "<wikt>":
        training["id"] = ms.WIKTIONARY
    model = tmp_path / "langid.bin"
    model.write_bytes(b"OTAI" + bytes(20))
    (tmp_path / "langid.bin.json").write_text(json.dumps({"langidScale": 0.125}), encoding="utf-8")
    result = merge(wiktionary=[{"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}])
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    with pytest.raises(SystemExit):
        ms.write_build_input(result, sources, tmp_path / "out", created="2026-12-25",
                             suffixes=TOOLS / "suffixes.tsv", langid=model, langid_sources=[training])

@pytest.mark.parametrize("flags", [["--langid", "langid.bin"], ["--langid-sources", "training.json"]])
def test_langid_and_its_sources_go_together(tmp_path, flags):
    """A model without its training sources would ship without their
    attribution; sources without a model would be ignored silently."""
    with pytest.raises(SystemExit, match="go together"):
        ms.main(["--out", str(tmp_path / "out"), *flags])
    assert not (tmp_path / "out").exists()


def test_training_record_names_a_catalog_source_the_lexicon_does_not_use(tmp_path):
    """A training record whose id is a catalog source with no lexicon rows is
    listed as the training record describes it, as in SOURCES.txt."""
    model = tmp_path / "langid.bin"
    model.write_bytes(b"OTAI" + bytes(20))
    (tmp_path / "langid.bin.json").write_text(json.dumps({"langidScale": 0.125}), encoding="utf-8")
    training = {"id": "kamus-i-turki-1899", "title": "Kâmûs-ı Türkî, model eğitim metni",
                "license": "public-domain", "url": "https://example.invalid/kamus", "sha256": "ef" * 32}
    result = merge(wiktionary=[{"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}])
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    catalog_title = next(s["title"] for s in sources["sources"] if s["id"] == training["id"])
    out = tmp_path / "out"
    pack = ms.write_build_input(result, sources, out, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv",
                                langid=model, langid_sources=[training])
    names = [s["name"] for s in pack["sources"]]
    assert training["title"] in names and catalog_title not in names
    listed = next(s for s in pack["sources"] if s["name"] == training["title"])
    assert (listed["url"], listed["sha256"]) == (training["url"], training["sha256"])
    text = (out / "LICENSES/SOURCES.txt").read_text(encoding="utf-8")
    assert training["title"] in text and catalog_title not in text


def test_no_langid_means_no_model_entry(tmp_path):
    wikt = [{"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR"}]
    result = merge(wiktionary=wikt)
    sources = json.loads((TOOLS / "sources.json").read_text(encoding="utf-8"))
    ms.write_build_input(result, sources, tmp_path, created="2026-12-25", suffixes=TOOLS / "suffixes.tsv")
    pack = json.loads((tmp_path / "sources.json").read_text(encoding="utf-8"))
    assert "langid.bin" not in pack["extraFiles"]
    assert "langidScale" not in pack


def test_merged_record_harmony_covers_every_variant():
    """The harmony field of a merged record is computed over all of its
    comma-separated readings: `ده` "de,da" carries no harmony, so the
    suffix analyser does not force front suffixes on "da"."""
    keys = by_key(merge_closed())
    assert keys["ده"][0].latin == "de,da"
    assert keys["ده"][0].harmony == ""
    assert keys["بو"][0].harmony == "BACK"


def _ota(title: str, heads: str) -> list[dict]:
    return pw.parse_page(title, "==Osmanlı Türkçesi==\n===Ad===\n" + heads)


def test_named_tr_is_the_head_reading():
    """`tr=` before the inflection keywords is the head's reading; Arabic
    positional arguments and keywords such as `plural`/`f1` are not."""
    rows = _ota("ذنب", "{{ota-ad|tr=zenb|plural|ذنوب|f1|tr=zünūb}}\n# günah\n")
    assert [(r["latin"], r["gloss"]) for r in rows] == [("zenb", "günah")]
    rows = _ota("ذنوب", "{{ota-ad|ذنوب|tr=zünûb}}\n# günahlar\n")
    assert [r["latin"] for r in rows] == ["zünûb"]
    assert [r["latin"] for r in _ota("قلم", "{{ota-ad|kalem|plural|اقلام}}\n# kalem\n")] == ["kalem"]
    assert [r["latin"] for r in _ota("عظم", "{{ota-ad|azim|pl=عظام}}\n# kemik\n")] == ["azim"]
    assert [r["latin"] for r in _ota("وهاب", "{{ota-özel ad|tr=vehhâb}}\n# Allah\n")] == ["vehhâb"]


def test_head_with_only_named_reading_starts_its_own_block():
    """`{{ota-sıfat|tr=…}}` is a head: its definitions belong to its own
    reading, not to the previous head's."""
    rows = _ota("کبیر", "{{ota-ad|kebîr}}\n# büyüklük\n===Sıfat===\n{{ota-sıfat|tr=kibr}}\n# büyük\n")
    assert sorted((r["latin"], r["gloss"]) for r in rows) == [("kebîr", "büyüklük"), ("kibr", "büyük")]
    # A head with no reading at all ends the previous block too.
    rows = _ota("کبیر", "{{ota-ad|kebîr}}\n# büyüklük\n{{ota-sıfat|ذنوب}}\n# başka\n")
    assert [(r["latin"], r["gloss"]) for r in rows] == [("kebîr", "büyüklük")]


@pytest.mark.parametrize("title,reading,unverified", [
    ("نفرت", "refret", True),
    ("عابرات", "bagza", True),
    ("قوز", "hazân", True),
    ("نفرت", "nefret", False),
    ("عشق", "aşk", False),
    ("ادب", "edeb", False),
    ("قلم", "kalem", False),
    ("کوزل", "güzel", False),
    ("ثمره", "semere", False),
    ("ضرر", "zarar", False),
    ("ایچون", "içün", False),
    ("و", "ve", False),
    ("سیه چاک", "siyeh çâk", False),
    ("سیه چاک", "neçâk", True),
    ("ام الخبائث", "ümmü'l-habâis", False),
    ("الصحابة", "Sahabe", False),
    ("اختر دنباله دار", "ahter-i dünbâledâr", False),
    ("روم\u200cایلی", "Rumeli, Rumili", False),
    ("نفرت", "nefret, refret", True),
])
def test_reading_that_does_not_fit_the_spelling_is_unverified(title, reading, unverified):
    """A reading whose first letter cannot come from the spelling's first
    letter (word by word when both have the same number of words) is marked
    unverified, even on a sourced page."""
    rows = _ota(title, "{{ota-ad|" + reading + "}}\n# anlam\n")
    assert [r["unsourced"] for r in rows] == ["1" if unverified else "0"]


def test_unverified_share_counts_entries_and_phrases_with_their_own_totals():
    rows = [
        {"arabic": "کتاب", "latin": "kitâb", "gloss": "kitap", "origin": "AR", "unsourced": "1"},
        {"arabic": "قلم", "latin": "kalem", "gloss": "kalem", "origin": "AR", "unsourced": "0"},
        {"arabic": "اخذ و عطا", "latin": "ahz u atâ", "gloss": "alışveriş", "origin": "AR", "unsourced": "1"},
    ]
    c = merge_closed(rows, closed=[]).counts
    assert (c["unverified_wiktionary_entries"], c["wiktionary_entries"]) == (1, 2)
    assert (c["unverified_wiktionary_phrases"], c["wiktionary_phrases"]) == (1, 1)


def test_phrase_reading_must_split_over_its_words():
    """A phrase reading is kept only in variants with one part per word (a
    part starting with a hyphen joins the part before it); a phrase with no
    such variant is dropped and counted, so the pack never spreads one
    reading over several words."""
    rows = [
        {"arabic": "اخذ و قبض", "latin": "ahzükabz", "gloss": "", "origin": "AR", "unsourced": "0"},
        {"arabic": "اقصای شرق", "latin": "aksâ -yı şark", "gloss": "", "origin": "AR", "unsourced": "0"},
        {"arabic": "بیت المال", "latin": "beytülmâl, beyt-i mâl, beyt ül mâl", "gloss": "", "origin": "AR",
         "unsourced": "0"},
    ]
    result = merge_closed(rows, closed=[])
    readings = {p.key: p.latin for p in result.phrases}
    assert readings == {"اقصای شرق": "aksâ-yı şark", "بیت المال": "beyt-i mâl"}
    assert result.counts["phrases_dropped_part_count"] == 1


def test_two_word_compound_read_as_one_word_splits_at_a_known_reading():
    """A Persian compound printed as two words but read as one (جلوه ساز
    "cilvesâz") is split where one word's own reading ends or starts it;
    with the article ال on the second word the reading assimilates
    ("filhakîka") and the phrase is dropped."""
    def row(arabic, latin):
        return {"arabic": arabic, "latin": latin, "gloss": "", "origin": "FA", "unsourced": "0"}
    rows = [row("جلوه ساز", "cilvesâz"), row("ساز", "sâz"), row("بی گناه", "bîgünah"), row("بی", "bî"),
            row("فی الحقیقه", "filhakîka"), row("فی", "fî"), row("مه پیکر", "mehpeyker")]
    result = merge_closed(rows, closed=[])
    readings = {p.key: p.latin for p in result.phrases}
    assert readings == {"جلوه ساز": "cilve sâz", "بی گناه": "bî günah"}
    assert result.counts["phrases_dropped_part_count"] == 2


# Frequent short words of real print, from the İntibâh IA text layer (not a
# ground-truth page) and the Mecelle: the curated list reads them first.
@pytest.mark.parametrize("arabic,first", [
    ("و", "ve"), ("بو", "bu"), ("شو", "şu"), ("ایله", "ile,eyle"), ("ایچون", "içün"),
    ("در", "dır,dir,dur,dür,der"), ("بن", "ben"), ("بر", "bir"), ("علی", "Ali"),
    ("الله", "Allah"), ("اله", "ile"), ("له", "le,la"), ("دیو", "diye"),
    ("ایمش", "imiş"), ("سن", "sen"), ("دها", "daha"), ("وار", "var"), ("یوق", "yok"),
    ("هم", "hem"), ("قلم", "kalem"), ("بک", "bey"), ("کبی", "gibi"), ("دکل", "değil"),
    ("اوزره", "üzre"), ("بکا", "baña"), ("سکا", "saña"),
])
def test_curated_list_reads_frequent_short_words_first(arabic, first):
    rows = [{"arabic": "علی", "latin": "illî", "gloss": "", "origin": "AR", "unsourced": "1"},
            {"arabic": "اله", "latin": "ilâh", "gloss": "tanrı", "origin": "AR", "unsourced": "0"},
            {"arabic": "له", "latin": "leh", "gloss": "Polonyalı", "origin": "", "unsourced": "0"},
            {"arabic": "بکاء", "latin": "bükâ", "gloss": "ağlama", "origin": "AR", "unsourced": "0"}]
    keys = by_key(merge_closed(rows))
    record = keys[arabic][0]
    assert record.latin == first
    assert ms.CLOSED in record.source_ids


def test_final_hamza_reading_of_a_closed_word_adds_no_second_record():
    """شیء "şey'" folds onto the closed-class شی "şey" (final hamza in
    pack_key); a reading that differs only by the hamza apostrophe is the
    same word, so شی keeps one record and stays OK."""
    rows = [{"arabic": "شیء", "latin": "şey'", "gloss": "nesne", "origin": "AR", "unsourced": "0"}]
    result = merge_closed(rows)
    assert [e.latin for e in result.entries if ms.match_key(e.key) == "شی"] == ["şey"]


# A spelling with another plausible Ottoman reading (بن ben/bin, سن sen/sinn)
# has one closed-class row per reading, each marked ambiguous: every reading
# becomes its own record, so no single reading is OK without context.
@pytest.mark.parametrize("arabic,readings", [
    ("بن", ["ben", "bin"]), ("بر", ["bir", "ber"]), ("سن", ["sen", "sinn"]),
    ("علی", ["Ali", "alâ", "illî"]), ("دها", ["daha", "dehâ"]),
])
def test_ambiguous_closed_word_has_one_record_per_reading_listed_order(arabic, readings):
    rows = [{"arabic": "علی", "latin": "illî", "gloss": "", "origin": "AR", "unsourced": "1"},
            {"arabic": "دها", "latin": "dehâ", "gloss": "dâhîlik", "origin": "AR", "unsourced": "0"}]
    records = by_key(merge_closed(rows))[arabic]
    assert [e.latin for e in records] == readings
    closed = [e for e in records if ms.CLOSED in e.source_ids]
    assert len(closed) >= 2


def test_ambiguous_closed_records_are_written_in_list_order(tmp_path):
    result = merge_closed()
    sources = {"sources": [ms.closed_class_record(TOOLS / "closed_class.tsv")]}
    ms.write_build_input(result, sources, tmp_path, "2026-12-25", TOOLS / "suffixes.tsv")
    rows = [line.split("\t") for line in (tmp_path / "entries.tsv").read_text(encoding="utf-8").splitlines()[1:]]
    assert [r[1] for r in rows if r[0] == "بر"] == ["bir", "ber"]
    assert [r[1] for r in rows if r[0] == "سن"] == ["sen", "sinn"]


def test_ambiguous_marker_must_match_the_rows():
    row = lambda arabic, latin, amb: {"arabic": arabic, "latin": latin, "modern": "", "safe_replace": "0",  # noqa: E731
                                      "origin": "TR", "ambiguous": amb}
    # Two readings of one spelling without the marker.
    with pytest.raises(ValueError, match="ambiguous"):
        merge_closed(closed=[row("سن", "sen", "0"), row("سن", "sinn", "0")])
    # The marker on a spelling with one reading.
    with pytest.raises(ValueError, match="ambiguous"):
        merge_closed(closed=[row("سن", "sen", "1")])
    merge_closed(closed=[row("سن", "sen", "1"), row("سن", "sinn", "1")])
