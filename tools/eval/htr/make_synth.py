#!/usr/bin/env python3
"""Synthetic Turkish handwriting pages with line-by-line ground truth.

Usage:
  make_synth.py --count N --seed S --out eval-data/htr/<name>
                [--font FILE ...] [--font-dir DIR]

Text comes from texts_pd_tr.txt (public-domain Turkish stories by Ömer
Seyfettin, d. 1920; source links in the file). Fonts come from FONTS below
(OFL handwriting families, pinned URL, size and SHA-256), downloaded once
into --font-dir with a plain User-Agent; --font replaces that list with
local files. A font is refused when it lacks any of çğıİöşüÇĞÖŞÜâîû or a
character of the texts; the run stops when fewer than four fonts are left.

Every page takes consecutive words of one text group from a seeded start
and is drawn like a handwritten page photographed on a desk:
  - lines: slope within ±6° per line, letter jitter (position and size),
    ink thickness and colour;
  - paper: texture, and ruled, squared or blank paper;
  - photo: shadow, perspective (the page quad is in the manifest), blur and
    JPEG quality 70-90.

Output: page_NNNN.jpg, page_NNNN.gt.txt (one ground-truth line per written
line, top to bottom) and manifest.json (label "synthetic", seed, fonts,
text sources, and per page the font, paper, degradations and page quad).
The set is written to <out>.part and renamed to <out> only after
manifest.json exists, so an interrupted run leaves no set that looks
complete. A pinned font that cannot be downloaded after four attempts is
listed under refusedFonts with the reason and the run goes on while at
least four fonts are left; --require-all-fonts stops the run instead.
An existing <out> is replaced only when it is empty or holds a set from
this generator (manifest.json with label "synthetic"); any other folder
is refused before the first page is drawn.
The same arguments and the same set of downloaded fonts give
byte-identical output on the same Pillow build; a measurement that must
be repeatable passes --require-all-fonts.

Synthetic recognition scores are optimistic: the letters come from digital
fonts, not from a hand, so real accuracy is a matter for the device test.
"""

import argparse
import hashlib
import http.client
import json
import math
import random
import shutil
import ssl
import sys
import time
import urllib.request
from pathlib import Path

from fontTools.ttLib import TTFont
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
TEXTS = HERE / "texts_pd_tr.txt"
DEFAULT_FONT_DIR = REPO / "eval-data" / "htr" / "fonts"
USER_AGENT = "Mozilla/5.0"
TURKISH_GLYPHS = "çğıİöşüÇĞÖŞÜâîû"
MIN_FONTS = 4
# Waits before the second, third and fourth download attempt: a short TLS
# reset or a dropped connection gets time to clear instead of failing three
# times within one second.
RETRY_DELAYS_S = (2, 5, 10)
# Per socket operation (connect or one read), not for the whole file.
DOWNLOAD_TIMEOUT_S = 60
DOWNLOAD_CHUNK = 64 * 1024
NOTE = (
    "sentetik CER iyimserdir; harfler dijital el yazısı yazı tiplerinden gelir, "
    "gerçek doğruluk cihazda kullanıcı testiyle ölçülür"
)
NOT_MEASURED = [
    "gerçek el: kalem baskısı, bitişik yazı bağları ve kişiye özgü harf biçimleri yok",
    "silinti, üstü çizili sözcük, kenar notu ve çok sütunlu sayfa yok",
    "rakam ve tarih: metinlerde çok az rakam var",
]

GOOGLE_FONTS = "https://raw.githubusercontent.com/google/fonts/ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9/ofl"

# OFL-1.1 handwriting families from github.com/google/fonts at a pinned
# commit. `joined` fonts are drawn word by word so their letter joins stay.
FONTS = [
    {"key": "caveat", "file": "Caveat[wght].ttf", "path": "caveat/Caveat%5Bwght%5D.ttf",
     "sizeBytes": 403648, "sha256": "0bdb6b660482d31531b3945849fba5916b3ef8695da7024a9e6b9ee3c4157988",
     "joined": False},
    {"key": "kalam", "file": "Kalam-Regular.ttf", "path": "kalam/Kalam-Regular.ttf",
     "sizeBytes": 427360, "sha256": "57cecb63d4608019371954274ae1d8c397764debd5b19d4a33c1efa4dc923c0b",
     "joined": False},
    {"key": "patrick-hand", "file": "PatrickHand-Regular.ttf", "path": "patrickhand/PatrickHand-Regular.ttf",
     "sizeBytes": 214772, "sha256": "0f173b3e6cb6d1af25babf7f0057c5ac4ee11f9992b0469bb817e967ef4ad0fc",
     "joined": False},
    {"key": "dancing-script", "file": "DancingScript[wght].ttf", "path": "dancingscript/DancingScript%5Bwght%5D.ttf",
     "sizeBytes": 133636, "sha256": "21808625578fe8d8cd10cb684be546dca077b27cd03a53a2f1ec11dc743c924c",
     "joined": True},
    {"key": "shadows-into-light-two", "file": "ShadowsIntoLightTwo-Regular.ttf",
     "path": "shadowsintolighttwo/ShadowsIntoLightTwo-Regular.ttf",
     "sizeBytes": 39396, "sha256": "d2540170b1b1df3094de433b4632755ba91ecb65626202a3c8affd2245e08405",
     "joined": False},
    {"key": "indie-flower", "file": "IndieFlower-Regular.ttf", "path": "indieflower/IndieFlower-Regular.ttf",
     "sizeBytes": 108196, "sha256": "ccc94b22b156e9c5dfe50fd051f01b097600b252c24473e624bb43a143140a94",
     "joined": False},
    {"key": "architects-daughter", "file": "ArchitectsDaughter-Regular.ttf",
     "path": "architectsdaughter/ArchitectsDaughter-Regular.ttf",
     "sizeBytes": 43352, "sha256": "6159718a08898e34bc1cb7354086141a5f9a70b73e54dbec27ead0d59a697359",
     "joined": False},
    {"key": "mali", "file": "Mali-Regular.ttf", "path": "mali/Mali-Regular.ttf",
     "sizeBytes": 112756, "sha256": "e3212f0f9be130743d32a4f174b7d79628daa5db0d72ca4c63c799ae465597bb",
     "joined": False},
]
for _entry in FONTS:
    _folder = _entry["path"].split("/", 1)[0]
    _entry["url"] = f"{GOOGLE_FONTS}/{_entry['path']}"
    _entry["license"] = "OFL-1.1"
    _entry["licenseUrl"] = f"{GOOGLE_FONTS}/{_folder}/OFL.txt"

PAGE_W, PAGE_H = 1240, 1754
MARGIN_LEFT, MARGIN_RIGHT, MARGIN_TOP, MARGIN_BOTTOM = 110, 80, 120, 110
PHOTO_W, PHOTO_H = 1500, 2050
MAX_SLOPE = 6.0
GRID_STEP = 30


class SynthError(RuntimeError):
    pass


def load_text_groups(path):
    """Groups of the texts file: id, title, url, licence and paragraph lines."""
    groups = []
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if line.startswith("## "):
            parts = [p.strip() for p in line[3:].split(" | ")]
            if len(parts) != 4:
                raise SynthError(f"{Path(path).name}: group header needs 4 fields: {line[:60]}")
            groups.append({"id": parts[0], "title": parts[1], "url": parts[2], "license": parts[3], "lines": []})
        elif not line or line.startswith("#"):
            continue
        elif not groups:
            raise SynthError(f"{Path(path).name}: text line before the first group header")
        else:
            groups[-1]["lines"].append(line)
    if not groups:
        raise SynthError(f"{Path(path).name}: no text group")
    return groups


def missing_glyphs(font_path, chars):
    """The characters of `chars` the font has no glyph for, in input order."""
    cmap = TTFont(str(font_path), lazy=True).getBestCmap() or {}
    return "".join(ch for ch in dict.fromkeys(chars) if ord(ch) not in cmap)


def _ssl_context():
    """The default context, with certifi's CA bundle when certifi is installed:
    a python.org macOS build without its certificates then still verifies."""
    try:
        import certifi
    except ImportError:
        return ssl.create_default_context()
    return ssl.create_default_context(cafile=certifi.where())


class _BadBody(Exception):
    """A complete response whose size or digest differs from the pin."""


def _set_read_timeout(response, seconds):
    """Sets the timeout of the response's socket to `seconds`; a response
    without a reachable socket keeps the timeout it was opened with."""
    sock = getattr(getattr(getattr(response, "fp", None), "raw", None), "_sock", None)
    if sock is not None:
        sock.settimeout(seconds)


def _download(url, limit):
    """The body of `url`; raises TimeoutError once the attempt passes
    DOWNLOAD_TIMEOUT_S in total, and _BadBody once the body grows past
    `limit` bytes. Each read is one socket read (read1) whose timeout is the
    time left before the deadline, so a server that sends a byte now and then
    cannot keep one blocking read, or the attempt, open past the deadline."""
    deadline = time.monotonic() + DOWNLOAD_TIMEOUT_S
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    chunks, size = [], 0
    with urllib.request.urlopen(request, timeout=DOWNLOAD_TIMEOUT_S, context=_ssl_context()) as response:
        while True:
            left = deadline - time.monotonic()
            if left <= 0:
                raise TimeoutError(f"download took longer than {DOWNLOAD_TIMEOUT_S} s")
            _set_read_timeout(response, max(0.1, left))
            chunk = response.read1(DOWNLOAD_CHUNK)
            if not chunk:
                return b"".join(chunks)
            size += len(chunk)
            if size > limit:
                raise _BadBody(f"body longer than the pinned {limit} bytes")
            chunks.append(chunk)


def fetch_font(entry, font_dir):
    """The verified local copy of a FONTS entry, downloaded when absent.
    Every network, TLS and HTTP failure and every body whose size or
    SHA-256 differs from the pin is retried after RETRY_DELAYS_S; the last
    one raises SynthError."""
    target = Path(font_dir) / entry["file"]
    if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == entry["sha256"]:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    last = None
    for delay in (0,) + RETRY_DELAYS_S:
        if delay:
            time.sleep(delay)
        try:
            data = _download(entry["url"], entry["sizeBytes"])
            digest = hashlib.sha256(data).hexdigest()
            if len(data) != entry["sizeBytes"] or digest != entry["sha256"]:
                raise _BadBody(f"size {len(data)} sha256 {digest} does not match the pinned font")
            break
        except (OSError, http.client.HTTPException, _BadBody) as error:
            last = error
    else:
        hint = ""
        if isinstance(last, ssl.SSLError) or isinstance(getattr(last, "reason", None), ssl.SSLError):
            hint = (" (TLS failure: install the CA certificates, e.g. 'Install Certificates.command' "
                    "of the python.org build or 'pip install certifi', or put the fonts in --font-dir "
                    "or pass local files with --font)")
        raise SynthError(f"{entry['file']}: download failed: {last!r}{hint}")
    part = target.with_suffix(target.suffix + ".part")
    part.write_bytes(data)
    part.replace(target)
    return target


def fetch_fonts(entries, font_dir):
    """Downloads every entry it can. Returns (fetched entries with `local`,
    refused entries with the reason); a font that cannot be fetched is left
    out instead of stopping the run, and select_fonts enforces MIN_FONTS."""
    fetched, refused = [], []
    for entry in entries:
        try:
            fetched.append({**entry, "local": fetch_font(entry, font_dir)})
        except SynthError as error:
            print(f"make_synth: font left out: {error}", file=sys.stderr)
            refused.append({"file": entry["file"], "reason": str(error)})
    return fetched, refused


def select_fonts(candidates, needed):
    """Splits `candidates` (entries with a local `local` path) into usable and
    refused fonts; refused entries carry the missing characters."""
    usable, refused = [], []
    for entry in candidates:
        missing = missing_glyphs(entry["local"], needed)
        if missing:
            refused.append({"file": entry["file"], "missing": missing})
        else:
            usable.append(entry)
    if len(usable) < MIN_FONTS:
        detail = "; ".join(f"{r['file']} lacks {r['missing']}" for r in refused) or "no refused font"
        raise SynthError(f"{len(usable)} usable fonts, at least {MIN_FONTS} needed ({detail})")
    return usable, refused


def sha256_file(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


# --- drawing ---------------------------------------------------------------


def paper_image(rng, kind, spacing, first_baseline):
    """The blank page: tinted paper with a fine texture and, for ruled or
    squared paper, its printed lines."""
    base = (rng.randint(238, 250), rng.randint(234, 247), rng.randint(222, 240))
    page = Image.new("RGB", (PAGE_W, PAGE_H), base)
    noise = noise_image(rng, PAGE_W // 4, PAGE_H // 4).resize((PAGE_W, PAGE_H), Image.BILINEAR)
    depth = rng.randint(14, 30)
    grain = noise.point(lambda v: 255 - depth * v // 255)
    page = ImageChops.multiply(page, Image.merge("RGB", (grain, grain, grain)))
    draw = ImageDraw.Draw(page)
    rule = (rng.randint(150, 185), rng.randint(175, 200), rng.randint(210, 235))
    if kind == "ruled":
        y = first_baseline
        while y < PAGE_H - 20:
            draw.line([(0, y), (PAGE_W, y)], fill=rule, width=2)
            y += spacing
        draw.line([(MARGIN_LEFT - 25, 0), (MARGIN_LEFT - 25, PAGE_H)], fill=(220, 120, 120), width=2)
    elif kind == "squared":
        for x in range(GRID_STEP // 2, PAGE_W, GRID_STEP):
            draw.line([(x, 0), (x, PAGE_H)], fill=rule, width=1)
        for y in range(GRID_STEP // 2, PAGE_H, GRID_STEP):
            draw.line([(0, y), (PAGE_W, y)], fill=rule, width=1)
    return page


def next_line(words, start, font, width):
    """The words of the line that starts at `words[start]`: as many as fit in
    `width` pixels of `font`, and always at least one."""
    space = font.getlength(" ") * 1.3
    used = font.getlength(words[start]) * 1.06
    end = start + 1
    while end < len(words):
        extra = space + font.getlength(words[end]) * 1.06
        if used + extra > width:
            break
        used += extra
        end += 1
    return words[start:end]


def noise_image(rng, width, height):
    """Uniform gray noise drawn from `rng`, so the same seed gives the same
    texture (Pillow's own noise generator is not seeded)."""
    return Image.frombytes("L", (width, height), rng.randbytes(width * height))


def line_mask(rng, words, fonts, joined, thickness):
    """A gray mask of one written line (255 = ink) with the baseline at
    `baseline` rows from the top, and the line's ink width."""
    size = fonts[1].size
    ascent, descent = fonts[2].getmetrics()
    space = fonts[1].getlength(" ")
    width = int(sum(fonts[2].getlength(w) for w in words) + space * 1.6 * len(words) + size * 2)
    height = int(ascent + descent + size)
    baseline = int(ascent + size * 0.5)
    mask = Image.new("L", (width, height), 0)
    draw = ImageDraw.Draw(mask)
    x = size * 0.25
    for n, word in enumerate(words):
        if n:
            x += space * rng.uniform(0.9, 1.5)
        word_dy = rng.gauss(0, size * 0.025)
        pieces = [word] if joined else list(word)
        for piece in pieces:
            font = fonts[rng.choice((0, 1, 1, 2))] if not joined else fonts[1]
            dx = rng.gauss(0, size * 0.012)
            dy = word_dy + rng.gauss(0, size * 0.02)
            draw.text((x + dx, baseline + dy), piece, font=font, fill=255, anchor="ls")
            x += font.getlength(piece) * rng.uniform(0.97, 1.04)
    ink_width = int(x + size * 0.25)
    mask = mask.crop((0, 0, min(width, ink_width), height))
    for _ in range(thickness):
        mask = mask.filter(ImageFilter.MaxFilter(3))
    return mask, baseline


def place_line(page, rng, mask, baseline, left, y, slope_deg, ink):
    """Rotates the line about its baseline start by `slope_deg` (positive
    rises to the right) and inks it onto the page."""
    pad = int(mask.width * math.tan(math.radians(MAX_SLOPE))) + 4
    canvas = Image.new("L", (mask.width + 2, mask.height + 2 * pad), 0)
    canvas.paste(mask, (0, pad))
    centre = (0, pad + baseline)
    rotated = canvas.rotate(slope_deg, resample=Image.BICUBIC, center=centre)
    ink_layer = Image.new("RGB", rotated.size, ink)
    page.paste(ink_layer, (left, y - centre[1]), rotated)


def perspective_coeffs(src, dst):
    """Coefficients for Image.transform(PERSPECTIVE) that map output points
    `dst` back to input points `src` (four pairs)."""
    rows, rhs = [], []
    for (x, y), (u, v) in zip(dst, src):
        rows.append([x, y, 1, 0, 0, 0, -u * x, -u * y])
        rhs.append(u)
        rows.append([0, 0, 0, x, y, 1, -v * x, -v * y])
        rhs.append(v)
    n = 8
    a = [row[:] + [b] for row, b in zip(rows, rhs)]
    for col in range(n):
        pivot = max(range(col, n), key=lambda r: abs(a[r][col]))
        a[col], a[pivot] = a[pivot], a[col]
        for r in range(n):
            if r != col and a[r][col]:
                f = a[r][col] / a[col][col]
                a[r] = [x - f * y for x, y in zip(a[r], a[col])]
    return [a[i][n] / a[i][i] for i in range(n)]


def photograph(page, rng):
    """The page on a desk: shadow, perspective, blur. Returns the photo, the
    page quad in photo pixels and the degradations applied."""
    info = {}
    if rng.random() < 0.5:
        strength = round(rng.uniform(0.15, 0.4), 3)
        side = rng.choice(("left", "right", "top", "bottom"))
        ramp = Image.linear_gradient("L").resize((PAGE_W, PAGE_H))
        if side == "left":
            ramp = ramp.rotate(90, expand=True).resize((PAGE_W, PAGE_H))
        elif side == "right":
            ramp = ramp.rotate(-90, expand=True).resize((PAGE_W, PAGE_H))
        elif side == "bottom":
            ramp = ramp.rotate(180)
        shade = ramp.point(lambda v: int(255 - strength * (255 - v)))
        page = ImageChops.multiply(page, Image.merge("RGB", (shade, shade, shade)))
        info["shadow"] = {"side": side, "strength": strength}
    else:
        info["shadow"] = None
    jitter = rng.choice((0, 25, 60, 100))
    info["perspective"] = jitter
    margin_x, margin_y = (PHOTO_W - PAGE_W * 1.02) / 2, (PHOTO_H - PAGE_H * 1.02) / 2
    base = [(margin_x, margin_y), (PHOTO_W - margin_x, margin_y),
            (PHOTO_W - margin_x, PHOTO_H - margin_y), (margin_x, PHOTO_H - margin_y)]
    quad = [(round(x + rng.uniform(-jitter, jitter), 1), round(y + rng.uniform(-jitter, jitter), 1))
            for x, y in base]
    src = [(0, 0), (PAGE_W, 0), (PAGE_W, PAGE_H), (0, PAGE_H)]
    coeffs = perspective_coeffs(src, quad)
    desk_tone = rng.choice(((70, 55, 45), (95, 95, 100), (40, 40, 45), (120, 90, 60)))
    desk = Image.new("RGB", (PHOTO_W, PHOTO_H), desk_tone)
    grain = noise_image(rng, PHOTO_W // 3, PHOTO_H // 3).resize((PHOTO_W, PHOTO_H), Image.BILINEAR)
    desk = ImageChops.add(desk, Image.merge("RGB", (grain, grain, grain)).point(lambda v: v // 8))
    warped = page.transform((PHOTO_W, PHOTO_H), Image.PERSPECTIVE, coeffs, Image.BICUBIC)
    cover = Image.new("L", (PAGE_W, PAGE_H), 255).transform(
        (PHOTO_W, PHOTO_H), Image.PERSPECTIVE, coeffs, Image.BICUBIC)
    desk.paste(warped, (0, 0), cover)
    blur = round(rng.choice((0.0, 0.0, rng.uniform(0.4, 1.4))), 2)
    if blur:
        desk = desk.filter(ImageFilter.GaussianBlur(blur))
    info["blur"] = blur
    return desk, quad, info


def make_page(rng, words, start, entry):
    """One page photo: returns the photo, the ground-truth lines, the index
    of the first word after the page and the manifest fields."""
    size = rng.randint(44, 60)
    fonts = [ImageFont.truetype(str(entry["local"]), s) for s in (size - 3, size, size + 3)]
    spacing = int(size * rng.uniform(1.6, 1.9))
    paper = rng.choice(("ruled", "squared", "blank"))
    thickness = rng.choice((0, 0, 1, 2))
    ink = rng.choice(((20, 30, 110), (25, 25, 30), (10, 40, 140), (45, 35, 30)))
    page_slope = rng.uniform(-MAX_SLOPE + 1, MAX_SLOPE - 1)
    width = PAGE_W - MARGIN_LEFT - MARGIN_RIGHT
    rise = int(width * math.tan(math.radians(MAX_SLOPE)))
    first_baseline = MARGIN_TOP + rise
    page = paper_image(rng, paper, spacing, first_baseline)
    gt, slopes = [], []
    y = first_baseline
    i = start
    while y + rise < PAGE_H - MARGIN_BOTTOM and i < len(words):
        line = next_line(words, i, fonts[1], width - size)
        i += len(line)
        slope = max(-MAX_SLOPE, min(MAX_SLOPE, page_slope + rng.uniform(-0.8, 0.8)))
        mask, baseline = line_mask(rng, line, fonts, entry["joined"], thickness)
        left = MARGIN_LEFT + rng.randint(-8, 12)
        place_line(page, rng, mask, baseline, left, y, slope, ink)
        gt.append(" ".join(line))
        slopes.append(round(slope, 2))
        y += spacing
    photo, quad, info = photograph(page, rng)
    fields = {
        "sizePx": size,
        "paper": paper,
        "inkThickness": thickness,
        "slopeDeg": slopes,
        **info,
        "quad": [list(p) for p in quad],
    }
    return photo, gt, i, fields


def check_replaceable(path):
    """Raises SynthError unless `path` is absent, an empty folder or a set
    written by this generator, so a mistyped --out never deletes fonts,
    models or unrelated files."""
    path = Path(path)
    if not path.exists() and not path.is_symlink():
        return
    if path.is_symlink() or not path.is_dir():
        raise SynthError(f"{path} exists and is not a generated set")
    if not any(path.iterdir()):
        return
    try:
        label = json.loads((path / "manifest.json").read_text(encoding="utf-8")).get("label")
    except (OSError, ValueError, AttributeError):
        label = None
    if label != "synthetic":
        raise SynthError(f"{path} exists and is not a generated set")


def generate(count, seed, out, font_entries, download_refused=()):
    """Writes the set into `<out>.part` and renames it to `out` only after
    manifest.json is written, so an interrupted run never leaves a set that
    looks complete; an older set at `out` is replaced only then, and only
    when check_replaceable accepts it."""
    out = Path(out)
    check_replaceable(out)
    groups = load_text_groups(TEXTS)
    needed = set(TURKISH_GLYPHS)
    for g in groups:
        for line in g["lines"]:
            needed.update(ch for ch in line if not ch.isspace())
    usable, refused = select_fonts(font_entries, "".join(sorted(needed)))
    refused = list(download_refused) + refused
    final = out
    out = final.with_name(final.name + ".part")
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    items = []
    for n in range(1, count + 1):
        rng = random.Random(f"htr:{seed}:{n}")
        group = groups[rng.randrange(len(groups))]
        words = " ".join(group["lines"]).split()
        start = rng.randrange(max(1, len(words) - 60))
        entry = usable[rng.randrange(len(usable))]
        photo, gt, _, fields = make_page(rng, words, start, entry)
        quality = rng.randint(70, 90)
        image_name, gt_name = f"page_{n:04d}.jpg", f"page_{n:04d}.gt.txt"
        photo.save(out / image_name, "JPEG", quality=quality, optimize=False)
        (out / gt_name).write_text("\n".join(gt) + "\n", encoding="utf-8")
        items.append({
            "image": image_name,
            "gt": gt_name,
            "font": entry["file"],
            "text": group["id"],
            "firstWord": start,
            "lines": len(gt),
            "jpegQuality": quality,
            **fields,
        })
    manifest = {
        "label": "synthetic",
        "generator": "tools/eval/htr/make_synth.py",
        "seed": seed,
        "count": count,
        "note": NOTE,
        "notMeasured": NOT_MEASURED,
        "fonts": [{k: e[k] for k in ("file", "sha256", "license", "licenseUrl", "url") if k in e}
                  for e in usable],
        "refusedFonts": refused,
        "texts": [{k: g[k] for k in ("id", "title", "url", "license")} for g in groups],
        "items": items,
    }
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    if final.exists():
        check_replaceable(final)
        shutil.rmtree(final)
    out.rename(final)
    return manifest


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument("--count", type=int, required=True)
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--font", action="append", default=[], help="local font file; replaces the pinned list")
    parser.add_argument("--font-dir", default=str(DEFAULT_FONT_DIR))
    parser.add_argument("--require-all-fonts", action="store_true",
                        help="fail when a pinned font cannot be downloaded, for repeatable measurement sets")
    args = parser.parse_args(argv)
    if args.count < 1:
        raise SynthError("--count must be at least 1")
    check_replaceable(args.out)
    if args.font:
        entries = []
        for path in args.font:
            p = Path(path)
            entries.append({"file": p.name, "local": p, "sha256": sha256_file(p),
                            "license": "local", "joined": False})
        download_refused = []
    else:
        entries, download_refused = fetch_fonts(FONTS, args.font_dir)
        if args.require_all_fonts and download_refused:
            detail = "; ".join(r["reason"] for r in download_refused)
            raise SynthError(f"--require-all-fonts: {len(download_refused)} pinned fonts not downloaded ({detail})")
        if len(entries) < MIN_FONTS:
            detail = "; ".join(r["reason"] for r in download_refused)
            raise SynthError(f"{len(entries)} fonts downloaded, at least {MIN_FONTS} needed ({detail})")
    generate(args.count, args.seed, args.out, entries, download_refused)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SynthError as error:
        print(f"make_synth: {error}", file=sys.stderr)
        sys.exit(1)
