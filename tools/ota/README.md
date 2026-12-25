# Ottoman lexicon build (`ota_lex_v1`)

Source rule: only public-domain or commercially usable data enters the pack
(spec 8.5). Every source is listed with URL and SHA-256 in `sources.json`.
Downloaded files, intermediate TSVs, `s5a.tsv` and the built pack stay out
of the repository (`eval-data/ota/` or a scratch directory).

| Source | Use | Pack |
|---|---|---|
| Redhouse 1890 (IA, public domain) | Arabic headword ↔ reading, English gloss | yes |
| Vikisözlük Osmanlı Türkçesi (CC BY-SA 4.0) | Arabic spelling ↔ reading, Turkish meaning | yes; pages marked `kaynaksız=e` give `unverified` records |
| Ottoman2Turkish (HF, licence only in card metadata) | modern equivalents | no, until its definitions' source is known |
| LATOC (Zenodo, no text) | frequency | no text available |
| `closed_class.tsv` (OkumaHane) | function words, `olmak`/`etmek` forms | yes; highest priority |
| `suffixes.tsv` (OkumaHane) | suffix table | yes; in every pack |

Pack licence: the strictest licence of the sources the pack lists
(`merge_sources.pack_licence`). OkumaHane's own data is CC-BY-SA-4.0 in a
pack (`OWN_DATA_LICENCE`; GPL-3.0 in this repository), so every pack is
CC-BY-SA-4.0 and ships `LICENSES/CC-BY-SA-4.0.txt`.

Priority for one key: closed-class list > Redhouse > Vikisözlük > fallback
pair. The S5a held-out headwords are removed from every source, phrases
included (`merge_sources.py`). `verified` only says the source gives the
spelling and reading as its editors wrote them; it is not a check against
a text. Vikisözlük meanings are shown, never substituted (`safe_replace`
comes from the closed-class list, Ottoman2Turkish or Kâmûs only).

## Commands

```sh
PY=<venv>/bin/python
W=<scratch dir>

# 1. Vikisözlük: Ottoman sections → arabic, latin, gloss, origin
$PY tools/ota/parse_wiktionary.py --dump $W/trwiktionary-20261201-pages-articles.xml.bz2 \
    --out $W/entries_wiktionary.tsv

# 2. Redhouse: page images + per-page OCR JSON → entry rows
$PY tools/ota/parse_redhouse.py --pages $W/redhouse/pages --ocr-json $W/redhouse/ocr \
    --out $W/entries_redhouse.tsv

# 3. Merge and write the builder input. ota_lex_v1 was built without
#    Redhouse rows (DECISIONS 2026-12-25, Task 12). Two builds:
#    measurement pack (S5a held out; S5a is measured only against it)
$PY tools/ota/merge_sources.py --wiktionary $W/entries_wiktionary.tsv \
    --holdout-source wiktionary --holdout 1000 --holdout-seed 24 \
    --created 2026-12-25 --out $W/lex-eval
#    release pack (keeps the S5a headwords) with the language model of step 3b
$PY tools/ota/merge_sources.py --wiktionary $W/entries_wiktionary.tsv \
    --holdout 0 --created 2026-12-25 \
    --langid $W/langid/langid.bin --langid-sources $W/langid/sources.json \
    --out $W/lex-in
#    With Redhouse rows (spec 19.2 S5a):
#    --redhouse $W/entries_redhouse.tsv --holdout-source redhouse --holdout 2000

# 3b. Language model langid.bin (run before step 3's release merge). Training
#     text stays local: $W/langid/train/{ota,fa,ar,ur}/*.txt (Wikipedia fa/ar/ur
#     article text, Wikisource Category:Ottoman pages, the even pages of the
#     public-domain IA text layers, Vikisözlük Ottoman headwords; text shared
#     with the test sets or the acceptance set removed). sources.json is a
#     JSON list of catalog records (id, title, license, url, sha256,
#     attribution) naming that text; it goes into the pack's sources and
#     LICENSES/SOURCES.txt. The tool writes langid.bin.json (size, SHA-256,
#     langidScale) beside the model; merge_sources.py reads the scale there.
cargo run --release --manifest-path app/src/main/bindings/Cargo.toml \
    --no-default-features --features scan-eval,ota \
    --example ota_langid_build -- --train $W/langid/train --out $W/langid/langid.bin
#     Detection with the model on a labelled TSV (label, name, text):
#     ... --example ota_langid_build -- --measure SET.tsv --model $W/langid/langid.bin

# 4. Build the pack (deterministic zip; summary with size and SHA-256 on stdout).
#    Run from the repository root; Cargo.toml is in app/src/main/bindings.
cargo run --release --manifest-path app/src/main/bindings/Cargo.toml \
    --no-default-features --features scan-eval,ota \
    --example ota_lex_build -- --in $W/lex-in --out $W/release

# 5. Token coverage on Arabic-script text (exact key only, a lower bound)
$PY tools/ota/lex_coverage.py --lex $W/lex-in eval-data/ota/s3/*.gt.txt

# Tests (the key-folding vectors are shared with the Rust test
# ota::lexicon::tests::pack_key_matches_shared_tsv)
$PY -m pytest tools/ota
```

`suffixes.tsv` columns follow spec 19.5: `arabic`, `latin` (comma list),
`harmony` (`A2`, `I4`, `NONE`), `slot` (1 plural, 2 possessive, 3 case,
4 copula and `ki`, 5 question) and `after` (slots the suffix may follow;
empty: the stem only).

`closed_class.tsv` columns: `arabic`, `latin` (comma list), `modern`,
`safe_replace` (`1`: the modern form may replace the word), `origin`,
`ambiguous`. Keys of two letters or fewer never get `safe_replace`, whatever
the column says. A spelling with another plausible Ottoman reading (بن
ben/bin, بر bir/ber, سن sen/sinn, علی Ali/alâ, دها daha/dehâ) has one row
per reading, the usual reading first, each with `ambiguous` = `1`; every row
becomes its own record, so the reader shows the first reading as CHECK with
the others on offer unless the context decides the word.

Known limits of `parse_redhouse.py` (not used in `ota_lex_v1`; fix when the
Redhouse path is turned on): digraphs (`sh`, `kh`, `th`, `dh`) are replaced
also across a syllable boundary and in capitalised form (`Sh`) not at all;
words in `CIRCUMFLEX_WORDS` come back in lower case.
