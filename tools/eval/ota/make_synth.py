#!/usr/bin/env python3
"""Synthetic Ottoman line and page images with Arabic-script ground truth.

Usage:
  make_synth.py --count N --seed S --kind printed|rika --out eval-data/ota/<name>
                [--pages P] [--font FILE ...] [--font-dir DIR]

Text comes from texts_pd_ota.txt (public-domain printed texts, one source URL
per line group). Fonts come from fonts.json (OFL, pinned URL and SHA-256),
downloaded once into --font-dir; --font replaces that list with local files.
Printed fonts draw presentation forms from ota_shaping.py; a printed font is
refused when it lacks any of ڭ ۋ پ چ ژ گ or a presentation form the shaper
emits. Rika fonts build letters through contextual GSUB/GPOS rules, so they
are shaped with HarfBuzz (ota_hb.py); a Rika font is refused when it lacks a
character of the texts or one of those six letters that the texts contain
(no OFL Ruqaa font has ڭ or ۋ). The run stops when no font of the kind is
left.

Line images take their texts from every text group in turn (each group
shuffled with the seed), so no single document fills the set; page images
take consecutive lines from a seeded start.

Output: line_NNNN.png + line_NNNN.gt.txt (one text line each), page_NNNN.jpg +
page_NNNN.gt.txt (lines joined by newlines, top to bottom) and manifest.json
(label "synthetic", seed, fonts, text sources, per-item degradations).
Degradations: paper texture, ink bleed, blur, skew (lines ±3°, pages ±1° so
rows stay separable for line grouping), JPEG quality 70-90. The same
arguments give byte-identical output on the same Pillow build.

Synthetic recognition scores are optimistic. Printed sets are drawn from
presentation forms without OpenType ligatures or mark positioning. Rika sets
are fully shaped by HarfBuzz but come from one clean digital font with no
handwriting variation. The manifest lists what the set does not measure
("notMeasured").
"""

import argparse
import hashlib
import io
import json
import random
import sys
import unicodedata
import urllib.request
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

import ota_hb
import ota_shaping

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
TEXTS = HERE / "texts_pd_ota.txt"
FONTS_JSON = HERE / "fonts.json"
DEFAULT_FONT_DIR = REPO / "eval-data" / "ota" / "fonts"
NOTE = (
    "sentetik CER iyimserdir; sunum biçimi şekillendirmesi, OpenType bağları "
    "ve hareke konumlandırması yok"
)
RIKA_NOTE = (
    "sentetik CER iyimserdir; HarfBuzz ile tam şekillendirilir ama tek bir temiz "
    "dijital yazı tipidir, el yazısı çeşitliliği yok"
)
USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
PAGE_WIDTH = 1240
PAGE_MARGIN = 80


class SynthError(RuntimeError):
    pass


def load_text_groups(path):
    """Line groups of the texts file: id, title, url, label and lines."""
    groups = []
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if line.startswith("## "):
            parts = [p.strip() for p in line[3:].split(" | ")]
            if len(parts) != 4:
                raise SynthError(f"{Path(path).name}: group header needs 4 fields: {line[:60]}")
            groups.append({"id": parts[0], "title": parts[1], "url": parts[2], "label": parts[3], "lines": []})
        elif not line or line.startswith("#"):
            continue
        elif not groups:
            raise SynthError(f"{Path(path).name}: text line before the first group header")
        else:
            groups[-1]["lines"].append(line)
    return groups


def note(kind):
    """The manifest note for a set of `kind`; both start with the honesty label."""
    return RIKA_NOTE if kind == "rika" else NOTE


def not_measured(lines, kind="printed"):
    """What a set of `kind` drawn from `lines` cannot measure, in plain Turkish."""
    text = "".join(lines)
    marks = sum(1 for ch in text if 0x064B <= ord(ch) <= 0x065F or ch == "\u0670")
    absent = [ch for ch in ota_shaping.OTTOMAN_LETTERS if ch not in text]
    digits = sum(1 for ch in text if unicodedata.bidirectional(ch) in ("EN", "AN"))
    out = [f"harekeler: metinlerde {len(text)} karakterde {marks} hareke var ve ölçüm anahtarı harekeleri siler"]
    if kind == "rika":
        out.append("el yazısı: tek temiz dijital Rika yazı tipi; kalem, el ve mürekkep çeşitliliği yok")
    else:
        out.append("Nesih bağları: yalnız lam-elif bağı çizilir; üst üste binen harf bağları yok")
    if absent:
        out.append(f"{' '.join(absent)}: metinlerde hiç geçmez; bu harflerin tanınması ölçülmez")
    if digits == 0:
        out.append("rakamlar: metinlerde rakam yok; rakam sırası ölçülmez")
    else:
        ascii_digits = any("0" <= ch <= "9" for ch in text)
        persian_digits = any("\u06F0" <= ch <= "\u06F9" for ch in text)
        if not ascii_digits or not persian_digits:
            out.append("ASCII ve Farsça rakam: metinlerde en az biri yok; RTL içinde Latin rakam sırası ve Farsça rakam biçimi ölçülmez")
    if kind == "rika":
        out.append("çok sütunlu sayfa, kenar notu ve mühür yok")
    else:
        out.append("çok sütunlu sayfa, kenar notu, mühür ve el yazısı yok")
    return out


def load_texts(path):
    return [(g["id"], line) for g in load_text_groups(path) for line in g["lines"]]


def fetch_font(entry, font_dir):
    """The verified local copy of a fonts.json entry, downloaded when absent."""
    target = Path(font_dir) / entry["file"]
    if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == entry["sha256"]:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    request = urllib.request.Request(entry["url"], headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=120) as response:
        data = response.read()
    digest = hashlib.sha256(data).hexdigest()
    if len(data) != entry["sizeBytes"] or digest != entry["sha256"]:
        raise SynthError(f"{entry['file']}: size {len(data)} sha256 {digest} does not match fonts.json")
    target.write_bytes(data)
    return target


def required_letters(kind, lines):
    """Ottoman letters a font of `kind` must have: all six for printed fonts,
    for Rika fonts only those that occur in `lines`."""
    return ota_shaping.OTTOMAN_LETTERS if kind == "printed" else ota_shaping.ottoman_letters_in(lines)


def select_fonts(kind, font_files, font_dir, lines):
    """Accepted (key, PreparedFont) pairs and rejected (key, reason) pairs."""
    if font_files:
        candidates = [(Path(f).stem, Path(f)) for f in font_files]
    else:
        entries = [e for e in json.loads(FONTS_JSON.read_text(encoding="utf-8"))["fonts"] if e["kind"] == kind]
        candidates = [(e["key"], fetch_font(e, font_dir)) for e in entries]
    letters = required_letters(kind, lines)
    needed = ota_shaping.required_codepoints(lines, letters)
    accepted, rejected = [], []
    cache = Path(font_dir) / "prepared"
    for key, path in candidates:
        try:
            if kind == "rika":
                accepted.append((key, ota_hb.prepare(path, letters, lines, cache)))
            else:
                accepted.append((key, ota_shaping.prepare_font(path, needed, cache, letters)))
        except ota_shaping.FontRejected as err:
            rejected.append((key, str(err)))
    return accepted, rejected


def load_font(prepared, size):
    if prepared.engine == "harfbuzz":
        return ota_hb.ShapedFont(prepared, size)
    # Basic layout draws the pre-shaped visual string as given; a shaping
    # engine would reorder it a second time.
    return ImageFont.truetype(str(prepared.path), size, layout_engine=ImageFont.Layout.BASIC)


def drawn(font, text):
    """What `font` takes for a logical line: the line itself for a HarfBuzz
    font, the presentation-form visual string otherwise."""
    return text if isinstance(font, ota_hb.ShapedFont) else ota_shaping.shape_visual(text)


def draw_text(draw, xy, text, font):
    if isinstance(font, ota_hb.ShapedFont):
        font.draw(draw, xy, text, 255)
    else:
        draw.text(xy, text, font=font, fill=255)


def _paper(rng, size):
    width, height = size
    tone = rng.randint(222, 248)
    amp = rng.uniform(6.0, 16.0)
    noise = Image.frombytes("L", size, rng.randbytes(width * height)).filter(ImageFilter.GaussianBlur(1.5))
    gray = noise.point([max(0, min(255, round(tone + (v - 128) * amp / 32))) for v in range(256)])
    warm = rng.randint(4, 14)
    rgb = Image.merge(
        "RGB",
        (gray, gray.point([max(0, v - warm // 3) for v in range(256)]), gray.point([max(0, v - warm) for v in range(256)])),
    )
    return rgb, (tone, max(0, tone - warm // 3), max(0, tone - warm))


def degrade(rng, mask, max_angle):
    """Paper, ink bleed, skew and blur applied to a text mask; returns the image and its parameters."""
    bleed = rng.random() < 0.5
    if bleed:
        mask = mask.filter(ImageFilter.MaxFilter(3))
    ink = rng.randint(12, 70)
    paper, fill = _paper(rng, mask.size)
    image = Image.composite(Image.new("RGB", mask.size, (ink, ink, ink + 4)), paper, mask)
    angle = round(rng.uniform(-max_angle, max_angle), 3)
    image = image.rotate(angle, resample=Image.Resampling.BICUBIC, expand=True, fillcolor=fill)
    blur = round(rng.uniform(0.0, 1.1), 3)
    if blur >= 0.15:
        image = image.filter(ImageFilter.GaussianBlur(blur))
    quality = rng.randint(70, 90)
    return image, {"bleed": bleed, "ink": ink, "angle": angle, "blur": blur, "jpegQuality": quality}


def line_mask(font, visual, pad):
    left, top, right, bottom = font.getbbox(visual)
    mask = Image.new("L", (right - left + 2 * pad, bottom - top + 2 * pad), 0)
    draw_text(ImageDraw.Draw(mask), (pad - left, pad - top), visual, font)
    return mask


def page_mask(font, visuals, size):
    line_height = round(size * 1.8)
    height = 2 * PAGE_MARGIN + line_height * len(visuals)
    mask = Image.new("L", (PAGE_WIDTH, height), 0)
    draw = ImageDraw.Draw(mask)
    for row, visual in enumerate(visuals):
        left, top, right, _ = font.getbbox(visual)
        x = PAGE_WIDTH - PAGE_MARGIN - (right - left) - left
        draw_text(draw, (x, PAGE_MARGIN + row * line_height - top), visual, font)
    return mask


def page_rows(lines, start, size, font):
    """Consecutive text lines from `start` that fit the page width."""
    rows, i = [], start
    want = 8 + (start % 7)
    while len(rows) < want and i < start + len(lines):
        text = lines[i % len(lines)][1]
        visual = drawn(font, text)
        left, _, right, _ = font.getbbox(visual)
        if right - left <= PAGE_WIDTH - 2 * PAGE_MARGIN:
            rows.append((lines[i % len(lines)], visual))
        i += 1
    if not rows:
        raise SynthError(f"no text line fits the page width at size {size}")
    return rows


def stratified_lines(groups, count, rng):
    """`count` (group id, line) pairs taken from each group in turn.

    Group order and the lines inside each group are shuffled with `rng`; a
    group whose lines run out starts again from its first shuffled line.
    """
    pools = []
    for g in groups:
        lines = list(g["lines"])
        rng.shuffle(lines)
        pools.append((g["id"], lines))
    rng.shuffle(pools)
    return [
        (pools[i % len(pools)][0], pools[i % len(pools)][1][(i // len(pools)) % len(pools[i % len(pools)][1])])
        for i in range(count)
    ]


def count_by_group(groups, pairs):
    counts = {g["id"]: 0 for g in groups}
    for group, _ in pairs:
        counts[group] += 1
    return counts


def _clear(out):
    for pattern in ("line_*", "page_*", "manifest.json"):
        for stale in out.glob(pattern):
            stale.unlink()


def generate(args):
    groups = load_text_groups(TEXTS)
    lines = load_texts(TEXTS)
    accepted, rejected = select_fonts(args.kind, args.font, args.font_dir, [t for _, t in lines])
    for key, reason in rejected:
        print(f"font rejected: {key}: {reason}", file=sys.stderr)
    if not accepted:
        raise SynthError(f"no usable font for kind {args.kind}")
    rng = random.Random(args.seed)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    _clear(out)
    items, used, page_lines = [], set(), []
    chosen = stratified_lines(groups, args.count, rng)
    for i, (group, text) in enumerate(chosen):
        key, prepared = accepted[rng.randrange(len(accepted))]
        size = rng.randint(30, 44)
        pad = rng.randint(10, 24)
        font = load_font(prepared, size)
        mask = line_mask(font, drawn(font, text), pad)
        image, params = degrade(rng, mask, 3.0)
        buffer = io.BytesIO()
        image.save(buffer, "JPEG", quality=params["jpegQuality"])
        name = f"line_{i + 1:04d}"
        Image.open(io.BytesIO(buffer.getvalue())).convert("RGB").save(out / f"{name}.png")
        (out / f"{name}.gt.txt").write_text(text, encoding="utf-8")
        used.add(text)
        items.append({"file": f"{name}.png", "font": key, "size": size, "pad": pad, "group": group, **params})
    for p in range(args.pages):
        key, prepared = accepted[rng.randrange(len(accepted))]
        size = rng.randint(28, 36)
        font = load_font(prepared, size)
        rows = page_rows(lines, rng.randrange(len(lines)), size, font)
        mask = page_mask(font, [v for _, v in rows], size)
        image, params = degrade(rng, mask, 1.0)
        name = f"page_{p + 1:04d}"
        image.save(out / f"{name}.jpg", "JPEG", quality=params["jpegQuality"])
        (out / f"{name}.gt.txt").write_text("\n".join(t for (_, t), _ in rows), encoding="utf-8")
        used.update(t for (_, t), _ in rows)
        page_lines.extend(pair for pair, _ in rows)
        items.append(
            {"file": f"{name}.jpg", "font": key, "size": size, "lines": len(rows), "group": rows[0][0][0], **params}
        )
    manifest = {
        "label": "synthetic",
        "kind": args.kind,
        "seed": args.seed,
        "count": args.count,
        "pages": args.pages,
        "columns": 1,
        "note": note(args.kind),
        "notMeasured": not_measured([t for _, t in lines], args.kind),
        "generator": "tools/eval/ota/make_synth.py",
        "shaping": (
            "HarfBuzz (uharfbuzz) per bidi run, glyphs drawn by index; tools/eval/ota/ota_hb.py"
            if args.kind == "rika"
            else "presentation forms from tools/eval/ota/ota_shaping.py; Pillow basic layout"
        ),
        "requiredFontLetters": required_letters(args.kind, [t for _, t in lines]),
        "fonts": [
            {"key": key, "file": pf.source.name, "sha256": pf.sha256, "shaping": pf.engine, "formsAddedFromGsub": pf.patched}
            for key, pf in accepted
        ],
        "rejectedFonts": [{"key": key, "reason": reason} for key, reason in rejected],
        "texts": {
            "file": "tools/eval/ota/texts_pd_ota.txt",
            "sha256": hashlib.sha256(TEXTS.read_bytes()).hexdigest(),
            "distinctLines": len({t for _, t in lines}),
            "distinctLinesUsed": len(used),
            "lineImagesPerGroup": count_by_group(groups, chosen),
            "pageLinesPerGroup": count_by_group(groups, page_lines),
            "ottomanLettersInTexts": ota_shaping.ottoman_letters_in([t for _, t in lines]),
            "groups": [{"id": g["id"], "url": g["url"], "label": g["label"]} for g in groups],
        },
        "items": items,
    }
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifest


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--count", type=int, required=True)
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--kind", choices=("printed", "rika"), required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--pages", type=int, default=None, help="page images (default count // 10, at least 1)")
    parser.add_argument("--font", action="append", help="local font file instead of fonts.json (repeatable)")
    parser.add_argument("--font-dir", default=str(DEFAULT_FONT_DIR))
    args = parser.parse_args(argv)
    if not 1 <= args.count <= 9999:
        parser.error("--count must be 1..9999")
    if args.pages is None:
        args.pages = max(1, args.count // 10)
    return args


def main(argv=None):
    args = parse_args(argv)
    try:
        manifest = generate(args)
    except (SynthError, ota_shaping.ShapingError, OSError) as err:
        print(f"make_synth: {err}", file=sys.stderr)
        return 2
    print(
        f"{args.count} lines, {args.pages} pages, fonts {[f['key'] for f in manifest['fonts']]}, "
        f"{manifest['texts']['distinctLinesUsed']} distinct lines used -> {args.out} ({note(args.kind)})"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
