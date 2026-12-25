# Ottoman lexicon build (`ota_lex_v1`)

Source rule: only public-domain or commercially usable data enters the pack
(spec 8.5). Every source is listed with URL and SHA-256 in `sources.json`.
Downloaded files, intermediate TSVs, `s5a.tsv` and the built pack stay out
of the repository (`eval-data/ota/` or a scratch directory).

| Source | Use | Pack |
|---|---|---|
| Redhouse 1890 (IA, public domain) | Arabic headword ↔ reading, English gloss | yes |
| Vikisözlük Osmanlı Türkçesi (CC BY-SA 4.0) | Arabic spelling ↔ reading, Turkish meaning | yes; pack becomes CC-BY-SA-4.0 with attribution |
| Ottoman2Turkish (HF, licence only in card metadata) | modern equivalents | no, until its definitions' source is known |
| LATOC (Zenodo, no text) | frequency | no text available |

Priority for one key: Redhouse > Vikisözlük > fallback pair. The S5a
held-out headwords are removed from every source (`merge_sources.py`).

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

# 3. Merge, hold out S5a, write the builder input. ota_lex_v1 was built
#    without Redhouse rows (DECISIONS 2026-12-25, Task 12):
$PY tools/ota/merge_sources.py --wiktionary $W/entries_wiktionary.tsv \
    --holdout-source wiktionary --holdout 1000 --holdout-seed 24 \
    --created 2026-12-25 --out $W/lex-in
#    With Redhouse rows (spec 19.2 S5a):
#    --redhouse $W/entries_redhouse.tsv --holdout-source redhouse --holdout 2000

# 4. Build the pack (deterministic zip; summary with size and SHA-256 on stdout)
cargo run --release --no-default-features --features scan-eval,ota \
    --example ota_lex_build -- --in $W/lex-in --out $W/release

# Tests
$PY -m pytest tools/ota
```

`suffixes.tsv` columns follow spec 19.5: `arabic`, `latin` (comma list),
`harmony` (`A2`, `I4`, `NONE`), `slot` (1 plural, 2 possessive, 3 case,
4 copula and `ki`, 5 question) and `after` (slots the suffix may follow;
empty: the stem only).
