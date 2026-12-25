#!/usr/bin/env python3
"""Training set for the Ottoman line recognizer (PaddleOCR `rec` format).

Usage:
  make_rec_dataset.py --synthetic N [--texts FILE ...] [--font FILE ...]
                      [--akis-train DIR] [--kraken-pseudo DIR] [--source DIR ...]
                      --out DIR --manifest data_manifest.json
                      [--seed S] [--keys FILE] [--s3-manifest FILE]
                      [--exclude-text FILE ...] [--forbid-images DIR ...]
                      [--val-share 0.02]

`--s3-manifest` defaults to eval-data/ota/s3/manifest.json and
`--exclude-text` to tools/eval/ota/texts_pd_ota.txt (the S1 texts); a run
cannot leave them out. Every S3 ground-truth file named in the manifest must
exist locally with the manifest's SHA-256, otherwise the build stops. An
`--out` folder that is not empty must hold an earlier data_manifest.json.

Inputs. Every folder source (`--akis-train`, `--kraken-pseudo`, `--source`)
holds `source.json` ({id, license, split, url, sha256?, note?}) and
`NNNN.png` / `NNNN.gt.txt` pairs whose text is the logical Arabic-script
line. `--synthetic N` draws N line images from `--texts` files (header lines
`## id | title | url | licence`, then one text line per line) with the
`--font` files, shaped by HarfBuzz (tools/eval/ota/ota_hb.py) and degraded
like the S1 set (tools/eval/ota/make_synth.py).

What never enters (checked, not assumed):
- a source whose licence is not CC0, Apache-2.0, CC-BY or public domain
  (NC, ND, SA and unknown are refused; synthetic images carry the licence of
  their text);
- a source named s1/s2/s3/s4 or marked split "test", and the Akis test
  parquet by its SHA-256;
- an image whose SHA-256 is an S3 page (`--s3-manifest`) or lies in a
  `--forbid-images` folder (e.g. the S2 Akis rows);
- a line that repeats S3 ground truth or an `--exclude-text` line (S1 texts):
  whole line, or four consecutive words in common, compared after harakat,
  tatweel and joiners are removed and digits and the kef and ye variants are
  unified (the `ota::normalize::key_form` rule).

Labels. The character set is `--keys` (upstream `arabic_PP-OCRv5_keys.txt`,
no new class); ZWNJ/ZWJ are removed, a line with any other character outside
the keys is dropped, `ي`/`ى` become `ی` and `ك` becomes `ک` (one class per
glyph, as `ota::normalize::key_form` folds them), and a line longer than 25 characters (PaddleOCR
`max_text_length`) is dropped. Labels are written in visual order, the order
the recognizer reads the strip from left to right (the base model emits
this order and the runtime turns it back, translator-ocr
`reverse_visual_to_logical` plus the app's digit-run restore): Arabic
letters reversed, Latin and digit runs kept left to right. The training
dictionary is written as `dict.txt`, a byte copy of the keys without
"arabic" in its name, because PaddleOCR reverses decoded text again when
the dictionary path contains "arabic".

Output: images/…, train_list.txt, val_list.txt (`path<TAB>label`),
keys.txt (upstream bytes), dict.txt, and the data manifest (sources,
licences, counts, dropped counts, seed, SHA-256 of the lists). The same
arguments give byte-identical lists and images on the same Pillow build.
"""

import argparse
import hashlib
import io
import json
import random
import re
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
EVAL_OTA = REPO / "tools" / "eval" / "ota"
DEFAULT_KEYS = HERE / "arabic_PP-OCRv5_keys.txt"
DEFAULT_S1_TEXTS = EVAL_OTA / "texts_pd_ota.txt"
DEFAULT_S3_MANIFEST = REPO / "eval-data" / "ota" / "s3" / "manifest.json"
MANIFEST_NAME = "data_manifest.json"

MAX_LABEL = 25
SHINGLE = 4
# SHA-256 of data/test-00000-of-00001.parquet, OttomanNLP/Akis-Ottoman-Dataset@bb9fd3d2
# (tools/ota/sources.json, id akis-test).
AKIS_TEST_SHA256 = "1a903bdf03bb0223139566594adb76c5c3106ca10f2978b3cf3728fb6fffd5b6"
ALLOWED_LICENCES = {
    "cc0-1.0": "CC0-1.0",
    "cc0": "CC0-1.0",
    "apache-2.0": "Apache-2.0",
    "cc-by-4.0": "CC-BY-4.0",
    "cc-by-3.0": "CC-BY-3.0",
    "public-domain": "public-domain",
}
EVAL_SET_IDS = {"s1", "s2", "s3", "s4", "s5a", "s5b", "s6"}
INVISIBLE = {"\u200c", "\u200d", "\u200e", "\u200f", "\ufeff"}
# Kef and ye variants share one class, as in ota::normalize::key_form.
LETTER_FOLD = str.maketrans({"\u0643": "\u06a9", "\u064a": "\u06cc", "\u0649": "\u06cc"})
# Comparison form of evaluation text (ota::normalize::key_form): harakat,
# superscript alef, tatweel, joiners and direction marks removed, extended
# Arabic-Indic digits mapped to Arabic-Indic digits.
MATCH_FORM = {c: None for c in list(range(0x064B, 0x0660)) + [0x0670, 0x0640]}
MATCH_FORM.update({ord(ch): None for ch in INVISIBLE})
MATCH_FORM.update({0x06F0 + d: 0x0660 + d for d in range(10)})
SYNTH_NOTE = (
    "sentetik satırlar iyimserdir: temiz dijital yazı tipleri, HarfBuzz şekillendirmesi, "
    "basit kâğıt ve mürekkep bozulması; gerçek baskı ve tarama hataları yok"
)


class DatasetError(RuntimeError):
    pass


# ---------------------------------------------------------------- labels


def _kind(ch):
    if ch.isascii() and ch.isalnum():
        return "ltr"
    if "\u0660" <= ch <= "\u0669" or "\u06f0" <= ch <= "\u06f9":
        return "digit"
    return None


JOINERS = " :*./%+-"


def to_visual(logical):
    """Left-to-right strip order of a logical line, as the recognizer reads it.

    Units are single characters and left-to-right runs: ASCII letters and
    digits, or Arabic-Indic/Persian digits, joined by : * . / % + - or a space
    only between two characters of the same run. The unit order is reversed
    and each run keeps its inner order, so a space next to a number stays
    between the number and the Arabic word as on the strip. The mapping is
    its own inverse.
    """
    units, i, n = [], 0, len(logical)
    while i < n:
        kind = _kind(logical[i])
        if kind is None:
            units.append(logical[i])
            i += 1
            continue
        j = i + 1
        while j < n:
            if _kind(logical[j]) == kind:
                j += 1
                continue
            k = j
            while k < n and logical[k] in JOINERS:
                k += 1
            if k > j and k < n and _kind(logical[k]) == kind:
                j = k
                continue
            break
        units.append(logical[i:j])
        i = j
    return "".join(reversed(units))


def load_keys(path):
    data = Path(path).read_bytes()
    keys = {k for k in data.decode("utf-8").split("\n") if k}
    return data, keys


def clean_label(text, keys):
    """(label or None, reason) for one logical line."""
    text = "".join(ch for ch in text.strip() if ch not in INVISIBLE).translate(LETTER_FOLD)
    text = re.sub(r"\s+", " ", text).strip()
    if not text:
        return None, "empty"
    if any(ch != " " and ch not in keys for ch in text):
        return None, "charset"
    if len(text) > MAX_LABEL:
        return None, "tooLong"
    return text, None


# ---------------------------------------------------------------- exclusions


def _words(text):
    return re.sub(r"\s+", " ", "".join(ch for ch in text if ch not in INVISIBLE)).strip().split(" ")


def _match_words(text):
    """Words of `text` in comparison form: harakat, tatweel and joiners
    removed, digits and the kef and ye variants unified."""
    return [w for w in _words(text.translate(MATCH_FORM).translate(LETTER_FOLD)) if w]


class Excluded:
    """Lines and four-word shingles of evaluation text."""

    def __init__(self):
        self.lines = {}
        self.shingles = {}

    def add(self, text, tag):
        words = _match_words(text)
        if not words:
            return
        self.lines.setdefault(" ".join(words), tag)
        for i in range(len(words) - SHINGLE + 1):
            self.shingles.setdefault(tuple(words[i : i + SHINGLE]), tag)

    def hit(self, text):
        words = _match_words(text)
        joined = " ".join(words)
        if joined in self.lines:
            return self.lines[joined]
        if len(joined) >= 12:
            for line, tag in self.lines.items():
                if joined in line:
                    return tag
        for i in range(len(words) - SHINGLE + 1):
            tag = self.shingles.get(tuple(words[i : i + SHINGLE]))
            if tag:
                return tag
        return None


def _sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def load_s3(manifest_path, excluded):
    """(image digests, ground-truth line count) of the S3 set; ground-truth
    lines go into `excluded`. A ground-truth file that is missing or differs
    from the manifest's SHA-256 stops the build: without its text the
    exclusion would silently pass S3 lines into training."""
    manifest_path = Path(manifest_path)
    if not manifest_path.is_file():
        raise DatasetError(f"{manifest_path}: S3 manifest not found")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    hashes = {item["imageSha256"] for item in manifest.get("items", []) if item.get("imageSha256")}
    hashes |= {gt["imageSha256"] for gt in manifest.get("groundTruth", []) if gt.get("imageSha256")}
    lines = 0
    for gt in manifest.get("groundTruth", []):
        path = manifest_path.parent / gt["file"]
        if not path.is_file():
            raise DatasetError(f"{path}: S3 ground truth missing; the S3 text exclusion needs every file")
        data = path.read_bytes()
        expected = gt.get("sha256")
        if expected and hashlib.sha256(data).hexdigest() != expected:
            raise DatasetError(f"{path}: SHA-256 differs from the S3 manifest")
        for line in data.decode("utf-8").splitlines():
            if line.strip():
                excluded.add(line, "s3Text")
                lines += 1
    return hashes, lines


def load_exclude_text(path, excluded):
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        if raw.strip() and not raw.startswith("## "):
            excluded.add(raw, "s1Text")


# ---------------------------------------------------------------- sources


def check_licence(value, where):
    key = (value or "").strip().lower().replace(" ", "-")
    if "nc" in key.split("-") or key not in ALLOWED_LICENCES:
        raise DatasetError(f"{where}: licence {value!r} is not CC0, Apache-2.0, CC-BY or public domain")
    return ALLOWED_LICENCES[key]


def read_source(folder, role):
    folder = Path(folder)
    meta = json.loads((folder / "source.json").read_text(encoding="utf-8"))
    sid = str(meta.get("id", folder.name))
    if sid.lower() in EVAL_SET_IDS:
        raise DatasetError(f"{folder}: {sid} is an evaluation set and never enters training")
    if str(meta.get("split", "train")).lower() == "test":
        raise DatasetError(f"{folder}: a test split never enters training")
    if meta.get("sha256") == AKIS_TEST_SHA256:
        raise DatasetError(f"{folder}: the Akis test parquet never enters training")
    licence = check_licence(meta.get("license"), str(folder))
    items = []
    for gt in sorted(folder.glob("*.gt.txt")):
        stem = gt.name[: -len(".gt.txt")]
        image = next((folder / f"{stem}{ext}" for ext in (".png", ".jpg") if (folder / f"{stem}{ext}").exists()), None)
        if image is None:
            continue
        items.append((image, gt.read_text(encoding="utf-8").strip("\n")))
    return {"id": sid, "role": role, "license": licence, "url": meta.get("url"), "note": meta.get("note")}, items


# ---------------------------------------------------------------- synthetic


def load_text_groups(path):
    groups, current = [], None
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if line.startswith("## "):
            parts = [p.strip() for p in line[3:].split(" | ")]
            if len(parts) < 4:
                raise DatasetError(f"{path}: header needs id | title | url | licence: {line}")
            current = {"id": parts[0], "title": parts[1], "url": parts[2], "license": parts[3], "lines": []}
            groups.append(current)
        elif line and current is not None:
            current["lines"].append(line)
    return groups


def text_chunks(groups, keys, excluded, dropped):
    """(group id, chunk) for every run of consecutive words that fits the label limit."""
    chunks = []
    for group in groups:
        for line in group["lines"]:
            words = [w for w in _words(line) if w]
            i = 0
            while i < len(words):
                j, text = i, ""
                while j < len(words) and len((text + " " + words[j]).strip()) <= MAX_LABEL:
                    text = (text + " " + words[j]).strip()
                    j += 1
                if j == i:
                    i += 1
                    continue
                label, reason = clean_label(text, keys)
                if label is None:
                    dropped[reason] = dropped.get(reason, 0) + 1
                else:
                    tag = excluded.hit(label)
                    if tag:
                        dropped[tag] = dropped.get(tag, 0) + 1
                    else:
                        chunks.append((group["id"], label))
                i = j
    return chunks


def subset_font(font, keys, cache):
    """A copy of `font` cut to the glyphs the key characters reach through its
    layout rules, so its glyph count fits ota_hb's private-use mapping (Amiri
    has 6 710 glyphs, the mapping takes 6 400). The copy is a build input only."""
    from fontTools import subset
    from fontTools.ttLib import TTFont

    font = Path(font)
    tt = TTFont(str(font), recalcTimestamp=False)
    if len(tt.getGlyphOrder()) <= 6000:
        return font
    options = subset.Options()
    options.layout_features = ["*"]
    options.name_IDs = ["*"]
    options.notdef_outline = True
    options.recalc_timestamp = False
    sub = subset.Subsetter(options)
    sub.populate(unicodes=[ord(k) for k in keys if len(k) == 1] + [0x20, 0x200C, 0x200D])
    sub.subset(tt)
    cache.mkdir(parents=True, exist_ok=True)
    out = cache / f"{font.stem}-subset.ttf"
    tt.save(str(out))
    return out


def render_synthetic(count, texts, fonts, keys, excluded, seed, out_dir):
    """`count` degraded line images; returns (rows, report)."""
    if count <= 0:
        return [], None
    if not texts or not fonts:
        raise DatasetError("--synthetic needs --texts and --font")
    if str(EVAL_OTA) not in sys.path:
        sys.path.insert(0, str(EVAL_OTA))
    import make_synth
    import ota_hb

    groups = []
    for path in texts:
        for group in load_text_groups(path):
            group["license"] = check_licence(group["license"], f"{path} ({group['id']})")
            groups.append(group)
    dropped = {}
    chunks = text_chunks(groups, keys, excluded, dropped)
    if not chunks:
        raise DatasetError("no text chunk left for synthetic lines")
    letters = sorted({ch for _, c in chunks for ch in c if ch != " "})
    cache = out_dir / ".fonts"
    prepared, origin = [], {}
    usable = [c for _, c in chunks]
    for font in sorted(Path(f) for f in fonts):
        pf = ota_hb.prepare(subset_font(font, keys, cache), [], usable, cache)
        origin[pf.source.name] = (font.name, _sha(font))
        prepared.append(pf)
    rng = random.Random(f"synthetic:{seed}")
    image_dir = out_dir / "images" / "synthetic"
    image_dir.mkdir(parents=True, exist_ok=True)
    rows, per_font = [], {}
    sizes = {}
    for n in range(count):
        gid, text = chunks[rng.randrange(len(chunks))]
        pf = prepared[rng.randrange(len(prepared))]
        size = rng.randint(26, 44)
        key = (pf.source, size)
        if key not in sizes:
            sizes[key] = ota_hb.ShapedFont(pf, size)
        mask = make_synth.line_mask(sizes[key], text, rng.randint(4, 12))
        image, _ = make_synth.degrade(rng, mask, 1.5)
        quality = rng.randint(70, 92)
        buf = io.BytesIO()
        image.convert("L").save(buf, "JPEG", quality=quality)
        name = f"images/synthetic/{n:06d}.jpg"
        (out_dir / name).write_bytes(buf.getvalue())
        rows.append((name, to_visual(text), "synthetic"))
        per_font[pf.source.name] = per_font.get(pf.source.name, 0) + 1
    shutil.rmtree(cache, ignore_errors=True)
    report = {
        "count": count,
        "note": SYNTH_NOTE,
        "chunks": len(chunks),
        "dropped": dropped,
        "texts": [
            {"id": g["id"], "title": g["title"], "url": g["url"], "license": g["license"], "lines": len(g["lines"])}
            for g in groups
        ],
        "fonts": [
            {"file": origin[p.source.name][0], "sha256": origin[p.source.name][1], "lines": per_font.get(p.source.name, 0)}
            for p in prepared
        ],
        "letters": "".join(letters),
    }
    return rows, report


# ---------------------------------------------------------------- build


def build(args):
    out = Path(args.out)
    if out.exists():
        if not out.is_dir():
            raise DatasetError(f"{out}: --out is not a folder")
        if any(out.iterdir()) and not (out / MANIFEST_NAME).is_file():
            raise DatasetError(f"{out}: not empty and holds no {MANIFEST_NAME}; refusing to replace it")
    keys_bytes, keys = load_keys(args.keys)

    excluded = Excluded()
    s3_hashes, s3_lines = load_s3(args.s3_manifest, excluded)
    exclude_texts = args.exclude_text or [str(DEFAULT_S1_TEXTS)]
    for path in exclude_texts:
        if not Path(path).is_file():
            raise DatasetError(f"{path}: exclusion text not found")
        load_exclude_text(path, excluded)
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    forbidden_images = set()
    for folder in args.forbid_images or []:
        for path in sorted(Path(folder).rglob("*")):
            if path.suffix.lower() in (".png", ".jpg", ".jpeg"):
                forbidden_images.add(_sha(path))

    folders = []
    if args.akis_train:
        folders.append((args.akis_train, "akis-train"))
    if args.kraken_pseudo:
        folders.append((args.kraken_pseudo, "kraken-pseudo"))
    folders += [(s, "source") for s in args.source or []]

    rows, source_reports = [], []
    for folder, role in folders:
        meta, items = read_source(folder, role)
        dropped = {}
        kept = 0
        target = out / "images" / meta["id"]
        for image, text in items:
            digest = _sha(image)
            if digest in s3_hashes:
                dropped["s3Image"] = dropped.get("s3Image", 0) + 1
                continue
            if digest in forbidden_images:
                dropped["forbiddenImage"] = dropped.get("forbiddenImage", 0) + 1
                continue
            label, reason = clean_label(text, keys)
            if label is None:
                dropped[reason] = dropped.get(reason, 0) + 1
                continue
            tag = excluded.hit(label)
            if tag:
                dropped[tag] = dropped.get(tag, 0) + 1
                continue
            target.mkdir(parents=True, exist_ok=True)
            name = f"images/{meta['id']}/{image.name}"
            shutil.copyfile(image, out / name)
            rows.append((name, to_visual(label), meta["id"]))
            kept += 1
        meta.update({"items": len(items), "kept": kept, "dropped": dropped})
        source_reports.append(meta)

    synth_rows, synth_report = render_synthetic(
        args.synthetic, args.texts or [], args.font or [], keys, excluded, args.seed, out
    )
    rows += synth_rows

    train, val = [], []
    for name, label, sid in rows:
        h = hashlib.sha256(f"{args.seed}:{name}".encode()).digest()
        (val if int.from_bytes(h[:4], "big") / 2**32 < args.val_share else train).append(f"{name}\t{label}")
    order = random.Random(f"order:{args.seed}")
    order.shuffle(train)
    lists = {"train_list.txt": train, "val_list.txt": val}
    for name, lines in lists.items():
        (out / name).write_text("".join(line + "\n" for line in lines), encoding="utf-8")
    (out / "keys.txt").write_bytes(keys_bytes)
    (out / "dict.txt").write_bytes(keys_bytes)

    lists_sha = hashlib.sha256(b"".join((out / n).read_bytes() for n in lists)).hexdigest()
    report = {
        "label": "training-data",
        "seed": args.seed,
        "labelOrder": "visual: strip order left to right; Latin and digit runs keep their order",
        "maxLabel": MAX_LABEL,
        "keys": Path(args.keys).name,
        "keysSha256": hashlib.sha256(keys_bytes).hexdigest(),
        "counts": {"train": len(train), "val": len(val), "synthetic": len(synth_rows)},
        "sources": source_reports,
        "synthetic": synth_report,
        "excluded": {
            "s3Manifest": str(args.s3_manifest),
            "s3Images": len(s3_hashes),
            "s3Lines": s3_lines,
            "excludeText": [Path(p).name for p in exclude_texts],
            "forbiddenImages": len(forbidden_images),
            "rule": f"whole line or {SHINGLE} consecutive words shared with evaluation text",
        },
        "listsSha256": lists_sha,
    }
    Path(args.manifest).parent.mkdir(parents=True, exist_ok=True)
    Path(args.manifest).write_text(json.dumps(report, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return report


def parse_args(argv):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--synthetic", type=int, default=0)
    p.add_argument("--texts", action="append")
    p.add_argument("--font", action="append")
    p.add_argument("--akis-train")
    p.add_argument("--kraken-pseudo")
    p.add_argument("--source", action="append")
    p.add_argument("--out", required=True)
    p.add_argument("--manifest", required=True)
    p.add_argument("--seed", type=int, default=2025)
    p.add_argument("--keys", default=str(DEFAULT_KEYS))
    p.add_argument("--s3-manifest", default=str(DEFAULT_S3_MANIFEST))
    p.add_argument("--exclude-text", action="append")
    p.add_argument("--forbid-images", action="append")
    p.add_argument("--val-share", type=float, default=0.02)
    return p.parse_args(argv)


def main(argv=None):
    args = parse_args(argv)
    try:
        report = build(args)
    except DatasetError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    print(json.dumps(report["counts"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
