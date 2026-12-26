#!/usr/bin/env python3
"""Split measurement of the Latin-layer test of OttomanTextGate.isLatinLayer.

The script ports the word-shape test (OttomanTextGate.isLatinText) and the spelling test
(LatinSpelling.isPlausible) to Python, reading the onset and coda lists and the thresholds from
the Kotlin source so the two cannot drift. It measures them on two halves:

- tune: Turkish, transcribed Ottoman, English, French and German pages, against the phonetic
  legacy-font codes of 15 Ottoman ground-truth pages (Hülâsa, Mecelle);
- validate: other books of these languages and Spanish, Italian, Portuguese, Dutch, Polish and a
  scientific paper, against 15 Ottoman pages of other books (İntibâh, Rübâb-ı Şikeste).

A phonetic legacy font keys ا, و, ه and ی on Latin vowels and the other letters on Turkish
consonants; several such keyings are simulated from the Unicode ground truth.

Usage: latin_spelling_split.py CORPUS_DIR MEC_LATIN_TXT
  CORPUS_DIR holds the public-domain PDFs named below (novels/ for the novel corpus);
  MEC_LATIN_TXT is the text of "Ahmed Cevdet Paşa ve Mecelle" (modern Turkish with circumflexes
  and transcribed Mecelle articles). The books are not part of the repository. Needs pdftotext.
"""

import glob
import os
import re
import subprocess
import sys
import unicodedata

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
KOTLIN = os.path.join(ROOT, "app/src/main/java/dev/davidv/translator/library/ottoman/LatinSpelling.kt")
GT = os.path.join(ROOT, "eval-data/ota/s3")


def kotlin_set(source, name):
    body = re.search(r"val " + name + r": Set<String> =\s*\((.*?)\)\.split", source, re.S).group(1)
    return set(" ".join(re.findall(r'"([^"]*)"', body)).split())


def kotlin_const(source, name):
    return float(re.search(r"const val " + name + r" = ([0-9.]+)", source).group(1))


SOURCE = open(KOTLIN, encoding="utf-8").read()
ONSETS = kotlin_set(SOURCE, "ONSETS")
CODAS = kotlin_set(SOURCE, "CODAS")
MAX_SHARE = kotlin_const(SOURCE, "MAX_IMPLAUSIBLE_SHARE")
TOLERATED = int(kotlin_const(SOURCE, "TOLERATED_IMPLAUSIBLE"))
MIN_LETTERS = int(kotlin_const(SOURCE, "MIN_LETTERS"))

# Word-shape test, as OttomanTextGate.isLatinLayer and isLatinText.
LAT1 = set("çöüâîûÇÖÜÂÎÛ")
VOW = set("aeiouAEIOUıİöÖüÜâÂîÎûÛāĀīĪūŪēĒōŌ")
JOIN = set("-'’‘.")


def is_letter(c):
    return unicodedata.category(c).startswith("L")


def is_text_latin(c):
    o = ord(c)
    return "a" <= c <= "z" or "A" <= c <= "Z" or c in LAT1 or 0x100 <= o <= 0x17F or 0x1E00 <= o <= 0x1EFF


def letters(w):
    return [c for c in w if is_letter(c)]


def is_latin_word(w):
    for c in w:
        cat = unicodedata.category(c)
        if is_letter(c):
            if not (is_text_latin(c) or cat == "Lm"):
                return False
        elif not (c in JOIN or cat == "Mn"):
            return False
    return True


def words_of(lines):
    out = []
    for t in lines:
        for w in re.split(r"\s+", t):
            s, e = 0, len(w)
            while s < e and not (w[s].isalnum() or unicodedata.category(w[s]) == "Mn"):
                s += 1
            while e > s and not (w[e - 1].isalnum() or unicodedata.category(w[e - 1]) == "Mn"):
                e -= 1
            if s < e:
                out.append(w[s:e])
    return out


def shape(words):
    cand = [w for w in words if len(letters(w)) >= 2]
    lat = [w for w in cand if is_latin_word(w)]
    if not lat or len(lat) < 0.6 * len(cand):
        return False
    prose = [w for w in lat if not ("." in w or len(letters(w)) <= 3)] or lat
    lw = [[c for c in letters(w) if is_text_latin(c)] for w in prose]
    n_letters = sum(len(w) for w in lw)
    vowels = sum(sum(c in VOW for c in w) for w in lw)
    vowelless = sum(1 for w in lw if not any(c in VOW for c in w))
    breaks = sum(1 for w in lw if any(a.islower() and b.isupper() for a, b in zip(w, w[1:])))

    def run(w):
        if len(w) >= 12:
            return False
        r = 0
        for c in w:
            r = 0 if c in VOW else r + 1
            if r >= 5:
                return True
        return False

    runs = sum(1 for w in lw if run(w))
    n = len(lw)
    return (0.28 * n_letters <= vowels <= 0.62 * n_letters and vowelless <= 0.30 * n
            and breaks <= 0.10 * n and runs <= 0.15 * n)


def layer_shape(lines):
    n_letters = latin = visible = bad = 0
    for t in lines:
        for c in t:
            if c.isspace():
                continue
            visible += 1
            if c == "�" or unicodedata.category(c) == "Co":
                bad += 1
            if is_letter(c):
                n_letters += 1
                latin += is_text_latin(c)
    return n_letters > 0 and latin >= 0.5 * n_letters and bad <= 0.02 * visible and shape(words_of(lines))


# Spelling test, as LatinSpelling.
ROMAN = set("IVXLCDM")


def folded(w):
    s = w.lower().replace("ß", "ss").replace("œ", "oe").replace("æ", "ae").replace("ø", "o").replace("ı", "i")
    s = unicodedata.normalize("NFD", s)
    return "".join(c for c in s if is_letter(c) and unicodedata.category(c) != "Lm")


def implausible(w):
    s = folded(w)
    n = len(s)

    def vowel(j):
        return s[j] in "aeiou" or (s[j] == "y" and j > 0)

    i = 0
    while i < n:
        if vowel(i):
            i += 1
            continue
        j = i
        while j < n and not vowel(j):
            j += 1
        if j - i >= 2:
            if i == 0 and s[i:j] not in ONSETS:
                return True
            if i > 0 and j == n and s[i:j] not in CODAS:
                return True
        i = j
    return False


def judged(words):
    out = []
    for w in words:
        ls = letters(w)
        if len(ls) < MIN_LETTERS or "." in w:
            continue
        if not all("LATIN" in unicodedata.name(c, "") or unicodedata.category(c) == "Lm" for c in ls):
            continue
        if all(c in ROMAN for c in ls):
            continue
        out.append(w)
    mixed = [w for w in out if any(c.islower() for c in w)]
    return mixed or out


def share(words):
    j = judged(words)
    return sum(map(implausible, j)) / len(j) if j else 0.0


def plausible(words):
    j = judged(words)
    k = sum(map(implausible, j))
    return k <= TOLERATED or k <= MAX_SHARE * len(j)


# Phonetic legacy-font keyings of the Arabic script.
BASE = {"ا": "a", "آ": "a", "أ": "a", "إ": "i", "ب": "b", "پ": "p", "ت": "t", "ث": "s", "ج": "c", "چ": "ç",
        "ح": "h", "خ": "h", "د": "d", "ذ": "z", "ر": "r", "ز": "z", "ژ": "j", "س": "s", "ش": "ş", "ص": "s",
        "ض": "z", "ط": "t", "ظ": "z", "ع": "'", "غ": "g", "ف": "f", "ق": "k", "ك": "k", "ک": "k", "گ": "g",
        "ڭ": "n", "ل": "l", "م": "m", "ن": "n", "و": "v", "ه": "h", "ة": "h", "ی": "y", "ي": "y", "ى": "y",
        "ئ": "y", "ء": "'", "ؤ": "v", "ۀ": "e", "ە": "e"}
VOWEL_KEYS = {"و": "u", "ه": "e", "ی": "i", "ي": "i", "ى": "i", "ة": "e", "ع": "a"}
SCHEMES = {
    "consonants": dict(BASE),
    "vowels": {**BASE, **VOWEL_KEYS},
    "vowels_o": {**BASE, **VOWEL_KEYS, "و": "o"},
    "vowels_ascii": {k: v.replace("ş", "s").replace("ç", "c") for k, v in {**BASE, **VOWEL_KEYS}.items()},
    "vowels_alif_e": {**BASE, **VOWEL_KEYS, "ا": "e"},
    "mixed": {**BASE, "و": "o", "ه": "a", "ع": "e", "خ": "x", "ق": "q", "ث": "th", "ذ": "dh", "ش": "sh", "چ": "ch"},
}


def encode(lines, keys, capitals=False):
    out = []
    for line in lines:
        s = "".join(keys.get(c, c if c.isascii() else "") for c in line)
        if capitals:
            s = " ".join(w[:1].upper() + w[1:] for w in s.split(" "))
        out.append(s)
    return out


def pdf_pages(path, first, last, step):
    out = []
    for page in range(first, last + 1, step):
        text = subprocess.run(["pdftotext", "-f", str(page), "-l", str(page), "-enc", "UTF-8", path, "-"],
                              capture_output=True, text=True).stdout
        if sum(c.isalpha() for c in text) >= 40:
            out.append((os.path.basename(path), text.splitlines()))
    return out


def main():
    corpus, mec_latin = sys.argv[1], sys.argv[2]
    novels = os.path.join(corpus, "novels")
    tune, validate = [], []
    tune += pdf_pages(os.path.join(novels, "tr_ask_i_memnu_halit_ziya.pdf"), 3, 78, 2)
    tune += pdf_pages(os.path.join(novels, "en_jekyll_hyde_stevenson.pdf"), 3, 81, 2)
    tune += pdf_pages(os.path.join(novels, "fr_tour_du_monde_verne.pdf"), 3, 120, 3)
    tune += pdf_pages(os.path.join(novels, "de_werther_goethe.pdf"), 3, 70, 2)
    validate += pdf_pages(os.path.join(corpus, "tr_osmanli_devleti_1917.pdf"), 5, 120, 3)
    validate += pdf_pages(os.path.join(corpus, "tr_muallimler_1928.pdf"), 3, 68, 2)
    validate += pdf_pages(os.path.join(corpus, "en_candide_voltaire_gutenberg.pdf"), 3, 60, 2)
    validate += pdf_pages(os.path.join(corpus, "fr_candide_voltaire_gutenberg.pdf"), 3, 60, 2)
    validate += pdf_pages(os.path.join(corpus, "de_verwandlung_kafka_gutenberg.pdf"), 3, 60, 2)
    validate += pdf_pages(os.path.join(corpus, "en_souls_black_folk_ch1.pdf"), 1, 20, 1)
    for name in ["es_marianela_galdos", "it_pinocchio_collodi", "pt_dom_casmurro_machado",
                 "nl_max_havelaar_multatuli", "pl_quo_vadis_sienkiewicz"]:
        validate += pdf_pages(os.path.join(novels, name + ".pdf"), 5, 100, 4)
    validate += pdf_pages(os.path.join(corpus, "arx_2607.08686.pdf"), 1, 20, 1)
    text = open(mec_latin, encoding="utf-8").read()
    chunks = [c for c in text.split("\f") if sum(ch.isalpha() for ch in c) >= 40]
    if len(chunks) < 10:
        lines = text.splitlines()
        chunks = ["\n".join(lines[i:i + 40]) for i in range(0, len(lines), 40)]
    mec = [("mec_latin", c.splitlines()) for c in chunks]
    tune += mec[: len(mec) // 2]
    validate += mec[len(mec) // 2:]

    for label, pages in [("tune", tune), ("validate", validate)]:
        print(f"Latin {label}: book, pages, word shape passes, Latin layer, highest implausible share")
        books = {}
        for book, lines in pages:
            row = books.setdefault(book, [0, 0, 0, 0.0])
            ok = layer_shape(lines)
            row[0] += 1
            row[1] += ok
            if ok:
                words = words_of(lines)
                row[2] += plausible(words)
                row[3] = max(row[3], share(words))
        for book, (n, ok, latin, top) in books.items():
            print(f"  {book:40s} {n:4d} {ok:4d} {latin:4d} {top:.2f}")

    gt = sorted(glob.glob(os.path.join(GT, "*.gt.txt")))
    halves = [("tune", [f for f in gt if "hulasa" in f or "mecelle" in f]),
              ("validate", [f for f in gt if "intibah" in f or "rubab" in f])]
    for label, files in halves:
        print(f"Ottoman {label} ({len(files)} pages): keying, word shape passes, Latin layer, lowest implausible share")
        for name, keys in SCHEMES.items():
            for capitals in (False, True):
                ok = latin = 0
                low = 1.0
                for f in files:
                    lines = encode(open(f, encoding="utf-8").read().splitlines(), keys, capitals)
                    if layer_shape(lines):
                        ok += 1
                        words = words_of(lines)
                        latin += plausible(words)
                        low = min(low, share(words))
                tag = name + (" capitals" if capitals else "")
                print(f"  {tag:24s} {ok:3d} {latin:3d} {low:.2f}")


if __name__ == "__main__":
    main()
