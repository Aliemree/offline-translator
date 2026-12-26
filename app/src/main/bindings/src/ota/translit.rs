//! Deterministic Latin transliteration of one Ottoman sentence.
//!
//! Every word goes through the first layer that has a reading for it, in
//! this order: the user's own entries, a fixed phrase of the pack, the
//! pack's headwords, stem + suffix analysis, letter rules. A lower layer
//! runs only when every higher one found nothing, and the layer is kept in
//! [`OtaToken::source`]. Scores, the "close candidates" threshold and the
//! trust levels follow the design's scoring rule:
//!
//! | Case | Level |
//! |---|---|
//! | user entry or user override | OK |
//! | headword, one candidate or best share ≥ 0.75 | OK |
//! | headword, best share < 0.75 | CHECK |
//! | chosen reading marked unverified | at best CHECK |
//! | chosen headword without evidence (frequency 0, not closed-class) | at best CHECK |
//! | chosen headword reading capitalised (a name or a common word) | at best CHECK |
//! | stem + suffixes, stem OK and one reading | OK |
//! | stem + suffixes, several readings or stem CHECK | CHECK |
//! | stem + suffixes on a capitalised stem or a two-consonant ending | CHECK |
//! | short all-Arabic line no layer reads (a maxim), copied | CHECK |
//! | izafet ending offered | CHECK |
//! | letter rules | GUESS |
//! | OCR level CHECK | at best CHECK |
//!
//! Nothing reads a clock, a random source or iterates a hash map, so the
//! same input always gives the same sentence.

use super::detect::{QuoteKind, classify_sentence_with_model};
use super::lexicon::{
    Harmony, LexMatch, LexRecord, Lexicon, MAX_PHRASE_WORDS, Origin, Suffix, SuffixHarmony,
    gaf_letters, gaf_mask, izafet_stem, pack_key,
};
use super::normalize::{fold_presentation_forms, key_form};
use super::simplify::modern_layer;
use crate::scan::WordLevel;
use std::collections::BTreeMap;

/// Which layer produced a token's reading.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OtaSource {
    Lexicon,
    Morph,
    Rule,
    User,
    /// Copied as written: a quoted Arabic or Persian sentence, or a word in
    /// another script (a French name in an Ottoman line).
    Quote,
    Number,
    Punct,
}

/// How far a token's reading can be trusted; ordered from most to least.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, uniffi::Enum)]
pub enum OtaLevel {
    Ok,
    Check,
    Guess,
}

/// One Latin reading of a token. `score` is its share among the token's
/// candidates (0–1). `stem` and `suffixes` are set for a stem + suffix
/// reading; `lex_id` names the pack record ([`Lexicon::record`]) the reading
/// came from.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OtaCandidate {
    pub text: String,
    pub score: f32,
    pub stem: Option<String>,
    pub suffixes: Vec<String>,
    pub lex_id: Option<u32>,
}

/// One word, number or punctuation mark of the sentence. `src_start` and
/// `src_end` are UTF-16 offsets into the sentence text; `form` is the
/// word's key form. `latin` holds at most four candidates, best first, and
/// is empty for an unreadable word.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OtaToken {
    pub index: u32,
    pub src_start: u32,
    pub src_end: u32,
    pub form: String,
    pub latin: Vec<OtaCandidate>,
    pub chosen: u32,
    pub source: OtaSource,
    pub level: OtaLevel,
    pub ocr_level: WordLevel,
}

/// Where token `token` stands in a layer's text, as UTF-16 offsets.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct TextRange {
    pub token: u32,
    pub start: u32,
    pub end: u32,
}

/// A transliterated sentence. Each layer text has exactly one range per
/// token, in token order (an empty range for a token that shows nothing).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OtaSentence {
    pub tokens: Vec<OtaToken>,
    pub latin: String,
    pub latin_ranges: Vec<TextRange>,
    pub modern: String,
    pub modern_ranges: Vec<TextRange>,
    pub modern_replaced: Vec<u32>,
    pub quote: QuoteKind,
}

/// Recognition level of a stretch of the sentence (UTF-16 offsets).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct OcrWordSpan {
    pub start: u32,
    pub end: u32,
    pub level: WordLevel,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OtaLayerKind {
    Latin,
    Modern,
}

/// The user's correction of one token in one layer.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TokenOverride {
    pub token: u32,
    pub layer: OtaLayerKind,
    pub text: String,
}

/// The user's own reading of a word form.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UserLexEntry {
    pub form: String,
    pub latin: Option<String>,
    pub modern: Option<String>,
}

/// User entries keyed by the [`pack_key`] of their form.
pub type UserLexicon = BTreeMap<String, UserLexEntry>;

/// Start of the manifest name of OkumaHane's closed-class list
/// (`tools/ota/merge_sources.py`, `own_data_record`).
pub const CLOSED_CLASS_SOURCE: &str = "OkumaHane closed-class list";

const MAX_CANDIDATES: usize = 4;
/// A stem of at most this many key letters, or one more before a
/// one-letter suffix, is short: a name read as such a stem (علی "Ali" in
/// علیم alîm) is more often a different word than an inflected name.
const SHORT_STEM_LETTERS: usize = 2;
/// Best share a headword reading needs to be OK without a look.
const OK_SHARE: f32 = 0.75;
/// Score factor of a reading with an added izafet ending.
const IZAFET_FACTOR: f32 = 0.6;
/// Shortest stem the suffix analysis accepts, in key letters; one-letter
/// stems would split almost any word.
const MIN_STEM_LETTERS: usize = 2;
const MAX_SUFFIXES: usize = 4;
/// Analyses kept per word; the suffix table allows only a few per split.
const MAX_ANALYSES: usize = 64;
/// Longest key the stem + suffix analysis tries, in letters; a longer run
/// (a damaged text layer) goes to the letter rules, which are linear.
const MAX_ANALYSED_LETTERS: usize = 64;
/// Most words a line may have to count as a copied Arabic maxim.
const MAX_MAXIM_WORDS: usize = 6;

/// User entries from a list: keyed by [`pack_key`], entries with an empty
/// form dropped. Entries with one key merge reading by reading: a later
/// entry's Latin or modern reading replaces an earlier one, and a later
/// entry without that reading keeps the earlier one, so a form stored without
/// readings never hides a reading of the same word.
pub fn user_lexicon(entries: Vec<UserLexEntry>) -> UserLexicon {
    let mut map = UserLexicon::new();
    for entry in entries {
        let key = pack_key(&entry.form);
        if key.is_empty() {
            continue;
        }
        match map.get_mut(&key) {
            Some(known) => {
                if entry.latin.is_some() {
                    known.latin = entry.latin;
                }
                if entry.modern.is_some() {
                    known.modern = entry.modern;
                }
            }
            None => {
                map.insert(key, entry);
            }
        }
    }
    map
}

/// Whether `word` has a reading from the pack: as a headword, or as a stem
/// with suffixes. Letter rules do not count.
pub fn has_pack_reading(lex: &Lexicon, word: &str) -> bool {
    let key = pack_key(word);
    !key.is_empty()
        && (!fitting(lex.records(word), gaf_mask(word)).is_empty()
            || !analyses(lex, &key, &gaf_letters(word)).is_empty())
}

/// Transliterates one sentence given in logical order. `ocr` gives the
/// recognition level of stretches of `text`; a token takes the worst level
/// of the spans it overlaps (OK when none does). An unreadable word gets no
/// candidate and shows `placeholder`. A sentence classified as an Arabic or
/// Persian quotation (by the rules, and by the pack's language model when
/// the rules leave it undecided) is copied as written unless `quote_off`. `overrides`
/// replace a token's text in one layer; a Latin override also becomes the
/// token's chosen candidate. The modern layer is the Latin layer with
/// words simplified by [`modern_layer`]; `modern_replaced` lists the tokens
/// whose modern text differs from their Latin text, ignoring case: a
/// case-only override is not a simplification.
pub fn transliterate(
    lex: &Lexicon,
    user: &UserLexicon,
    placeholder: &str,
    text: &str,
    ocr: &[OcrWordSpan],
    overrides: &[TokenOverride],
    quote_off: bool,
) -> OtaSentence {
    let pieces = split(text);
    let mut quote = classify_sentence_with_model(text, lex.langid());
    let mut drafts: Vec<Draft> = pieces
        .iter()
        .map(|p| Draft::new(text, p, ocr_level(ocr, p)))
        .collect();
    let turkish = |d: &Draft| match quote {
        QuoteKind::Arabic => turkish_word(lex, d),
        QuoteKind::Persian => turkish_word_in_persian(lex, d),
        QuoteKind::None => false,
    };
    if !quote_off && drafts.iter().any(turkish) {
        // A Turkish word makes the line Ottoman, whatever its Arabic or
        // Persian share.
        quote = QuoteKind::None;
    }
    let mut quoted = quote != QuoteKind::None && !quote_off;
    // Latin overrides by token, so the context passes read the user's text.
    let latin_over: BTreeMap<usize, String> = overrides
        .iter()
        .filter(|o| o.layer == OtaLayerKind::Latin && !o.text.trim().is_empty())
        .map(|o| (o.token as usize, o.text.clone()))
        .collect();
    if quoted {
        copy_as_quote(&mut drafts);
    } else {
        read_words(lex, user, &mut drafts);
        if !quote_off && arabic_maxim(lex, &drafts) {
            quote = QuoteKind::Arabic;
            quoted = true;
            copy_as_quote(&mut drafts);
        } else {
            mark_context_homographs(lex, &mut drafts);
            harmonize_enclitics(&mut drafts, &latin_over);
            mark_atf_vav(&mut drafts, &latin_over);
            mark_line_end_eyle(&mut drafts);
            add_izafet(&mut drafts);
        }
    }
    let mut tokens: Vec<OtaToken> = drafts
        .into_iter()
        .enumerate()
        .map(|(i, d)| d.into_token(i))
        .collect();
    let mut modern_over: BTreeMap<usize, String> = BTreeMap::new();
    for o in overrides.iter().filter(|o| !o.text.trim().is_empty()) {
        let Some(t) = tokens.get_mut(o.token as usize) else {
            continue;
        };
        match o.layer {
            OtaLayerKind::Latin => apply_override(t, &o.text),
            OtaLayerKind::Modern => {
                modern_over.insert(o.token as usize, o.text.clone());
            }
        }
    }
    let latin_texts: Vec<String> = tokens.iter().map(|t| shown(t, placeholder)).collect();
    let words: Vec<Option<&str>> = pieces
        .iter()
        .map(|p| (p.kind == Kind::Word).then(|| &text[p.start..p.end]))
        .collect();
    let modern_list = modern_layer(
        lex,
        user,
        &tokens,
        &words,
        &latin_texts,
        &modern_over,
        quoted,
    );
    let modern_replaced: Vec<u32> = (0..tokens.len())
        .filter(|&i| turkish_lower(&modern_list[i]) != turkish_lower(&latin_texts[i]))
        .map(|i| i as u32)
        .collect();
    let (latin, latin_ranges) = render(text, &pieces, &tokens, &latin_texts, quoted);
    let (modern, modern_ranges) = render(text, &pieces, &tokens, &modern_list, quoted);
    OtaSentence {
        tokens,
        latin,
        latin_ranges,
        modern,
        modern_ranges,
        modern_replaced,
        quote,
    }
}

/// Copies every token as written. A word is CHECK: the quote decision is a
/// classifier's, and a misjudged Ottoman line would show untransliterated.
fn copy_as_quote(drafts: &mut [Draft]) {
    for d in drafts {
        let cands = if d.ocr == WordLevel::Unreadable {
            Vec::new()
        } else {
            vec![plain(d.surface.clone(), 1.0)]
        };
        let level = if d.piece.kind == Kind::Word {
            OtaLevel::Check
        } else {
            OtaLevel::Ok
        };
        d.set(OtaSource::Quote, level, cands);
    }
}

/// Letters Arabic does not write: a word with one is Turkish or Persian.
fn has_turkish_letter(word: &str) -> bool {
    word.chars()
        .any(|c| matches!(c, 'پ' | 'چ' | 'ژ' | 'گ' | 'ڭ' | '\u{0763}'))
}

/// Closed-class Turkish words that are also common Arabic words (او "or",
/// بن "son of", در "pearl"), so they say nothing about the line.
const ARABIC_HOMOGRAPHS: [&str; 3] = ["او", "بن", "در"];

/// Whether `d` shows the line is Turkish: a letter Arabic does not write,
/// or a Turkish closed-class word (بو, بویله) that is not also Arabic.
fn turkish_word(lex: &Lexicon, d: &Draft) -> bool {
    if !d.is_arabic_word() {
        return false;
    }
    if has_turkish_letter(&d.surface) {
        return true;
    }
    let key = pack_key(&d.surface);
    !ARABIC_HOMOGRAPHS.contains(&key.as_str()) && closed_class_turkish(lex, d)
}

/// Closed-class Turkish words that are also Persian words (که "that",
/// در "in", بر "on", او "he", نه "not", اگر "if", شو "become"), so they
/// say nothing about a Persian line.
const PERSIAN_HOMOGRAPHS: [&str; 31] = [
    "و",
    "نه",
    "که",
    "ده",
    "هر",
    "بن",
    "در",
    "هم",
    "آدم",
    "دین",
    "یعنی",
    "حتی",
    "فقط",
    "اکر",
    "چونکه",
    "سن",
    "علی",
    "الله",
    "قدر",
    "شی",
    "قلم",
    "بز",
    "بزم",
    "او",
    "بر",
    "دیو",
    "شو",
    "بو",
    "وار",
    "دیر",
    "کوره",
];

/// Whether `d` shows a Persian-looking line is Turkish: a Turkish
/// closed-class word (بویله, ایچون, دکل) that is not also Persian. Letters
/// say nothing here, since Persian writes پ, چ, ژ and گ.
fn turkish_word_in_persian(lex: &Lexicon, d: &Draft) -> bool {
    d.is_arabic_word()
        && !PERSIAN_HOMOGRAPHS.contains(&pack_key(&d.surface).as_str())
        && closed_class_turkish(lex, d)
}

/// `d` is an exact lexicon match with a Turkish closed-class record.
fn closed_class_turkish(lex: &Lexicon, d: &Draft) -> bool {
    lex.lookup(&d.surface).is_some_and(|(kind, records)| {
        kind == LexMatch::Exact
            && records
                .iter()
                .any(|r| r.origin == Origin::Tr && is_closed_class(lex, r))
    })
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Kind {
    Word,
    Number,
    Punct,
}

/// A token's place in the sentence: byte and UTF-16 bounds.
#[derive(Debug, Clone, Copy)]
struct Piece {
    kind: Kind,
    start: usize,
    end: usize,
    start16: u32,
    end16: u32,
}

fn is_digit(c: char) -> bool {
    c.is_ascii_digit()
        || ('\u{0660}'..='\u{0669}').contains(&c)
        || ('\u{06F0}'..='\u{06F9}').contains(&c)
}

/// Marks and joiners that belong to the word they sit in.
fn is_word_mark(c: char) -> bool {
    matches!(c,
        '\u{0610}'..='\u{061A}' | '\u{064B}'..='\u{065F}' | '\u{0670}'
        | '\u{06D6}'..='\u{06ED}' | '\u{0640}' | '\u{200C}' | '\u{200D}')
}

fn is_arabic_letter(c: char) -> bool {
    (('\u{0620}'..='\u{064A}').contains(&c)
        || ('\u{066E}'..='\u{06D3}').contains(&c)
        || ('\u{06FA}'..='\u{06FF}').contains(&c)
        || ('\u{0750}'..='\u{077F}').contains(&c)
        || ('\u{FB50}'..='\u{FDFF}').contains(&c)
        || ('\u{FE70}'..='\u{FEFF}').contains(&c))
        && c != '\u{0640}'
}

/// Direction marks and embeddings (LRM, RLM, LRE–RLO, LRI–PDI): copied text
/// from PDFs carries them; in the Latin layer they would turn the line.
fn is_bidi_control(c: char) -> bool {
    matches!(c, '\u{200E}' | '\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}')
}

/// Splits `text` into words, digit runs (with `٫` `٬` `/` between digits)
/// and single punctuation marks; whitespace and bidi controls separate and
/// are no token, nor is a run of marks without a letter (lone harakat,
/// tatweel, ZWNJ).
fn split(text: &str) -> Vec<Piece> {
    let chars: Vec<(usize, char)> = text.char_indices().collect();
    let mut offsets16 = Vec::with_capacity(chars.len() + 1);
    let mut u = 0u32;
    for &(_, c) in &chars {
        offsets16.push(u);
        u += c.len_utf16() as u32;
    }
    offsets16.push(u);
    let byte_at = |i: usize| chars.get(i).map_or(text.len(), |&(b, _)| b);
    let kind_of = |i: usize| -> Option<Kind> {
        let c = chars[i].1;
        if c.is_whitespace() || is_bidi_control(c) {
            None
        } else if is_digit(c) {
            Some(Kind::Number)
        } else if c.is_alphanumeric() || is_word_mark(c) {
            Some(Kind::Word)
        } else {
            Some(Kind::Punct)
        }
    };
    let mut out = Vec::new();
    let mut i = 0;
    while i < chars.len() {
        let Some(kind) = kind_of(i) else {
            i += 1;
            continue;
        };
        let mut j = i + 1;
        match kind {
            Kind::Punct => {}
            Kind::Word => {
                while j < chars.len() && kind_of(j) == Some(Kind::Word) {
                    j += 1;
                }
            }
            Kind::Number => loop {
                if j < chars.len() && kind_of(j) == Some(Kind::Number) {
                    j += 1;
                } else if j + 1 < chars.len()
                    && matches!(chars[j].1, '٫' | '٬' | '/')
                    && is_digit(chars[j + 1].1)
                {
                    j += 2;
                } else {
                    break;
                }
            },
        }
        if kind == Kind::Word
            && !chars[i..j]
                .iter()
                .any(|&(_, c)| c.is_alphanumeric() && !is_word_mark(c))
        {
            i = j;
            continue;
        }
        out.push(Piece {
            kind,
            start: byte_at(i),
            end: byte_at(j),
            start16: offsets16[i],
            end16: offsets16[j],
        });
        i = j;
    }
    out
}

fn ocr_level(spans: &[OcrWordSpan], p: &Piece) -> WordLevel {
    let rank = |l: WordLevel| match l {
        WordLevel::Ok => 0,
        WordLevel::Check => 1,
        WordLevel::Unreadable => 2,
    };
    spans
        .iter()
        .filter(|s| s.start < p.end16 && s.end > p.start16)
        .map(|s| s.level)
        .max_by_key(|&l| rank(l))
        .unwrap_or(WordLevel::Ok)
}

/// A candidate with what the level rule needs to know about it.
#[derive(Debug, Clone)]
struct Cand {
    c: OtaCandidate,
    unverified: bool,
    /// The pack gives evidence for the reading (see [`record_trusted`]);
    /// true for every candidate that does not come from a headword.
    trusted: bool,
    /// The reading comes from the closed-class list.
    closed: bool,
    /// Place of the reading in its record's reading list.
    reading: usize,
}

fn plain(text: String, score: f32) -> Cand {
    Cand {
        c: OtaCandidate {
            text,
            score,
            stem: None,
            suffixes: Vec::new(),
            lex_id: None,
        },
        unverified: false,
        trusted: true,
        closed: false,
        reading: 0,
    }
}

fn record_cand(lex: &Lexicon, record: &LexRecord, k: usize, score: f32) -> Cand {
    let mut cand = plain(record.latin[k].clone(), score);
    cand.reading = k;
    cand.c.lex_id = lex.record_id(record);
    cand.unverified = record.unverified;
    cand.trusted = record_trusted(lex, record);
    cand.closed = is_closed_class(lex, record);
    cand
}

/// Whether a record comes from the closed-class list: hand-checked readings
/// of the most frequent function words.
pub(super) fn is_closed_class(lex: &Lexicon, record: &LexRecord) -> bool {
    record
        .source_ids
        .iter()
        .any(|&id| lex.source_name(id).starts_with(CLOSED_CLASS_SOURCE))
}

/// Whether one record alone may give an OK reading: it is on the
/// closed-class list or a frequency list counted it. A dictionary record
/// without either may stand for a homograph the pack lacks (بزم "bezm" for
/// "bizim"), so it is CHECK however few records the key has.
fn record_trusted(lex: &Lexicon, record: &LexRecord) -> bool {
    record.freq > 0 || is_closed_class(lex, record)
}

/// A Latin reading written with a capital: a name, or a common word a
/// source capitalised (آی "Ay"). The pack does not tell the two apart.
fn capitalised(text: &str) -> bool {
    text.chars().next().is_some_and(char::is_uppercase)
}

/// Lower case by Turkish rules (I → ı, İ → i).
pub(super) fn turkish_lower(text: &str) -> String {
    text.chars()
        .flat_map(|c| match c {
            'I' => vec!['ı'],
            'İ' => vec!['i'],
            c => c.to_lowercase().collect(),
        })
        .collect()
}

/// Facts the izafet pass needs about a headword token.
#[derive(Debug, Clone, Copy)]
struct HeadInfo {
    origin: Origin,
    harmony: Harmony,
    /// The key ends in a consonant letter, where the izafet vowel is not written.
    unwritten_ending: bool,
}

struct Draft {
    piece: Piece,
    surface: String,
    form: String,
    cands: Vec<Cand>,
    source: OtaSource,
    level: OtaLevel,
    ocr: WordLevel,
    assigned: bool,
    head: Option<HeadInfo>,
    /// The closed-class list gives the word two or more readings (بن ben,
    /// bin): CHECK unless a context pass settles it.
    ambiguous: bool,
    /// Level of an [`Draft::ambiguous`] word once the context settles which
    /// reading it is.
    settled: OtaLevel,
}

impl Draft {
    fn new(text: &str, piece: &Piece, ocr: WordLevel) -> Draft {
        let surface = text[piece.start..piece.end].to_string();
        let form = match piece.kind {
            Kind::Word => key_form(&fold_presentation_forms(&surface)),
            _ => surface.clone(),
        };
        Draft {
            piece: *piece,
            surface,
            form,
            cands: Vec::new(),
            source: OtaSource::Rule,
            level: OtaLevel::Guess,
            ocr,
            assigned: false,
            head: None,
            ambiguous: false,
            settled: OtaLevel::Guess,
        }
    }

    fn set(&mut self, source: OtaSource, level: OtaLevel, cands: Vec<Cand>) {
        self.source = source;
        self.level = level;
        self.cands = cands;
        self.assigned = true;
    }

    fn is_arabic_word(&self) -> bool {
        self.piece.kind == Kind::Word && self.surface.chars().any(is_arabic_letter)
    }

    fn into_token(self, index: usize) -> OtaToken {
        let mut level = self.level;
        if self.ocr != WordLevel::Ok {
            level = level.max(OtaLevel::Check);
        }
        let mut latin: Vec<OtaCandidate> = self
            .cands
            .into_iter()
            .take(MAX_CANDIDATES)
            .map(|c| c.c)
            .collect();
        let total: f32 = latin.iter().map(|c| c.score).sum();
        if total > 0.0 {
            for c in &mut latin {
                c.score /= total;
            }
        }
        OtaToken {
            index: index as u32,
            src_start: self.piece.start16,
            src_end: self.piece.end16,
            form: self.form,
            latin,
            chosen: 0,
            source: self.source,
            level,
            ocr_level: self.ocr,
        }
    }
}

/// Reads every token outside a quotation, layer by layer.
fn read_words(lex: &Lexicon, user: &UserLexicon, drafts: &mut [Draft]) {
    for d in drafts.iter_mut() {
        match d.piece.kind {
            Kind::Number => {
                let text = latin_number(&d.surface);
                d.set(OtaSource::Number, OtaLevel::Ok, vec![plain(text, 1.0)]);
            }
            Kind::Punct => {
                let text = latin_punct(&d.surface);
                d.set(OtaSource::Punct, OtaLevel::Ok, vec![plain(text, 1.0)]);
            }
            Kind::Word if d.ocr == WordLevel::Unreadable => {
                // No reading is made up for a word the recognizer could not read.
                d.set(OtaSource::Rule, OtaLevel::Check, Vec::new());
            }
            Kind::Word if !d.is_arabic_word() => {
                let surface = d.surface.clone();
                d.set(OtaSource::Quote, OtaLevel::Ok, vec![plain(surface, 1.0)]);
            }
            Kind::Word => {
                if let Some(latin) = user
                    .get(&pack_key(&d.surface))
                    .and_then(|e| e.latin.clone())
                    && !latin.trim().is_empty()
                {
                    d.set(OtaSource::User, OtaLevel::Ok, vec![plain(latin, 1.0)]);
                }
            }
        }
    }
    let mut i = 0;
    // End of the current run of unassigned words, found once per run.
    let mut run_end = 0;
    while i < drafts.len() {
        if drafts[i].assigned {
            i += 1;
            continue;
        }
        if run_end <= i {
            run_end = (i..drafts.len())
                .find(|&j| drafts[j].assigned)
                .unwrap_or(drafts.len());
        }
        let forms: Vec<&str> = drafts[i..run_end.min(i + MAX_PHRASE_WORDS)]
            .iter()
            .map(|d| d.surface.as_str())
            .collect();
        if let Some((n, records)) = lex.phrase(&forms) {
            if !read_phrase(lex, &mut drafts[i..i + n], records) {
                // The pack names a phrase here but gives no reading that
                // splits over its words: each word is read on its own.
                for d in &mut drafts[i..i + n] {
                    read_word(lex, d);
                    d.level = d.level.max(OtaLevel::Check);
                }
            }
            i += n;
            continue;
        }
        read_word(lex, &mut drafts[i]);
        i += 1;
    }
}

/// Space-separated parts of a phrase reading, a part that starts with a
/// hyphen joined to the part before it ("aksâ -yı şark" → "aksâ-yı",
/// "şark").
fn phrase_parts(reading: &str) -> Vec<String> {
    let mut parts: Vec<String> = Vec::new();
    for part in reading.split_whitespace() {
        match parts.last_mut() {
            Some(last) if part.starts_with('-') => last.push_str(part),
            _ => parts.push(part.to_string()),
        }
    }
    parts
}

/// Spreads a fixed phrase's readings over its words: the reading's i-th
/// part ([`phrase_parts`]) goes to the i-th word. A record whose reading
/// has another part count is left out; when every record is, nothing is
/// set and `false` is returned. The words are CHECK when the best record
/// has no evidence ([`record_trusted`]).
fn read_phrase(lex: &Lexicon, words: &mut [Draft], records: &[LexRecord]) -> bool {
    let n = words.len();
    let split: Vec<(&LexRecord, Vec<String>)> = records
        .iter()
        .map(|r| (r, phrase_parts(&r.latin[0])))
        .filter(|(_, parts)| parts.len() == n)
        .collect();
    if split.is_empty() {
        return false;
    }
    let kept: Vec<&LexRecord> = split.iter().map(|(r, _)| *r).collect();
    let shares = shares(&kept);
    let level = lexicon_level(&shares, false);
    let mut per_word: Vec<Vec<Cand>> = vec![Vec::new(); n];
    for ((record, parts), share) in split.iter().zip(&shares) {
        for (k, list) in per_word.iter_mut().enumerate() {
            let mut cand = plain(parts[k].clone(), *share);
            cand.c.lex_id = lex.record_id(record);
            cand.unverified = record.unverified;
            cand.trusted = record_trusted(lex, record);
            cand.closed = is_closed_class(lex, record);
            list.push(cand);
        }
    }
    for (d, cands) in words.iter_mut().zip(per_word) {
        let cands = merge(cands);
        let level = level.max(chosen_cap(&cands));
        d.set(OtaSource::Lexicon, level, cands);
    }
    true
}

fn read_word(lex: &Lexicon, d: &mut Draft) {
    let mask = gaf_mask(&d.surface);
    if let Some((kind, records)) = lex.lookup(&d.surface) {
        let mut records = fitting(records, mask);
        let key = pack_key(&d.surface);
        // Found without its izafet ending (دهای → دها): only an Arabic,
        // Persian or mixed word takes the Persian izafet, so when the stem
        // has such a record the Turkish ones (the closed-class daha) give
        // way, and the readings show the ending ("dehâ-yı").
        let foreign = |r: &&LexRecord| matches!(r.origin, Origin::Ar | Origin::Fa | Origin::Mix);
        let izafet = kind == LexMatch::Fallback
            && izafet_stem(&key)
                .is_some_and(|stem| lex.lookup(stem).is_some_and(|(k, _)| k == LexMatch::Exact))
            && records.iter().any(foreign);
        if izafet {
            records.retain(foreign);
        }
        if !records.is_empty() {
            let shares = shares(&records);
            let mut cands = Vec::new();
            for (record, share) in records.iter().zip(&shares) {
                for k in 0..record.latin.len() {
                    let score = if k == 0 { *share } else { 0.0 };
                    let mut cand = record_cand(lex, record, k, score);
                    if izafet {
                        cand.c.text = izafet_text(&cand.c.text, record.harmony);
                    }
                    cands.push(cand);
                }
            }
            let mut cands = merge(cands);
            if izafet {
                // The plain reading stays on offer: the ی may be no izafet.
                let mut plain_cand = cands[0].clone();
                plain_cand.c.text = records[0].latin[0].clone();
                plain_cand.c.score = 0.0;
                cands.push(plain_cand);
            }
            let ambiguous = records.iter().filter(|r| is_closed_class(lex, r)).count() > 1;
            let mut settled = chosen_cap(&cands);
            let mut level =
                lexicon_level(&cands.iter().map(|c| c.c.score).collect::<Vec<_>>(), false)
                    .max(settled);
            if ambiguous {
                level = level.max(OtaLevel::Check);
            }
            if cands.first().is_some_and(|c| capitalised(&c.c.text)) {
                level = level.max(OtaLevel::Check);
                settled = settled.max(OtaLevel::Check);
                let lower = turkish_lower(&cands[0].c.text);
                if !cands.iter().any(|c| c.c.text == lower) {
                    let mut twin = cands[0].clone();
                    twin.c.text = lower;
                    twin.c.score = 0.0;
                    cands.push(twin);
                }
            }
            if kind == LexMatch::Fallback {
                // A respelled key may belong to another word.
                level = level.max(OtaLevel::Check);
                settled = settled.max(OtaLevel::Check);
            } else {
                let best = records[0];
                d.head = Some(HeadInfo {
                    origin: best.origin,
                    harmony: best.harmony,
                    unwritten_ending: !key.ends_with(['ا', 'آ', 'و', 'ی', 'ه', 'ئ', 'ء']),
                });
            }
            d.set(OtaSource::Lexicon, level, cands);
            d.ambiguous = ambiguous;
            d.settled = settled;
            return;
        }
    }
    let key = pack_key(&d.surface);
    let found = analyses(lex, &key, &gaf_letters(&d.surface));
    if !found.is_empty() {
        let mut texts: Vec<&Analysis> = Vec::new();
        for a in &found {
            if !texts.iter().any(|t| t.text == a.text) {
                texts.push(a);
            }
        }
        let ok = texts.len() == 1
            && texts[0].stem_level == OtaLevel::Ok
            && !texts[0].one_letter
            && !texts[0].doubtful;
        let short = texts[0].stem_letters <= SHORT_STEM_LETTERS
            || (texts[0].stem_letters == SHORT_STEM_LETTERS + 1 && texts[0].one_letter);
        if !ok && short && capitalised(&texts[0].stem) {
            // A short name stem with a suffix (علیم "Ali'm") is a guess: the
            // letter reading leads and the analyses stay as options.
            if let Some(rule) = rule_readings(&d.surface).into_iter().next() {
                let mut cands = vec![plain(rule.clone(), 1.0)];
                for a in texts
                    .iter()
                    .filter(|a| a.text != rule)
                    .take(MAX_CANDIDATES - 1)
                {
                    cands.push(Cand {
                        c: OtaCandidate {
                            text: a.text.clone(),
                            score: 0.0,
                            stem: Some(a.stem.clone()),
                            suffixes: a.suffixes.clone(),
                            lex_id: a.lex_id,
                        },
                        unverified: false,
                        trusted: true,
                        closed: false,
                        reading: 0,
                    });
                }
                d.set(OtaSource::Rule, OtaLevel::Guess, cands);
                return;
            }
        }
        let all: Vec<String> = texts.iter().map(|a| a.text.clone()).collect();
        let rule = (!ok)
            .then(|| rule_readings(&d.surface).into_iter().next())
            .flatten();
        let (keep, rule) = morph_keep(&all, rule);
        texts.truncate(keep);
        let share = 1.0 / texts.len() as f32;
        let mut cands: Vec<Cand> = texts
            .iter()
            .map(|a| Cand {
                c: OtaCandidate {
                    text: a.text.clone(),
                    score: share,
                    stem: Some(a.stem.clone()),
                    suffixes: a.suffixes.clone(),
                    lex_id: a.lex_id,
                },
                unverified: false,
                trusted: true,
                closed: false,
                reading: 0,
            })
            .collect();
        if let Some(rule) = rule {
            cands.push(plain(rule, 0.0));
        }
        let level = if ok { OtaLevel::Ok } else { OtaLevel::Check };
        d.set(OtaSource::Morph, level, cands);
        return;
    }
    let readings = rule_readings(&d.surface);
    let share = 1.0 / readings.len().max(1) as f32;
    let cands = readings.into_iter().map(|r| plain(r, share)).collect();
    d.set(OtaSource::Rule, OtaLevel::Guess, cands);
}

/// How many of the distinct analysis readings `texts` a word keeps, and the
/// letter-rule reading `rule` (offered when the analysis is not OK, in case
/// the stem is the wrong word) still to append after them.
/// A rule reading already among the first [`MAX_CANDIDATES`] readings is
/// not added again and takes no slot.
fn morph_keep(texts: &[String], rule: Option<String>) -> (usize, Option<String>) {
    let all = MAX_CANDIDATES.min(texts.len());
    match rule.filter(|r| !texts[..all].contains(r)) {
        Some(rule) => ((MAX_CANDIDATES - 1).min(texts.len()), Some(rule)),
        None => (all, None),
    }
}

/// Records whose headword fits the word's `گ` letters; a printed `گ` never
/// matches a `ک` headword.
fn fitting(records: &[LexRecord], mask: u8) -> Vec<&LexRecord> {
    records.iter().filter(|r| r.fits_gaf(mask)).collect()
}

/// `freq_i / Σ freq`; equal shares when every frequency is zero.
fn shares<R: std::borrow::Borrow<LexRecord>>(records: &[R]) -> Vec<f32> {
    let total: f64 = records.iter().map(|r| f64::from(r.borrow().freq)).sum();
    records
        .iter()
        .map(|r| {
            if total > 0.0 {
                (f64::from(r.borrow().freq) / total) as f32
            } else {
                1.0 / records.len() as f32
            }
        })
        .collect()
}

/// OK for a single candidate or a best share of at least [`OK_SHARE`],
/// CHECK otherwise or when `unverified`.
fn lexicon_level(scores: &[f32], unverified: bool) -> OtaLevel {
    let live = scores.iter().filter(|&&s| s > 0.0).count();
    let best = scores.iter().copied().fold(0.0f32, f32::max);
    if unverified || (live > 1 && best < OK_SHARE) {
        OtaLevel::Check
    } else {
        OtaLevel::Ok
    }
}

/// CHECK when the best candidate's record is marked unverified or has no
/// evidence ([`record_trusted`]).
fn chosen_cap(cands: &[Cand]) -> OtaLevel {
    if cands.first().is_some_and(|c| c.unverified || !c.trusted) {
        OtaLevel::Check
    } else {
        OtaLevel::Ok
    }
}

/// Joins candidates with the same text (adding their scores, keeping the
/// first one's record), then sorts by score, best first; ties keep pack
/// order.
fn merge(cands: Vec<Cand>) -> Vec<Cand> {
    let mut out: Vec<Cand> = Vec::new();
    for c in cands {
        if let Some(seen) = out.iter_mut().find(|o| o.c.text == c.c.text) {
            seen.c.score += c.c.score;
            seen.unverified &= c.unverified;
            seen.trusted |= c.trusted;
            seen.closed |= c.closed;
        } else {
            out.push(c);
        }
    }
    out.sort_by(|a, b| b.c.score.total_cmp(&a.c.score));
    out
}

/// Arabic particles a maxim may hold although the pack reads them.
const ARABIC_PARTICLES: [&str; 10] = ["و", "لا", "فی", "من", "علی", "الی", "عن", "ما", "ان", "ثم"];

/// Endings of Turkish verbs, copula and plural (-dı, -mış, -dır, -lar).
const TURKISH_ENDINGS: [&str; 4] = ["دی", "مش", "در", "لر"];

/// A short line of Arabic words no layer could read apart from Arabic
/// particles, with an Arabic mark (the article ال, tanwin, ة or the
/// negation لا): a maxim such as the Mecelle's "الامور بمقاصدها" or
/// "لا ضرر و لا ضرار", which is quoted, not read by letter rules. A word
/// with a letter Arabic does not write or a Turkish ending makes the line
/// Ottoman (الحاصل مسئله حل اولندی).
fn arabic_maxim(lex: &Lexicon, drafts: &[Draft]) -> bool {
    let words: Vec<&Draft> = drafts
        .iter()
        .filter(|d| d.piece.kind == Kind::Word)
        .collect();
    let particle = |d: &Draft| ARABIC_PARTICLES.contains(&d.form.as_str());
    let arabic_mark = |d: &Draft| {
        let key: Vec<char> = d.form.chars().collect();
        (key.len() >= 4 && key[0] == 'ا' && key[1] == 'ل')
            || d.form == "لا"
            || d.surface
                .chars()
                .any(|c| matches!(c, '\u{064B}'..='\u{064D}' | 'ة'))
    };
    let turkish = |d: &Draft| {
        turkish_word(lex, d)
            || (d.form.chars().count() > 2 && TURKISH_ENDINGS.iter().any(|e| d.form.ends_with(e)))
    };
    (2..=MAX_MAXIM_WORDS).contains(&words.len())
        && words.iter().all(|d| {
            d.is_arabic_word()
                && d.ocr != WordLevel::Unreadable
                && (d.source == OtaSource::Rule || particle(d))
                && !turkish(d)
        })
        && words.iter().any(|d| d.source == OtaSource::Rule)
        && words.iter().any(|d| arabic_mark(d))
}

/// Consonant frame of a short suffix-like reading: vowels as one class,
/// t/d and ç/c alike. `None` for a reading longer than four letters.
fn enclitic_frame(text: &str) -> Option<String> {
    if text.chars().count() > 4 {
        return None;
    }
    Some(
        text.chars()
            .map(|c| match c {
                c if is_latin_vowel(c) => 'V',
                't' => 'd',
                'ç' => 'c',
                c => c,
            })
            .collect(),
    )
}

/// The reading a context pass sees for `drafts[i]`, with its harmony mark
/// and whether it is settled (OK or the user's): the user's Latin override
/// when there is one, else the best candidate.
fn context_reading(
    drafts: &[Draft],
    i: usize,
    latin_over: &BTreeMap<usize, String>,
) -> Option<(String, Harmony, bool)> {
    if let Some(text) = latin_over.get(&i) {
        return Some((text.clone(), Harmony::Unknown, true));
    }
    let d = &drafts[i];
    let harmony = d.head.map_or(Harmony::Unknown, |h| h.harmony);
    d.cands
        .first()
        .map(|c| (c.c.text.clone(), harmony, d.level == OtaLevel::Ok))
}

/// A closed-class word whose readings differ only by a harmonic vowel
/// (ده "de, da", the copula در "dır, dir, dur, dür") takes the vowel of the word before
/// it (the user's override of that word when there is one): of its
/// readings with the wide or narrow vowel that the previous reading's last
/// vowel calls for, the one listed first in the record takes the chosen
/// place (the top candidate's when that is a vowel variant too, else the
/// first closed-class candidate's) and trades scores with it. After a word
/// that is not OK, or that has no reading, the vowel is uncertain: CHECK.
fn harmonize_enclitics(drafts: &mut [Draft], latin_over: &BTreeMap<usize, String>) {
    for i in 1..drafts.len() {
        if drafts[i].source != OtaSource::Lexicon || drafts[i - 1].piece.kind != Kind::Word {
            continue;
        }
        let prev = context_reading(drafts, i - 1, latin_over);
        let d = &mut drafts[i];
        if d.ambiguous {
            // Two closed-class rows are two words (daha, dehâ), not the
            // vowel variants of one.
            continue;
        }
        let closed: Vec<usize> = (0..d.cands.len()).filter(|&k| d.cands[k].closed).collect();
        let Some(frame) = closed
            .first()
            .and_then(|&k| enclitic_frame(&d.cands[k].c.text))
        else {
            continue;
        };
        let same_frame = |d: &Draft, k: usize| {
            enclitic_frame(&d.cands[k].c.text).as_deref() == Some(frame.as_str())
        };
        // Harmony pairs have a back and a front variant (de/da); bir/ber
        // and ben/bin are different words, which other passes decide.
        let vowels: Vec<char> = closed
            .iter()
            .filter_map(|&k| d.cands[k].c.text.chars().find(|&c| is_latin_vowel(c)))
            .collect();
        let harmonic = vowels.iter().any(|v| "aıou".contains(*v))
            && vowels.iter().any(|v| "eiöü".contains(*v));
        if closed.len() < 2 || !harmonic || !closed.iter().all(|&k| same_frame(d, k)) {
            continue;
        }
        let Some((prev_text, harmony, settled)) = prev else {
            d.level = d.level.max(OtaLevel::Check);
            continue;
        };
        let vowel = Vowel::of(&prev_text, harmony);
        let wanted = [vowel.wide(), vowel.narrow()];
        let Some(pick) = closed
            .iter()
            .copied()
            .filter(|&k| {
                d.cands[k]
                    .c
                    .text
                    .chars()
                    .find(|&c| is_latin_vowel(c))
                    .is_some_and(|v| wanted.contains(&v))
            })
            .min_by_key(|&k| d.cands[k].reading)
        else {
            continue;
        };
        let target = if same_frame(d, 0) { 0 } else { closed[0] };
        if pick != target {
            let score = d.cands[target].c.score;
            d.cands[target].c.score = d.cands[pick].c.score;
            let mut picked = d.cands.remove(pick);
            picked.c.score = score;
            d.cands.insert(target, picked);
        }
        if !settled {
            d.level = d.level.max(OtaLevel::Check);
        }
    }
}

/// Words after which بر is the Persian preposition "ber", not "bir"
/// (bermûceb, ber vech-i âtî, berkarar, bertaraf, berbâd, ber-hilâf, ber-akis),
/// as pack keys.
const BER_BEFORE: [&str; 7] = ["موجب", "وجه", "قرار", "طرف", "باد", "خلاف", "عکس"];

/// Words after which علی is the preposition "alâ" (alâ zâlik, alâ hilâf,
/// alâ hidde), as pack keys; a word with the article ال counts too.
const ALA_BEFORE: [&str; 6] = ["ذلک", "هذا", "خلاف", "حده", "وجه", "ما"];

/// Words after which bare اول is "evvel", as pack keys: time words (iki gün
/// evvel, yarım saat evvel, biraz evvel, also written with بر: برکون), en
/// (en evvel) and chapter words (fasl-ı evvel, bâb-ı evvel).
const EVVEL_AFTER: [&str; 15] = [
    "کون",
    "ساعت",
    "سنه",
    "هفته",
    "آی",
    "ییل",
    "دقیقه",
    "زمان",
    "مدت",
    "براز",
    "چوق",
    "اک",
    "الک",
    "فصل",
    "باب",
];

/// Whether bare اول between `prev` and `next` (pack keys) is "evvel": after
/// an ablative (bundan evvel, vaktinden evvel), after an [`EVVEL_AFTER`]
/// word, or before امرده (evvel emirde). Elsewhere it is the demonstrative
/// "ol" (ol kimse, ol mal).
fn evvel_context(prev: Option<&str>, next: Option<&str>) -> bool {
    let after = prev.is_some_and(|p| {
        (p.chars().count() >= 3 && (p.ends_with("دن") || p.ends_with("تن")))
            || EVVEL_AFTER.contains(&p)
            || p.strip_prefix("بر")
                .is_some_and(|u| EVVEL_AFTER.contains(&u))
    });
    after || next == Some("امرده")
}

/// Moves the candidate with `text` to the chosen place, trading scores
/// with the candidate there; the token becomes CHECK. Nothing moves when
/// no candidate has `text`.
fn prefer(d: &mut Draft, text: &str) {
    let Some(k) = d.cands.iter().position(|c| c.c.text == text) else {
        return;
    };
    if k != 0 {
        let score = d.cands[0].c.score;
        d.cands[0].c.score = d.cands[k].c.score;
        let mut picked = d.cands.remove(k);
        picked.c.score = score;
        d.cands.insert(0, picked);
    }
    d.level = d.level.max(OtaLevel::Check);
}

/// Moves the candidate with `text` to the chosen place, trading scores
/// with the candidate there, and gives an [`Draft::ambiguous`] word the
/// level it has once its reading is known. Nothing changes when no
/// candidate has `text`.
fn settle(d: &mut Draft, text: &str) {
    if !d.ambiguous || !d.cands.iter().any(|c| c.c.text == text) {
        return;
    }
    let level = d.settled;
    prefer(d, text);
    d.level = level;
}

/// Whether `d` is a Turkish word in lower case: a headword of Turkish origin
/// with one reading on the closed-class list or a Turkish dictionary
/// reading. بن "bin" and بر "ber" only stand before an Arabic or Persian
/// word (a name, mûceb, karar), so such a word after them rules those out.
fn turkish_neighbour(d: &Draft) -> bool {
    d.piece.kind == Kind::Word
        && d.source == OtaSource::Lexicon
        && !d.ambiguous
        && d.head.is_some_and(|h| h.origin == Origin::Tr)
        && d.cands.first().is_some_and(|c| !capitalised(&c.c.text))
}

/// Whether `d` carries the Arabic article ال: its key starts with ال and
/// either the word is a headword of Arabic or Persian origin (الحاصل) or
/// what follows the article is one (ال + خصوص). A Turkish word that starts
/// with the letters ال (الوب alup, التی altı) is neither.
fn arabic_article(lex: &Lexicon, d: &Draft) -> bool {
    let key = pack_key(&d.surface);
    let Some(rest) = key
        .strip_prefix("ال")
        .filter(|r| r.chars().nth(1).is_some())
    else {
        return false;
    };
    let foreign = |o: Origin| matches!(o, Origin::Ar | Origin::Fa | Origin::Mix);
    (d.source == OtaSource::Lexicon && d.head.is_some_and(|h| foreign(h.origin)))
        || lex.lookup(rest).is_some_and(|(kind, records)| {
            kind == LexMatch::Exact && records.iter().any(|r| foreign(r.origin))
        })
}

/// Whether `d` looks like part of a name: a pack headword of Arabic or
/// Persian origin, or one read with a capital. A word only the letter rules
/// read does not count; in a noisy text layer most of them are fragments.
fn name_side(d: &Draft) -> bool {
    d.piece.kind == Kind::Word
        && d.source == OtaSource::Lexicon
        && (d.head.is_some_and(|h| h.origin != Origin::Tr)
            || d.cands.first().is_some_and(|c| capitalised(&c.c.text)))
}

/// Closed-class homographs whose reading the next or previous word decides
/// (each only when the pack lists both readings for the word):
/// - بن "bin" (son of) between two name-like words ([`name_side`]),
///   "Ömer bin Hattâb"; before a name-like word it stays "ben" but CHECK;
///   before a Turkish word ([`turkish_neighbour`]) it is "ben", settled.
/// - بر "ber" before [`BER_BEFORE`] (bermûceb, ber vech-i âtî); before a
///   Turkish word it is "bir", settled.
/// - علی "alâ" after بناء (binâen alâ), before a word with the Arabic
///   article ([`arabic_article`], alâ'l-husûs) or before [`ALA_BEFORE`]
///   (alâ zâlik); else the name "Ali" (Ali Bey, Ali'nin).
///
/// Every other choice here, and every [`Draft::ambiguous`] word no rule
/// settles, stays CHECK with all its readings on offer.
fn mark_context_homographs(lex: &Lexicon, drafts: &mut [Draft]) {
    for i in 0..drafts.len() {
        if drafts[i].source != OtaSource::Lexicon {
            continue;
        }
        let next = drafts.get(i + 1).filter(|d| d.piece.kind == Kind::Word);
        let prev = i
            .checked_sub(1)
            .map(|p| &drafts[p])
            .filter(|d| d.piece.kind == Kind::Word);
        let key = pack_key(&drafts[i].surface);
        let next_key = next.map(|d| pack_key(&d.surface));
        let settled = match key.as_str() {
            "بن" if next.is_some_and(turkish_neighbour) => Some("ben"),
            "بر" if next.is_some_and(turkish_neighbour) => Some("bir"),
            _ => None,
        };
        if let Some(text) = settled {
            settle(&mut drafts[i], text);
            continue;
        }
        let want = match key.as_str() {
            "بن" if next.is_some_and(name_side) => Some(if prev.is_some_and(name_side) {
                "bin"
            } else {
                "ben"
            }),
            "بر" if next_key.as_deref().is_some_and(|k| BER_BEFORE.contains(&k)) => Some("ber"),
            "اول"
                if evvel_context(
                    prev.map(|d| pack_key(&d.surface)).as_deref(),
                    next_key.as_deref(),
                ) =>
            {
                Some("evvel")
            }
            "علی" => {
                let after_bina = prev.is_some_and(|d| pack_key(&d.surface).starts_with("بنا"));
                let ala_next = next.is_some_and(|d| arabic_article(lex, d))
                    || next_key.as_deref().is_some_and(|k| ALA_BEFORE.contains(&k));
                Some(if after_bina || ala_next {
                    "alâ"
                } else {
                    "Ali"
                })
            }
            _ => None,
        };
        if let Some(text) = want
            && drafts[i].cands.iter().any(|c| c.c.text == text)
        {
            prefer(&mut drafts[i], text);
        }
    }
}

/// Whether a word may stand on one side of a Persian atf vav: its headword
/// is not Turkish (Arabic, Persian, mixed or of unknown origin), or no layer
/// could read it.
fn atf_side(d: &Draft) -> bool {
    d.piece.kind == Kind::Word
        && d.is_arabic_word()
        && (d.source == OtaSource::Rule
            || d.ambiguous
            || d.head.is_some_and(|h| h.origin != Origin::Tr))
}

/// The conjunction و between two words that are not Turkish may be the
/// Persian atf vav "ü/u" (hayâl ü his, aşk u mahabbet) instead of "ve":
/// CHECK, with both atf readings after "ve", the one the previous word's
/// last vowel calls for first (back "u", front "ü"; "vu/vü" after a vowel,
/// nâme vü). Loans with a palatal ending (hayâl ü) break the vowel rule,
/// so the other vowel stays on offer.
fn mark_atf_vav(drafts: &mut [Draft], latin_over: &BTreeMap<usize, String>) {
    for i in 1..drafts.len().saturating_sub(1) {
        let d = &drafts[i];
        if d.form != "و"
            || d.source != OtaSource::Lexicon
            || d.cands.first().is_none_or(|c| c.c.text != "ve")
            || !atf_side(&drafts[i - 1])
            || !atf_side(&drafts[i + 1])
        {
            continue;
        }
        let Some((prev_text, harmony, _)) = context_reading(drafts, i - 1, latin_over) else {
            continue;
        };
        let back = Vowel::of(&prev_text, harmony).back;
        let glide = if prev_text.ends_with(is_latin_vowel) {
            "v"
        } else {
            ""
        };
        let vowels = if back { ["u", "ü"] } else { ["ü", "u"] };
        let d = &mut drafts[i];
        for (k, v) in vowels.iter().enumerate() {
            let atf = format!("{glide}{v}");
            if !d.cands.iter().any(|c| c.c.text == atf) {
                let mut twin = d.cands[0].clone();
                twin.c.text = atf;
                twin.c.score = 0.0;
                d.cands.insert(1 + k, twin);
            }
        }
        d.level = d.level.max(OtaLevel::Check);
    }
}

/// ایله "ile" is also "eyle", the imperative of eylemek (عفو ایله "afv
/// eyle"), which ends its line: there the reading is CHECK.
fn mark_line_end_eyle(drafts: &mut [Draft]) {
    let last_word = drafts.iter().rposition(|d| d.piece.kind == Kind::Word);
    if let Some(i) = last_word {
        let d = &mut drafts[i];
        if d.source == OtaSource::Lexicon && d.cands.iter().any(|c| c.c.text == "eyle") {
            d.level = d.level.max(OtaLevel::Check);
        }
    }
}

/// Offers the izafet ending on a headword followed by another headword when
/// both come from Arabic, Persian or a mix and the first ends in a consonant
/// letter: every reading gets an "-ı/-i/-u/-ü" twin scored
/// [`IZAFET_FACTOR`] times its own, then the scores are shared out again.
/// The plain reading stays first; the token becomes CHECK.
fn add_izafet(drafts: &mut [Draft]) {
    let foreign = |o: Origin| matches!(o, Origin::Ar | Origin::Fa | Origin::Mix);
    for i in 0..drafts.len().saturating_sub(1) {
        let (Some(a), Some(b)) = (drafts[i].head, drafts[i + 1].head) else {
            continue;
        };
        if drafts[i].source != OtaSource::Lexicon
            || drafts[i + 1].source != OtaSource::Lexicon
            || !foreign(a.origin)
            || !foreign(b.origin)
            || !a.unwritten_ending
        {
            continue;
        }
        let d = &mut drafts[i];
        let mut cands = d.cands.clone();
        for c in &d.cands {
            let mut twin = c.clone();
            twin.c.text = izafet_text(&c.c.text, a.harmony);
            twin.c.score *= IZAFET_FACTOR;
            cands.push(twin);
        }
        let total: f32 = cands.iter().map(|c| c.c.score).sum();
        if total > 0.0 {
            for c in &mut cands {
                c.c.score /= total;
            }
        }
        d.cands = merge(cands);
        d.level = d.level.max(OtaLevel::Check);
    }
}

fn izafet_text(reading: &str, harmony: Harmony) -> String {
    let vowel = Vowel::of(reading, harmony);
    let buffer = if reading.ends_with(is_latin_vowel) {
        "y"
    } else {
        ""
    };
    format!("{reading}-{buffer}{}", vowel.narrow())
}

/// Vowel class that decides suffix vowels: front/back and rounded or not.
#[derive(Debug, Clone, Copy)]
pub(super) struct Vowel {
    back: bool,
    round: bool,
}

impl Vowel {
    /// From the last vowel of `latin`; a record's back/front mark wins over
    /// the letters (Arabic loans such as saat, hayal take front suffixes).
    pub(super) fn of(latin: &str, harmony: Harmony) -> Vowel {
        let last = latin.chars().rev().find(|&c| is_latin_vowel(c));
        let (back, round) = match last.map(|c| c.to_lowercase().next().unwrap_or(c)) {
            Some('a' | 'â' | 'ı') => (true, false),
            Some('o' | 'u' | 'û') => (true, true),
            Some('ö' | 'ü') => (false, true),
            _ => (false, false),
        };
        let back = match harmony {
            Harmony::Back => true,
            Harmony::Front => false,
            Harmony::Unknown => back,
        };
        Vowel { back, round }
    }

    fn wide(self) -> char {
        if self.back { 'a' } else { 'e' }
    }

    fn narrow(self) -> char {
        match (self.back, self.round) {
            (true, false) => 'ı',
            (false, false) => 'i',
            (true, true) => 'u',
            (false, true) => 'ü',
        }
    }
}

pub(super) fn is_latin_vowel(c: char) -> bool {
    matches!(
        c,
        'a' | 'e'
            | 'ı'
            | 'i'
            | 'o'
            | 'ö'
            | 'u'
            | 'ü'
            | 'â'
            | 'î'
            | 'û'
            | 'A'
            | 'E'
            | 'I'
            | 'İ'
            | 'O'
            | 'Ö'
            | 'U'
            | 'Ü'
            | 'Â'
            | 'Î'
            | 'Û'
    )
}

/// One stem + suffix reading of a word.
#[derive(Debug, Clone)]
pub(super) struct Analysis<'a> {
    stem_letters: usize,
    stem_freq: u16,
    pub(super) text: String,
    stem: String,
    suffixes: Vec<String>,
    pub(super) lex_id: Option<u32>,
    /// The suffix table rows of `suffixes`, in order.
    pub(super) chain: Vec<&'a Suffix>,
    stem_level: OtaLevel,
    /// The whole chain is one suffix of one letter (ی, ه, م, ڭ): the word may
    /// as well be a headword the pack lacks (nisbe -î, final -e), which is a
    /// second reading the analysis cannot see.
    one_letter: bool,
    /// The reading needs a look whatever else holds: a capitalised stem
    /// (name or not, joined with an apostrophe) or a stem ending in two
    /// consonants before a consonant suffix (şehr + de → şehirde?).
    doubtful: bool,
}

/// How an Arabic or Persian stem ending in two consonants is spoken before
/// a consonant suffix.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Coda {
    /// Turkish keeps the cluster: a sonorant before an obstruent (harf,
    /// dost's s+t, bülend) or s/ş/f/h before t/k (aşk, taht, behişt).
    Kept,
    /// Turkish breaks the cluster with a narrow vowel (şehr → şehir, hükm
    /// → hüküm, bahs → bahis, ilm → ilim).
    Vowel,
    /// A doubled consonant is spoken single (fenn → fen, hakk → hak).
    Geminate,
}

/// The coda class of `latin` when it ends in two consonant letters.
fn final_coda(latin: &str) -> Option<Coda> {
    let mut tail = latin.chars().rev();
    let (Some(last), Some(first)) = (tail.next(), tail.next()) else {
        return None;
    };
    let consonant = |c: char| c.is_alphabetic() && !is_latin_vowel(c);
    if !consonant(first) || !consonant(last) {
        return None;
    }
    let obstruent = |c: char| "bcçdfgğhjkpsştvz".contains(c);
    Some(if first == last {
        Coda::Geminate
    } else if ("rlny".contains(first) && obstruent(last))
        || ("sşfh".contains(first) && "tk".contains(last))
    {
        Coda::Kept
    } else {
        Coda::Vowel
    })
}

/// `latin` with the narrow vowel of its last vowel put before its last
/// letter: şehr → şehir, hükm → hüküm, ilm → ilim.
fn with_epenthesis(latin: &str, harmony: Harmony) -> String {
    let mut chars: Vec<char> = latin.chars().collect();
    let last = chars.pop().unwrap_or_default();
    let vowel = Vowel::of(latin, harmony).narrow();
    chars.push(vowel);
    chars.push(last);
    chars.into_iter().collect()
}

/// Every reading of `key` as a headword stem (at least
/// [`MIN_STEM_LETTERS`] letters, exact key only) followed by a chain of up
/// to [`MAX_SUFFIXES`] suffixes. A suffix may follow a suffix whose slot its
/// `after` list names, and the stem unless it is [`pronominal_n`]; an empty
/// list allows the stem only. `gaf`
/// flags the key letters printed as `گ`: a stem must fit them and a suffix
/// never covers one (its kaf letters are `ک` or `ڭ`). Sorted by longer
/// stem, then fewer suffixes, then stem frequency.
pub(super) fn analyses<'a>(lex: &'a Lexicon, key: &str, gaf: &[bool]) -> Vec<Analysis<'a>> {
    let letters: Vec<char> = key.chars().collect();
    if letters.len() > MAX_ANALYSED_LETTERS {
        return Vec::new();
    }
    let table: Vec<(Vec<char>, &Suffix)> = lex
        .suffixes()
        .iter()
        .map(|s| (pack_key(&s.arabic).chars().collect(), s))
        .filter(|(k, _): &(Vec<char>, &Suffix)| !k.is_empty())
        .collect();
    let mut out = Vec::new();
    'cuts: for cut in (MIN_STEM_LETTERS..letters.len()).rev() {
        let stem: String = letters[..cut].iter().collect();
        let Some((LexMatch::Exact, records)) = lex.lookup(&stem) else {
            continue;
        };
        if gaf.get(cut..).is_some_and(|rest| rest.contains(&true)) {
            continue;
        }
        let printed_stem: String = letters[..cut]
            .iter()
            .zip(gaf.iter().chain(std::iter::repeat(&false)))
            .map(|(&c, &g)| if g { '\u{06AF}' } else { c })
            .collect();
        let records = fitting(records, gaf_mask(&printed_stem));
        if records.is_empty() {
            continue;
        }
        let mut chains = Vec::new();
        suffix_chains(&letters[cut..], None, &table, &mut Vec::new(), &mut chains);
        if chains.is_empty() {
            continue;
        }
        let stem_shares = shares(&records);
        let stem_level = lexicon_level(&stem_shares, records[0].unverified);
        for record in &records {
            let stem_text = record.latin[0].clone();
            let level = if record_trusted(lex, record) {
                stem_level
            } else {
                OtaLevel::Check
            };
            for chain in &chains {
                for (stem_shown, joint, doubtful) in stem_forms(record, chain, &stem_text) {
                    if out.len() >= MAX_ANALYSES {
                        break 'cuts;
                    }
                    let mut vowel = Vowel::of(&stem_shown, record.harmony);
                    let mut text = stem_shown.clone();
                    text.push_str(joint);
                    let mut forms = Vec::new();
                    let mut fits = true;
                    for s in chain {
                        // The apostrophe joint is no sound: the first suffix
                        // follows the stem's last letter.
                        let before = if forms.is_empty() {
                            stem_shown.as_str()
                        } else {
                            text.as_str()
                        };
                        let form = pick_form(s, vowel, before);
                        fits &= joint_fits(s, &form, before);
                        text.push_str(&form);
                        if form.chars().any(is_latin_vowel) {
                            vowel = Vowel::of(&form, Harmony::Unknown);
                        }
                        forms.push(form);
                    }
                    if !fits {
                        continue;
                    }
                    out.push(Analysis {
                        stem_letters: cut,
                        stem_freq: record.freq,
                        text,
                        stem: stem_text.clone(),
                        suffixes: forms,
                        lex_id: lex.record_id(record),
                        chain: chain.clone(),
                        stem_level: level,
                        one_letter: chain.len() == 1 && chain[0].arabic.chars().count() == 1,
                        doubtful,
                    });
                }
            }
        }
    }
    out.sort_by(|a, b| {
        b.stem_letters
            .cmp(&a.stem_letters)
            .then(a.suffixes.len().cmp(&b.suffixes.len()))
            .then(b.stem_freq.cmp(&a.stem_freq))
    });
    out
}

/// How the stem is written before `chain`, best first, as (stem text,
/// joint before the first suffix, doubtful). A capitalised stem keeps its
/// capital and takes an apostrophe (Âdem'ler), with the lower-case word
/// (âdemler) as second reading. Before a consonant suffix an Arabic or
/// Persian stem ending in two consonants is spoken by its [`Coda`]: a
/// broken cluster takes the narrow vowel (şehirde), a doubled consonant
/// is spoken single (fenler), each with the written form second; a kept
/// cluster stays as written (aşkta, tahtlar). Any stem ending in two
/// consonants before a consonant suffix is doubtful.
fn stem_forms(
    record: &LexRecord,
    chain: &[&Suffix],
    stem: &str,
) -> Vec<(String, &'static str, bool)> {
    if capitalised(stem) {
        return vec![
            (stem.to_string(), "'", true),
            (turkish_lower(stem), "", true),
        ];
    }
    let consonant_suffix = chain.first().is_some_and(|s| {
        s.latin
            .first()
            .and_then(|f| f.chars().next())
            .is_some_and(|c| !is_latin_vowel(c))
    });
    let coda = if consonant_suffix {
        final_coda(stem)
    } else {
        None
    };
    let Some(coda) = coda else {
        return vec![(stem.to_string(), "", false)];
    };
    let written = (stem.to_string(), "", true);
    if !matches!(record.origin, Origin::Ar | Origin::Fa | Origin::Mix) {
        return vec![written];
    }
    match coda {
        Coda::Kept => vec![written],
        Coda::Vowel => vec![(with_epenthesis(stem, record.harmony), "", true), written],
        Coda::Geminate => {
            let mut single: Vec<char> = stem.chars().collect();
            single.pop();
            vec![(single.into_iter().collect(), "", true), written]
        }
    }
}

/// Whether `form` of `suffix` may follow `before` at a suffix joint. Turkish
/// lets no two vowels meet there (after a vowel the spelling shows a buffer
/// letter: سی, یی, نه), and a suffix whose every form starts with the
/// buffer y (یه, یی) follows a vowel only. The enclitics ایله and کی, which
/// keep their own vowel, are not suffixes in this sense.
fn joint_fits(suffix: &Suffix, form: &str, before: &str) -> bool {
    if suffix.harmony == SuffixHarmony::None {
        return true;
    }
    let after_vowel = before.chars().last().is_some_and(is_latin_vowel);
    if after_vowel {
        !form.chars().next().is_some_and(is_latin_vowel)
    } else {
        !suffix.latin.iter().all(|f| f.starts_with('y'))
    }
}

fn suffix_chains<'a>(
    rest: &[char],
    prev_slot: Option<u8>,
    table: &[(Vec<char>, &'a Suffix)],
    chain: &mut Vec<&'a Suffix>,
    out: &mut Vec<Vec<&'a Suffix>>,
) {
    if rest.is_empty() {
        out.push(chain.clone());
        return;
    }
    if chain.len() >= MAX_SUFFIXES || out.len() >= MAX_ANALYSES {
        return;
    }
    for (letters, suffix) in table {
        let allowed = match prev_slot {
            Some(p) => suffix.after.contains(&p),
            None => !pronominal_n(suffix),
        };
        if allowed && rest.starts_with(letters) {
            chain.push(suffix);
            suffix_chains(&rest[letters.len()..], Some(suffix.slot), table, chain, out);
            chain.pop();
        }
    }
}

/// A case suffix with the pronominal `n` (-na, -nı, -nda, -ndan, -nın) that
/// may follow a listed slot: Turkish puts that `n` only after a possessive,
/// never straight after a stem. Every other suffix with a non-empty `after`
/// list may follow the stem as well as the listed slots.
fn pronominal_n(suffix: &Suffix) -> bool {
    !suffix.after.is_empty() && suffix.latin.iter().all(|f| f.starts_with('n'))
}

/// The Latin form of `suffix` after `before`: the vowel class of the stem
/// or the previous suffix picks a/e (A2) or ı/i/u/ü (I4); after a vowel a
/// form without a leading vowel is preferred (-m, -n), after a consonant
/// one with it (-ım); after a voiceless consonant a t-/ç- form, otherwise
/// d-/c-.
pub(super) fn pick_form(suffix: &Suffix, vowel: Vowel, before: &str) -> String {
    let want = match suffix.harmony {
        SuffixHarmony::A2 => Some(vowel.wide()),
        SuffixHarmony::I4 => Some(vowel.narrow()),
        SuffixHarmony::None => None,
    };
    let mut forms: Vec<&String> = suffix
        .latin
        .iter()
        .filter(|f| match (want, f.chars().find(|&c| is_latin_vowel(c))) {
            (Some(w), Some(v)) => v == w,
            _ => true,
        })
        .collect();
    let starts_vowel = |f: &&String| f.chars().next().is_some_and(is_latin_vowel);
    let after_vowel = before.chars().last().is_some_and(is_latin_vowel);
    let preferred: Vec<&String> = forms
        .iter()
        .copied()
        .filter(|f| starts_vowel(f) != after_vowel)
        .collect();
    if !preferred.is_empty() {
        forms = preferred;
    }
    let voiceless = before
        .chars()
        .last()
        .is_some_and(|c| matches!(c, 'ç' | 'f' | 'h' | 'k' | 'p' | 's' | 'ş' | 't'));
    let voiced: Vec<&String> = forms
        .iter()
        .copied()
        .filter(|f| match f.chars().next() {
            Some('t' | 'ç') => voiceless,
            Some('d' | 'c') => !voiceless,
            _ => true,
        })
        .collect();
    if !voiced.is_empty() {
        forms = voiced;
    }
    forms.first().map_or_else(String::new, |f| (*f).clone())
}

/// Letter-rule readings, at most [`MAX_CANDIDATES`], distinct, in this
/// order: unwritten vowels as a/e, as ı/i, then both again with the second
/// reading of و (o/ö for u/ü) and ی (ı↔i). A word with any of ق ص ض ط ظ غ
/// خ takes back vowels, otherwise front ones.
fn rule_readings(word: &str) -> Vec<String> {
    let letters: Vec<char> = key_form(&fold_presentation_forms(word))
        .chars()
        .map(|c| match c {
            '\u{06C0}' | '\u{0629}' => 'ه',
            '\u{0623}' | '\u{0625}' | '\u{0671}' => 'ا',
            '\u{0763}' => 'ڭ',
            c => c,
        })
        .filter(|&c| is_arabic_letter(c))
        .collect();
    let back = letters
        .iter()
        .any(|c| matches!(c, 'ق' | 'ص' | 'ض' | 'ط' | 'ظ' | 'غ' | 'خ'));
    let mut out: Vec<String> = Vec::new();
    for (wide, second) in [(true, false), (false, false), (true, true), (false, true)] {
        let reading = rule_reading(&letters, back, wide, second);
        if !reading.is_empty() && !out.contains(&reading) {
            out.push(reading);
        }
    }
    if out.is_empty() {
        out.push(String::new());
    }
    out
}

fn rule_reading(letters: &[char], back: bool, wide: bool, second: bool) -> String {
    let inserted = match (wide, back) {
        (true, true) => 'a',
        (true, false) => 'e',
        (false, true) => 'ı',
        (false, false) => 'i',
    };
    let (u_vowel, o_vowel) = if back { ('u', 'o') } else { ('ü', 'ö') };
    let (i_vowel, i_other) = if back { ('ı', 'i') } else { ('i', 'ı') };
    let mut out = String::new();
    // Whether the last sound written is a consonant, so the next consonant
    // needs an unwritten vowel before it.
    let mut after_consonant = false;
    let mut after_vowel_letter = false;
    let last = letters.len().saturating_sub(1);
    for (i, &c) in letters.iter().enumerate() {
        let next = letters.get(i + 1).copied();
        let vowel = |out: &mut String, v: char| {
            out.push(v);
        };
        match c {
            'ا' | 'آ' => {
                if i == 0 && matches!(next, Some('و' | 'ی')) {
                    after_consonant = false;
                    after_vowel_letter = false;
                    continue;
                }
                vowel(&mut out, if i == 0 { inserted } else { 'a' });
                after_consonant = false;
                after_vowel_letter = true;
                continue;
            }
            'ع' if i == 0 => {
                vowel(&mut out, inserted);
                after_consonant = false;
                after_vowel_letter = true;
                continue;
            }
            'و' if i > 0 && !after_vowel_letter => {
                vowel(&mut out, if second { o_vowel } else { u_vowel });
                after_consonant = false;
                after_vowel_letter = true;
                continue;
            }
            'ی' if i > 0 && (!after_vowel_letter || i == last) => {
                vowel(&mut out, if second { i_other } else { i_vowel });
                after_consonant = false;
                after_vowel_letter = true;
                continue;
            }
            'ه' if i > 0 && i == last => {
                vowel(&mut out, if back { 'a' } else { 'e' });
                after_consonant = false;
                after_vowel_letter = true;
                continue;
            }
            'ء' if i == last => continue,
            _ => {}
        }
        let sound = match c {
            'ب' => "b",
            'پ' => "p",
            'ت' => "t",
            'ث' => "s",
            'ج' => "c",
            'چ' => "ç",
            'ح' | 'خ' | 'ه' => "h",
            'د' => "d",
            'ذ' | 'ز' | 'ض' | 'ظ' => "z",
            'ر' => "r",
            'ژ' => "j",
            'س' | 'ص' => "s",
            'ش' => "ş",
            'ط' => "t",
            'غ' if i == 0 => "g",
            'غ' => "ğ",
            'ف' => "f",
            'ق' | 'ک' => "k",
            'گ' => "g",
            'ڭ' => "n",
            'ل' => "l",
            'م' => "m",
            'ن' => "n",
            'و' | 'ۋ' => "v",
            'ی' => "y",
            'ع' | 'ء' | 'ئ' | 'ؤ' => "'",
            _ => "",
        };
        if sound.is_empty() {
            continue;
        }
        if after_consonant && sound != "'" {
            out.push(inserted);
        }
        out.push_str(sound);
        after_consonant = true;
        after_vowel_letter = false;
    }
    out
}

fn latin_number(surface: &str) -> String {
    surface
        .chars()
        .map(|c| match c {
            '\u{0660}'..='\u{0669}' => char::from(b'0' + (c as u32 - 0x0660) as u8),
            '\u{06F0}'..='\u{06F9}' => char::from(b'0' + (c as u32 - 0x06F0) as u8),
            '٫' => ',',
            '٬' => '.',
            c => c,
        })
        .collect()
}

fn latin_punct(surface: &str) -> String {
    surface
        .chars()
        .map(|c| match c {
            '،' => ',',
            '؛' => ';',
            '؟' => '?',
            '۔' => '.',
            '٪' => '%',
            c => c,
        })
        .collect()
}

/// Makes `text` the token's chosen reading: an equal candidate is selected,
/// another text goes first and the scores are shared out again. The token
/// becomes the user's, OK.
fn apply_override(t: &mut OtaToken, text: &str) {
    if let Some(i) = t.latin.iter().position(|c| c.text == text) {
        t.chosen = i as u32;
    } else {
        t.latin.insert(
            0,
            OtaCandidate {
                text: text.to_string(),
                score: 1.0,
                stem: None,
                suffixes: Vec::new(),
                lex_id: None,
            },
        );
        t.latin.truncate(MAX_CANDIDATES);
        let total: f32 = t.latin.iter().map(|c| c.score).sum();
        if total > 0.0 {
            for c in &mut t.latin {
                c.score /= total;
            }
        }
        t.chosen = 0;
    }
    t.source = OtaSource::User;
    t.level = OtaLevel::Ok;
}

/// What a token shows in the Latin layer: its chosen reading, or the
/// placeholder for an unreadable word without one.
fn shown(t: &OtaToken, placeholder: &str) -> String {
    match t.latin.get(t.chosen as usize) {
        Some(c) => c.text.clone(),
        None if t.ocr_level == WordLevel::Unreadable => placeholder.to_string(),
        None => String::new(),
    }
}

fn closes(s: &str) -> bool {
    matches!(
        s,
        "," | ";" | "?" | "." | ":" | "!" | ")" | "]" | "»" | "”" | "’" | "%" | "…"
    )
}

fn opens(s: &str) -> bool {
    matches!(s, "(" | "[" | "«" | "“" | "‘")
}

/// Joins token texts into a layer text with one range per token. A quoted
/// sentence keeps the original gaps; otherwise a gap with whitespace is one
/// space, except before closing and after opening punctuation, and a token
/// that shows nothing adds no space. The first word of the sentence (when
/// no number precedes it) starts with a capital, by Turkish rules.
fn render(
    text: &str,
    pieces: &[Piece],
    tokens: &[OtaToken],
    texts: &[String],
    verbatim: bool,
) -> (String, Vec<TextRange>) {
    let mut out = String::new();
    let mut len16 = 0u32;
    let mut ranges = Vec::with_capacity(texts.len());
    let mut prev: Option<(usize, &str)> = None;
    for (i, shown) in texts.iter().enumerate() {
        if let Some((prev_end, prev_text)) = prev
            && !shown.is_empty()
        {
            let gap = &text[prev_end..pieces[i].start];
            let sep = if verbatim {
                gap
            } else if gap.chars().any(char::is_whitespace) && !closes(shown) && !opens(prev_text) {
                " "
            } else {
                ""
            };
            out.push_str(sep);
            len16 += sep.encode_utf16().count() as u32;
        }
        let start = len16;
        out.push_str(shown);
        len16 += shown.encode_utf16().count() as u32;
        ranges.push(TextRange {
            token: i as u32,
            start,
            end: len16,
        });
        if !shown.is_empty() {
            prev = Some((pieces[i].end, shown.as_str()));
        }
    }
    if !verbatim {
        capitalize_start(&mut out, tokens, &ranges);
    }
    (out, ranges)
}

fn capitalize_start(out: &mut String, tokens: &[OtaToken], ranges: &[TextRange]) {
    let Some((t, r)) = tokens
        .iter()
        .zip(ranges)
        .find(|(t, r)| t.source != OtaSource::Punct && r.end > r.start)
    else {
        return;
    };
    let word = matches!(
        t.source,
        OtaSource::Lexicon | OtaSource::Morph | OtaSource::Rule | OtaSource::User
    );
    if !word || t.latin.is_empty() {
        return;
    }
    let byte = out
        .char_indices()
        .scan(0u32, |u, (b, c)| {
            let at = *u;
            *u += c.len_utf16() as u32;
            Some((at, b, c))
        })
        .find(|&(at, _, _)| at == r.start);
    let Some((_, b, c)) = byte else {
        return;
    };
    let upper = match c {
        'i' => 'İ',
        'ı' => 'I',
        c => {
            let mut up = c.to_uppercase();
            match (up.next(), up.next()) {
                (Some(u), None) if u.len_utf16() == c.len_utf16() => u,
                _ => return,
            }
        }
    };
    out.replace_range(b..b + c.len_utf8(), upper.encode_utf8(&mut [0; 4]));
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ota::engine::OtaEngine;
    use crate::ota::lexicon::{
        Harmony, LexRecord, ManifestInput, Origin, SourceInfo, parse_suffixes, write_pack,
    };
    use std::path::PathBuf;
    use std::sync::Arc;

    fn rec(latin: &str, origin: Origin, harmony: Harmony, freq: u16) -> LexRecord {
        LexRecord {
            latin: vec![latin.to_string()],
            latin_scholarly: None,
            pos: None,
            origin,
            harmony,
            freq,
            modern: vec![],
            gloss: String::new(),
            source_ids: vec![0],
            safe_replace: false,
            unverified: false,
            gaf_mask: 0,
        }
    }

    struct Pack(PathBuf);

    impl Drop for Pack {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    /// A closed-class record of `origin` with `latin` as its readings.
    fn closed_rec(latin: &[&str], origin: Origin) -> LexRecord {
        let mut r = rec(latin[0], origin, Harmony::Unknown, 0);
        r.latin = latin.iter().map(|s| s.to_string()).collect();
        r.source_ids = vec![1];
        r
    }

    /// A small pack with the shipped suffix table.
    fn engine() -> (Pack, Arc<OtaEngine>) {
        engine_with(Vec::new())
    }

    /// [`engine`] with `extra` headwords added.
    fn engine_with(extra: Vec<(&str, LexRecord)>) -> (Pack, Arc<OtaEngine>) {
        use std::sync::atomic::{AtomicUsize, Ordering};
        static N: AtomicUsize = AtomicUsize::new(0);
        let dir = std::env::temp_dir().join(format!(
            "ota-translit-{}-{}",
            std::process::id(),
            N.fetch_add(1, Ordering::SeqCst)
        ));
        let _ = std::fs::remove_dir_all(&dir);
        let e = |w: &str, r: LexRecord| (w.to_string(), r);
        let mut nama = rec("name", Origin::Fa, Harmony::Unknown, 50);
        nama.unverified = true;
        let closed_of = closed_rec;
        let closed = |latin: &[&str]| closed_of(latin, Origin::Tr);
        let mut hukm = rec("hükm", Origin::Ar, Harmony::Unknown, 100);
        hukm.latin = vec!["hükm".to_string(), "hakem".to_string(), "hikem".to_string()];
        let mut entries = vec![
            e("کتاب", rec("kitap", Origin::Ar, Harmony::Unknown, 100)),
            e("او", rec("ev", Origin::Tr, Harmony::Unknown, 100)),
            e("ساعت", rec("saat", Origin::Ar, Harmony::Front, 100)),
            e("خیال", rec("hayal", Origin::Ar, Harmony::Front, 100)),
            e("قلم", rec("kalem", Origin::Ar, Harmony::Unknown, 600)),
            e("قلم", rec("kalam", Origin::Ar, Harmony::Unknown, 400)),
            e("دولت", rec("devlet", Origin::Ar, Harmony::Unknown, 100)),
            e("علیه", rec("aliyye", Origin::Ar, Harmony::Unknown, 100)),
            e("ایش", rec("iş", Origin::Tr, Harmony::Unknown, 100)),
            e("نامه", nama),
            e("بو", closed(&["bu"])),
            e("ده", closed(&["de", "da"])),
            e("در", closed(&["dır", "dir", "dur", "dür", "der"])),
            e("در", rec("der", Origin::Fa, Harmony::Unknown, 0)),
            e("در", rec("dürr", Origin::Ar, Harmony::Unknown, 0)),
            e("بزم", rec("bezm", Origin::Fa, Harmony::Unknown, 0)),
            e("آدم", rec("Âdem", Origin::Ar, Harmony::Unknown, 100)),
            e("شهر", rec("şehr", Origin::Fa, Harmony::Unknown, 100)),
            e("حکم", hukm),
            e("بحث", rec("bahs", Origin::Ar, Harmony::Front, 100)),
            e("تخت", rec("taht", Origin::Fa, Harmony::Unknown, 100)),
            e("فن", rec("fenn", Origin::Ar, Harmony::Unknown, 100)),
            e("دوست", rec("dost", Origin::Fa, Harmony::Unknown, 100)),
            e("عشق", rec("aşk", Origin::Ar, Harmony::Unknown, 100)),
            e("رد", rec("redd", Origin::Ar, Harmony::Unknown, 100)),
            e("ترک", rec("terk", Origin::Ar, Harmony::Unknown, 100)),
            e("ترک", rec("Türk", Origin::Tr, Harmony::Unknown, 50)),
            e("حس", rec("his", Origin::Ar, Harmony::Unknown, 100)),
            e("محبت", rec("mahabbet", Origin::Ar, Harmony::Unknown, 100)),
            e("عفو", rec("afv", Origin::Ar, Harmony::Unknown, 100)),
            e("و", closed_of(&["ve"], Origin::Ar)),
            e("ایله", closed(&["ile", "eyle"])),
            e("بویله", closed(&["böyle"])),
            e("بر", closed(&["bir"])),
            e("بر", closed_of(&["ber"], Origin::Fa)),
            e("بن", closed(&["ben"])),
            e("بن", closed_of(&["bin"], Origin::Ar)),
            e("دها", closed(&["daha"])),
            e("دها", closed_of(&["dehâ"], Origin::Ar)),
            e("عالی", rec("âlî", Origin::Ar, Harmony::Unknown, 100)),
            e("سال", rec("sâl", Origin::Fa, Harmony::Unknown, 100)),
            e("خصوص", rec("husûs", Origin::Ar, Harmony::Unknown, 100)),
            e("علی", closed_of(&["Ali"], Origin::Ar)),
            e("علی", closed_of(&["alâ"], Origin::Ar)),
            e("علی", rec("illî", Origin::Ar, Harmony::Unknown, 0)),
            e("الله", closed_of(&["Allah"], Origin::Ar)),
            e("ال", rec("el", Origin::Tr, Harmony::Front, 100)),
            e("موجب", rec("mûceb", Origin::Ar, Harmony::Unknown, 100)),
            e("وجه", rec("vech", Origin::Ar, Harmony::Unknown, 100)),
            e("قرار", rec("karar", Origin::Ar, Harmony::Unknown, 100)),
            e("فرمان", rec("fermân", Origin::Fa, Harmony::Unknown, 100)),
            e("عمر", rec("Ömer", Origin::Ar, Harmony::Unknown, 100)),
            e("خطاب", rec("hitâb", Origin::Ar, Harmony::Unknown, 100)),
            e("محمد", rec("Muhammed", Origin::Ar, Harmony::Unknown, 100)),
            e("افندی", rec("efendi", Origin::Tr, Harmony::Unknown, 100)),
            e("بک", rec("bey", Origin::Tr, Harmony::Unknown, 100)),
            e("ذلک", rec("zâlik", Origin::Ar, Harmony::Unknown, 100)),
            e("بناء", rec("binâen", Origin::Ar, Harmony::Unknown, 100)),
        ];
        entries.extend(extra.into_iter().map(|(w, r)| e(w, r)));
        let phrase = |words: &[&str], r: LexRecord| {
            (words.iter().map(|w| w.to_string()).collect::<Vec<_>>(), r)
        };
        let phrases = vec![
            phrase(
                &["دولت", "علیه"],
                rec("devlet-i aliyye", Origin::Mix, Harmony::Unknown, 100),
            ),
            phrase(
                &["اخذ", "و", "عطا"],
                rec("ahz ü i'tâ", Origin::Ar, Harmony::Unknown, 0),
            ),
            phrase(
                &["اقصای", "شرق"],
                rec("Aksâ -yı şark", Origin::Ar, Harmony::Unknown, 100),
            ),
            phrase(
                &["اخذ", "و", "قبض"],
                rec("ahzükabz", Origin::Ar, Harmony::Unknown, 100),
            ),
        ];
        let table = std::fs::read_to_string(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../../../tools/ota/suffixes.tsv"
        ))
        .expect("shipped suffix table");
        let suffixes = parse_suffixes(&table).unwrap();
        let manifest = ManifestInput {
            version: "test-1".to_string(),
            created: "2026-12-25T00:00:00Z".to_string(),
            license: "CC-BY-SA-4.0".to_string(),
            attribution: "Test".to_string(),
            sources: vec![
                SourceInfo {
                    name: "Test".to_string(),
                    license: "CC-BY-SA-4.0".to_string(),
                    url: "https://example.org".to_string(),
                    sha256: "00".repeat(32),
                },
                SourceInfo {
                    name: format!("{CLOSED_CLASS_SOURCE} (tools/ota/closed_class.tsv)"),
                    license: "CC-BY-SA-4.0".to_string(),
                    url: "https://example.org".to_string(),
                    sha256: "11".repeat(32),
                },
            ],
            extra_files: vec![],
            langid_scale: None,
        };
        write_pack(&entries, &phrases, &suffixes, &manifest, &dir).unwrap();
        let engine = OtaEngine::open(dir.to_string_lossy().into_owned()).unwrap();
        engine.set_placeholder("[okunamadı]".to_string());
        (Pack(dir), engine)
    }

    fn run(engine: &OtaEngine, text: &str) -> OtaSentence {
        engine.sentence(text.to_string(), vec![], vec![], false)
    }

    fn chosen(t: &OtaToken) -> &str {
        t.latin
            .get(t.chosen as usize)
            .map_or("", |c| c.text.as_str())
    }

    fn utf16_slice(s: &str, start: u32, end: u32) -> String {
        let units: Vec<u16> = s.encode_utf16().collect();
        String::from_utf16(&units[start as usize..end as usize]).unwrap()
    }

    #[test]
    fn single_lexicon_candidate_is_ok() {
        let (_p, e) = engine();
        let s = run(&e, "کتاب");
        assert_eq!(s.tokens.len(), 1);
        let t = &s.tokens[0];
        assert_eq!(chosen(t), "kitap");
        assert_eq!(t.source, OtaSource::Lexicon);
        assert_eq!(t.level, OtaLevel::Ok);
        assert_eq!(t.latin.len(), 1);
        assert!(t.latin[0].lex_id.is_some());
        assert_eq!(s.latin, "Kitap");
    }

    #[test]
    fn close_candidates_are_check_with_options() {
        let (_p, e) = engine();
        let t = &run(&e, "قلم").tokens[0];
        assert_eq!(t.level, OtaLevel::Check);
        let texts: Vec<&str> = t.latin.iter().map(|c| c.text.as_str()).collect();
        assert_eq!(texts, ["kalem", "kalam"]);
        assert!((t.latin[0].score - 0.6).abs() < 1e-6);
        assert!((t.latin[1].score - 0.4).abs() < 1e-6);
        assert_eq!(t.chosen, 0);
    }

    #[test]
    fn unverified_record_caps_at_check() {
        let (_p, e) = engine();
        let t = &run(&e, "نامه").tokens[0];
        assert_eq!(chosen(t), "name");
        assert_eq!(t.latin.len(), 1);
        assert_eq!(t.level, OtaLevel::Check);
    }

    #[test]
    fn user_entry_beats_lexicon() {
        let (_p, e) = engine();
        e.set_user_lexicon(vec![UserLexEntry {
            form: "قلم".to_string(),
            latin: Some("kalemlik".to_string()),
            modern: None,
        }]);
        let t = &run(&e, "قلم").tokens[0];
        assert_eq!(chosen(t), "kalemlik");
        assert_eq!(t.source, OtaSource::User);
        assert_eq!(t.level, OtaLevel::Ok);
        // An entry that only gives a modern word leaves the Latin reading to the pack.
        e.set_user_lexicon(vec![UserLexEntry {
            form: "قلم".to_string(),
            latin: None,
            modern: Some("kalem".to_string()),
        }]);
        assert_eq!(run(&e, "قلم").tokens[0].source, OtaSource::Lexicon);
    }

    #[test]
    fn user_entry_without_reading_keeps_reading_of_same_key() {
        let (_p, e) = engine();
        // أمر and امر, حکمة and حکمه share a key; the entry without readings comes later in form order.
        e.set_user_lexicon(vec![
            UserLexEntry {
                form: "أمر".to_string(),
                latin: Some("emr".to_string()),
                modern: None,
            },
            UserLexEntry {
                form: "امر".to_string(),
                latin: None,
                modern: None,
            },
            UserLexEntry {
                form: "حکمة".to_string(),
                latin: None,
                modern: Some("bilgelik".to_string()),
            },
            UserLexEntry {
                form: "حکمه".to_string(),
                latin: Some("hikmet".to_string()),
                modern: None,
            },
        ]);
        let t = &run(&e, "أمر").tokens[0];
        assert_eq!(chosen(t), "emr");
        assert_eq!(t.source, OtaSource::User);
        let t = &run(&e, "حکمه").tokens[0];
        assert_eq!(chosen(t), "hikmet");
        assert_eq!(t.source, OtaSource::User);
        let merged = user_lexicon(vec![
            UserLexEntry {
                form: "حکمة".to_string(),
                latin: None,
                modern: Some("bilgelik".to_string()),
            },
            UserLexEntry {
                form: "حکمه".to_string(),
                latin: Some("hikmet".to_string()),
                modern: None,
            },
        ]);
        let entry = merged.values().next().unwrap();
        assert_eq!(merged.len(), 1);
        assert_eq!(entry.latin.as_deref(), Some("hikmet"));
        assert_eq!(entry.modern.as_deref(), Some("bilgelik"));
        // A later reading of a key replaces the earlier one.
        let later = user_lexicon(vec![
            UserLexEntry {
                form: "امر".to_string(),
                latin: Some("emir".to_string()),
                modern: None,
            },
            UserLexEntry {
                form: "أمر".to_string(),
                latin: Some("emr".to_string()),
                modern: None,
            },
        ]);
        assert_eq!(later.values().next().unwrap().latin.as_deref(), Some("emr"));
        // The hit rate counts a word whose reading a later form without readings shares a key with.
        e.set_user_lexicon(vec![
            UserLexEntry {
                form: "ژقضة".to_string(),
                latin: Some("jakza".to_string()),
                modern: None,
            },
            UserLexEntry {
                form: "ژقضه".to_string(),
                latin: None,
                modern: None,
            },
        ]);
        assert_eq!(e.hit_rate(vec!["ژقضه".to_string()]), 1.0);
    }

    #[test]
    fn morph_plural_harmony_back_and_front() {
        let (_p, e) = engine();
        let t = &run(&e, "کتابلر").tokens[0];
        assert_eq!(chosen(t), "kitaplar");
        assert_eq!(t.source, OtaSource::Morph);
        assert_eq!(t.level, OtaLevel::Ok);
        assert_eq!(t.latin[0].stem.as_deref(), Some("kitap"));
        assert_eq!(t.latin[0].suffixes, ["lar"]);
        let t = &run(&e, "اولر").tokens[0];
        assert_eq!(chosen(t), "evler");
        assert_eq!(t.source, OtaSource::Morph);
    }

    #[test]
    fn one_letter_suffix_reading_is_check() {
        // A final ی, ه, م or ڭ is as often part of an unknown headword
        // (nisbe -î, -e) as a suffix, so such a reading is never OK.
        let (_p, e) = engine();
        let t = &run(&e, "کتابی").tokens[0];
        assert_eq!(t.source, OtaSource::Morph);
        assert_eq!(chosen(t), "kitapı");
        assert_eq!(t.level, OtaLevel::Check);
        assert_eq!(run(&e, "اوده").tokens[0].level, OtaLevel::Ok);
    }

    #[test]
    fn pronominal_n_suffix_needs_a_possessive_before_it() {
        let (_p, e) = engine();
        assert_eq!(run(&e, "کتابنه").tokens[0].source, OtaSource::Rule);
        let t = &run(&e, "کتابینه").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Morph, "kitapına"));
    }

    #[test]
    fn printed_gaf_never_matches_a_kef_suffix() {
        let (_p, e) = engine();
        let t = &run(&e, "کتابکز").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Morph, "kitapınız"));
        assert_eq!(run(&e, "کتابگز").tokens[0].source, OtaSource::Rule);
    }

    #[test]
    fn arabic_root_harmony_exception() {
        let (_p, e) = engine();
        assert_eq!(chosen(&run(&e, "ساعتلر").tokens[0]), "saatler");
        assert_eq!(chosen(&run(&e, "خیاللر").tokens[0]), "hayaller");
    }

    #[test]
    fn izafet_candidate_is_check_and_penalized() {
        let (_p, e) = engine();
        let s = run(&e, "ساعت کتاب");
        let t = &s.tokens[0];
        assert_eq!(t.level, OtaLevel::Check);
        assert_eq!(chosen(t), "saat");
        let izafet = t
            .latin
            .iter()
            .find(|c| c.text == "saat-i")
            .expect("izafet option");
        assert!((izafet.score / t.latin[0].score - 0.6).abs() < 1e-5);
        assert_eq!(s.tokens[1].level, OtaLevel::Ok);
        // No izafet before a word that is not in the pack: its origin is unknown.
        let s = run(&e, "ساعت قورتلش");
        assert!(s.tokens[0].latin.iter().all(|c| !c.text.contains('-')));
        assert_eq!(s.tokens[0].level, OtaLevel::Ok);
    }

    #[test]
    fn fixed_phrase_beats_izafet() {
        let (_p, e) = engine();
        let s = run(&e, "دولت علیه");
        assert_eq!(s.tokens.len(), 2);
        assert_eq!(chosen(&s.tokens[0]), "devlet-i");
        assert_eq!(chosen(&s.tokens[1]), "aliyye");
        for t in &s.tokens {
            assert_eq!(t.level, OtaLevel::Ok);
            assert_eq!(t.source, OtaSource::Lexicon);
        }
        assert_eq!(s.latin, "Devlet-i aliyye");
    }

    /// Both words of a fixed phrase are headwords on their own, but the
    /// reading's lexicon id names the phrase record: the meaning card shows
    /// the phrase, not the single word's record.
    #[test]
    fn phrase_word_reading_names_the_phrase_record() {
        let (_p, e) = engine();
        let s = run(&e, "دولت علیه");
        for (i, form) in ["دولت", "علیه"].into_iter().enumerate() {
            let t = &s.tokens[i];
            let id = t.latin[t.chosen as usize].lex_id.expect("phrase id");
            let record = e.lookup_record(id).expect("phrase record");
            assert_eq!(record.latin, ["devlet-i aliyye"], "{form}");
            let own = e.lookup(form.to_string());
            assert!(!own.is_empty(), "{form} is a headword");
            assert!(!own.contains(&record), "{form}");
        }
    }

    #[test]
    fn rule_fallback_is_guess_with_max_four() {
        let (_p, e) = engine();
        for word in ["قورتلش", "سوزلکی", "سنه", "ب"] {
            let t = &run(&e, word).tokens[0];
            assert_eq!(t.source, OtaSource::Rule, "{word}");
            assert_eq!(t.level, OtaLevel::Guess, "{word}");
            assert!((1..=4).contains(&t.latin.len()), "{word}: {:?}", t.latin);
            let mut texts: Vec<&str> = t.latin.iter().map(|c| c.text.as_str()).collect();
            texts.dedup();
            assert_eq!(texts.len(), t.latin.len(), "{word}");
            let sum: f32 = t.latin.iter().map(|c| c.score).sum();
            assert!((sum - 1.0).abs() < 1e-5);
        }
        let t = &run(&e, "سوزلکی").tokens[0];
        assert_eq!(t.latin.len(), 4);
        // Back letters (ق) give back vowels; none give front ones.
        assert_eq!(chosen(&run(&e, "قرت").tokens[0]), "karat");
        assert_eq!(chosen(&run(&e, "سنه").tokens[0]), "sene");
    }

    #[test]
    fn numbers_and_punctuation_converted() {
        let (_p, e) = engine();
        let s = run(&e, "سنه ١٣٢٦ ، کتاب ؟ ۱۲ ؛ قلم ۔");
        let kinds: Vec<OtaSource> = s.tokens.iter().map(|t| t.source).collect();
        assert_eq!(
            kinds,
            [
                OtaSource::Rule,
                OtaSource::Number,
                OtaSource::Punct,
                OtaSource::Lexicon,
                OtaSource::Punct,
                OtaSource::Number,
                OtaSource::Punct,
                OtaSource::Lexicon,
                OtaSource::Punct,
            ]
        );
        let texts: Vec<&str> = s.tokens.iter().map(chosen).collect();
        assert_eq!(
            texts,
            ["sene", "1326", ",", "kitap", "?", "12", ";", "kalem", "."]
        );
        assert_eq!(s.latin, "Sene 1326, kitap? 12; kalem.");
        assert!(s.tokens[1].level == OtaLevel::Ok && s.tokens[2].level == OtaLevel::Ok);
    }

    const AYAH: &str = "قال رسول الله صلى الله عليه وسلم إنما الأعمال بالنيات";

    #[test]
    fn quote_sentence_not_transcribed() {
        let (_p, e) = engine();
        let s = run(&e, AYAH);
        assert_eq!(s.quote, QuoteKind::Arabic);
        assert_eq!(s.latin, AYAH);
        assert!(s.tokens.iter().all(|t| t.source == OtaSource::Quote));
        assert_eq!(s.tokens.len(), 10);
        // The quote decision is a classifier's: a copied word is never OK.
        assert!(s.tokens.iter().all(|t| t.level == OtaLevel::Check));
    }

    #[test]
    fn quote_off_transcribes() {
        let (_p, e) = engine();
        let s = e.sentence(AYAH.to_string(), vec![], vec![], true);
        assert_eq!(s.quote, QuoteKind::Arabic);
        assert!(s.tokens.iter().all(|t| t.source != OtaSource::Quote));
        assert!(
            !s.latin
                .chars()
                .any(|c| ('\u{0600}'..='\u{06FF}').contains(&c))
        );
    }

    #[test]
    fn unreadable_word_gets_placeholder_not_guess() {
        let (_p, e) = engine();
        let text = "کتاب قورتلش قلم";
        let ocr = vec![
            OcrWordSpan {
                start: 0,
                end: 4,
                level: WordLevel::Ok,
            },
            OcrWordSpan {
                start: 5,
                end: 11,
                level: WordLevel::Unreadable,
            },
            OcrWordSpan {
                start: 12,
                end: 15,
                level: WordLevel::Check,
            },
        ];
        let s = e.sentence(text.to_string(), ocr, vec![], false);
        let t = &s.tokens[1];
        assert_eq!(t.ocr_level, WordLevel::Unreadable);
        assert!(t.latin.is_empty());
        assert_ne!(t.level, OtaLevel::Guess);
        assert_eq!(s.latin, "Kitap [okunamadı] kalem");
        // An OCR check caps a lexicon reading at CHECK.
        assert_eq!(s.tokens[2].ocr_level, WordLevel::Check);
        assert_eq!(s.tokens[2].level, OtaLevel::Check);
        assert_eq!(s.tokens[0].level, OtaLevel::Ok);
    }

    #[test]
    fn overrides_replace_chosen_text() {
        let (_p, e) = engine();
        let over = |token, layer, text: &str| TokenOverride {
            token,
            layer,
            text: text.to_string(),
        };
        let s = e.sentence(
            "کتاب قلم".to_string(),
            vec![],
            vec![over(1, OtaLayerKind::Latin, "kalemi")],
            false,
        );
        assert_eq!(chosen(&s.tokens[1]), "kalemi");
        assert_eq!(s.tokens[1].source, OtaSource::User);
        assert_eq!(s.tokens[1].level, OtaLevel::Ok);
        assert_eq!(s.latin, "Kitap kalemi");
        assert_eq!(s.modern, "Kitap kalemi");
        // An override equal to a candidate selects it.
        let s = e.sentence(
            "قلم".to_string(),
            vec![],
            vec![over(0, OtaLayerKind::Latin, "kalam")],
            false,
        );
        assert_eq!(s.tokens[0].latin.len(), 2);
        assert_eq!(chosen(&s.tokens[0]), "kalam");
        // A modern-layer override leaves the Latin layer as it was.
        let s = e.sentence(
            "کتاب قلم".to_string(),
            vec![],
            vec![over(0, OtaLayerKind::Modern, "yazı")],
            false,
        );
        assert_eq!(s.latin, "Kitap kalem");
        assert_eq!(s.modern, "Yazı kalem");
        assert_eq!(chosen(&s.tokens[0]), "kitap");
    }

    #[test]
    fn sentence_start_capitalized_with_turkish_i() {
        let (_p, e) = engine();
        assert_eq!(run(&e, "ایش کتاب").latin, "İş kitap");
        // A number at the start is the sentence start: nothing is raised.
        assert_eq!(run(&e, "١٣٢٦ ایش").latin, "1326 iş");
    }

    #[test]
    fn ranges_cover_each_token_once() {
        let (_p, e) = engine();
        let text = "سنه ١٣٢٦ ، دولت علیه کتابلر ؟";
        let s = run(&e, text);
        for (layer, ranges) in [(&s.latin, &s.latin_ranges), (&s.modern, &s.modern_ranges)] {
            assert_eq!(ranges.len(), s.tokens.len());
            let mut last_end = 0;
            for (i, r) in ranges.iter().enumerate() {
                assert_eq!(r.token as usize, i);
                assert!(r.start >= last_end && r.end >= r.start);
                last_end = r.end;
                let shown = utf16_slice(layer, r.start, r.end);
                assert_eq!(shown.to_lowercase(), chosen(&s.tokens[i]).to_lowercase());
            }
        }
        let mut src_end = 0;
        for t in &s.tokens {
            assert!(t.src_start >= src_end && t.src_end > t.src_start);
            src_end = t.src_end;
        }
        assert_eq!(
            utf16_slice(text, s.tokens[1].src_start, s.tokens[1].src_end),
            "١٣٢٦"
        );
        assert!(s.modern_replaced.is_empty());
    }

    #[test]
    fn same_input_same_output() {
        let (_p, e) = engine();
        let text = "سنه ١٣٢٦ ، ساعت کتاب قورتلش دولت علیه قلم اولر ؟";
        let a = run(&e, text);
        let b = run(&e, text);
        assert_eq!(a, b);
        let (_q, f) = engine();
        assert_eq!(a, run(&f, text));
    }

    fn over(token: u32, layer: OtaLayerKind, text: &str) -> TokenOverride {
        TokenOverride {
            token,
            layer,
            text: text.to_string(),
        }
    }

    #[test]
    fn override_of_a_cut_candidate_stays_in_range() {
        // حکم has three readings; before کتاب each gets an izafet twin, six in all.
        let (_p, e) = engine();
        let t = &run(&e, "حکم کتاب").tokens[0];
        assert_eq!(t.latin.len(), MAX_CANDIDATES);
        let sum: f32 = t.latin.iter().map(|c| c.score).sum();
        assert!((sum - 1.0).abs() < 1e-5, "{sum}");
        let s = e.sentence(
            "حکم کتاب".to_string(),
            vec![],
            vec![over(0, OtaLayerKind::Latin, "hikem-i")],
            false,
        );
        let t = &s.tokens[0];
        assert!(t.latin.len() <= MAX_CANDIDATES);
        assert!((t.chosen as usize) < t.latin.len());
        assert_eq!(t.latin[t.chosen as usize].text, "hikem-i");
        assert_eq!(s.latin, "Hikem-i kitap");
    }

    #[test]
    fn empty_override_is_ignored() {
        let (_p, e) = engine();
        let s = e.sentence(
            "کتاب".to_string(),
            vec![],
            vec![over(0, OtaLayerKind::Latin, " ")],
            false,
        );
        assert_eq!(s.tokens[0].source, OtaSource::Lexicon);
        assert_eq!(s.latin, "Kitap");
    }

    #[test]
    fn headword_without_frequency_or_closed_list_is_check() {
        let (_p, e) = engine();
        let t = &run(&e, "بزم").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Lexicon, "bezm"));
        assert_eq!(t.level, OtaLevel::Check);
        let t = &run(&e, "بو").tokens[0];
        assert_eq!((chosen(t), t.level), ("bu", OtaLevel::Ok));
        // A stem without evidence never makes a stem + suffix reading OK.
        let t = &run(&e, "بزملر").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Morph, "bezimler"));
        assert_eq!(t.level, OtaLevel::Check);
    }

    #[test]
    fn capitalised_headword_is_check_with_a_lower_case_option() {
        let (_p, e) = engine();
        let s = run(&e, "کتاب آدم");
        let t = &s.tokens[1];
        assert_eq!((chosen(t), t.level), ("Âdem", OtaLevel::Check));
        assert!(t.latin.iter().any(|c| c.text == "âdem"));
        let t = &run(&e, "آدملر").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Morph, "Âdem'ler"));
        assert_eq!(t.level, OtaLevel::Check);
        assert!(t.latin.iter().any(|c| c.text == "âdemler"));
    }

    #[test]
    fn two_consonant_loan_stem_takes_a_vowel_before_a_consonant_suffix() {
        let (_p, e) = engine();
        for (word, want) in [("شهرده", "şehirde"), ("شهرلر", "şehirler")] {
            let t = &run(&e, word).tokens[0];
            assert_eq!((t.source, chosen(t)), (OtaSource::Morph, want), "{word}");
            assert_eq!(t.level, OtaLevel::Check, "{word}");
        }
        assert!(
            run(&e, "شهرده").tokens[0]
                .latin
                .iter()
                .any(|c| c.text == "şehrde")
        );
    }

    #[test]
    fn closed_class_enclitic_follows_the_previous_word() {
        let (_p, e) = engine();
        let s = run(&e, "کتاب ده");
        assert_eq!(s.latin, "Kitap da");
        assert_eq!(s.tokens[1].level, OtaLevel::Ok);
        assert_eq!(run(&e, "او ده").latin, "Ev de");
        // The copula keeps its own reading order over a dictionary homograph
        // (Persian der "in") that has the same vowel.
        assert_eq!(chosen(&run(&e, "کتاب در").tokens[1]), "dır");
        assert_eq!(chosen(&run(&e, "ساعت در").tokens[1]), "dir");
        // After a guessed word the vowel is a guess too.
        assert_eq!(run(&e, "قورتلش ده").tokens[1].level, OtaLevel::Check);
    }

    #[test]
    fn bidi_controls_and_bare_marks_make_no_token() {
        let (_p, e) = engine();
        let bidi = |c: char| matches!(c, '\u{200E}' | '\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}');
        let s = run(&e, "\u{200F}کتاب\u{200F} قلم\u{202B}");
        assert_eq!(s.tokens.len(), 2);
        assert_eq!(s.latin, "Kitap kalem");
        assert!(!s.latin.chars().any(bidi));
        let s = run(&e, "کتاب \u{064E}\u{0640} قلم");
        assert_eq!(s.tokens.len(), 2);
        assert_eq!(s.latin, "Kitap kalem");
    }

    #[test]
    fn short_arabic_maxim_is_copied_as_a_quote() {
        let (_p, e) = engine();
        let text = "الامور بمقاصدها";
        let s = run(&e, text);
        assert_eq!(s.quote, QuoteKind::Arabic);
        assert_eq!(s.latin, text);
        assert!(s.tokens.iter().all(|t| t.source == OtaSource::Quote));
        assert!(s.tokens.iter().all(|t| t.level == OtaLevel::Check));
        assert_eq!(run(&e, "کتاب قلم").quote, QuoteKind::None);
        let s = e.sentence(text.to_string(), vec![], vec![], true);
        assert!(s.tokens.iter().all(|t| t.source == OtaSource::Rule));
    }

    fn texts(t: &OtaToken) -> Vec<&str> {
        t.latin.iter().map(|c| c.text.as_str()).collect()
    }

    #[test]
    fn loan_stem_vowel_only_where_turkish_breaks_the_cluster() {
        let (_p, e) = engine();
        for (word, want, written) in [
            ("شهرده", "şehirde", "şehrde"),
            ("حکمده", "hükümde", "hükmde"),
            ("بحثلر", "bahisler", "bahsler"),
            ("تختلر", "tahtlar", ""),
            ("دوستلر", "dostlar", ""),
            ("عشقده", "aşkta", ""),
            ("فنلر", "fenler", "fennler"),
            ("ردده", "redde", "reddde"),
        ] {
            let t = &run(&e, word).tokens[0];
            assert_eq!((t.source, chosen(t)), (OtaSource::Morph, want), "{word}");
            assert_eq!(t.level, OtaLevel::Check, "{word}");
            if !written.is_empty() {
                assert!(texts(t).contains(&written), "{word}: {:?}", texts(t));
            }
        }
        // A kept cluster gets no vowel at all, a doubled consonant none either.
        for (word, wrong) in [
            ("تختلر", "tahıtlar"),
            ("عشقده", "aşıkta"),
            ("فنلر", "feninler"),
            ("ردده", "redidde"),
        ] {
            assert!(!texts(&run(&e, word).tokens[0]).contains(&wrong), "{word}");
        }
    }

    #[test]
    fn suffix_after_a_capitalised_stem_follows_the_stem_sound() {
        let (_p, e) = engine();
        let t = &run(&e, "ترکده").tokens[0];
        assert_eq!(chosen(t), "terkte");
        assert!(texts(t).contains(&"Türk'te"), "{:?}", texts(t));
        assert!(!texts(t).contains(&"Türk'de"));
    }

    #[test]
    fn joined_copula_written_with_dal_re_is_a_suffix() {
        let (_p, e) = engine();
        let t = &run(&e, "کتابدر").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Morph, "kitaptır"));
        assert_eq!(chosen(&run(&e, "شهردر").tokens[0]), "şehirdir");
    }

    #[test]
    fn phrase_without_evidence_or_with_another_split_is_check() {
        let (_p, e) = engine();
        let s = run(&e, "اخذ و عطا");
        assert_eq!(s.tokens.len(), 3);
        let shown: Vec<&str> = s.tokens.iter().map(chosen).collect();
        assert_eq!(shown, ["ahz", "ü", "i'tâ"]);
        for t in &s.tokens {
            assert_eq!((t.source, t.level), (OtaSource::Lexicon, OtaLevel::Check));
        }
        // A part that starts with a hyphen belongs to the word before it.
        let s = run(&e, "اقصای شرق");
        let shown: Vec<&str> = s.tokens.iter().map(chosen).collect();
        assert_eq!(shown, ["Aksâ-yı", "şark"]);
        // One part on three words: the phrase is not used; each word is read
        // on its own, never OK, and no word shows an empty reading.
        let s = run(&e, "اخذ و قبض ایتدی");
        assert!(
            s.tokens
                .iter()
                .all(|t| t.source != OtaSource::Lexicon || chosen(t) != "ahzükabz")
        );
        assert_eq!(chosen(&s.tokens[1]), "ve");
        for t in &s.tokens[..3] {
            assert_ne!(t.level, OtaLevel::Ok, "{}", t.form);
            assert!(!chosen(t).is_empty(), "{}", t.form);
            assert!(t.latin.iter().all(|c| !c.text.is_empty()), "{}", t.form);
        }
    }

    fn texts_of(t: &OtaToken) -> Vec<String> {
        t.latin.iter().map(|c| c.text.clone()).collect()
    }

    #[test]
    fn ibn_between_names_reads_bin() {
        let (_p, e) = engine();
        for text in ["عمر بن خطاب", "محمد بن علی"] {
            let t = &run(&e, text).tokens[1];
            assert_eq!((chosen(t), t.level), ("bin", OtaLevel::Check), "{text}");
            assert!(texts_of(t).contains(&"ben".to_string()), "{text}");
        }
        // A Turkish word after بن rules out "bin": "ben" is OK.
        let t = &run(&e, "بن بو کتاب").tokens[0];
        assert_eq!((chosen(t), t.level), ("ben", OtaLevel::Ok));
        // Words only the letter rules read (text-layer fragments) are no
        // name, but they rule nothing out either: "ben", CHECK, "bin" on
        // offer.
        let t = &run(&e, "سسس بن ککک").tokens[1];
        assert_eq!((chosen(t), t.level), ("ben", OtaLevel::Check));
        assert!(texts_of(t).contains(&"bin".to_string()));
    }

    #[test]
    fn ber_in_fixed_formulas() {
        let (_p, e) = engine();
        for text in ["بر موجب فرمان", "بر وجه", "بر قرار"] {
            let t = &run(&e, text).tokens[0];
            assert_eq!((chosen(t), t.level), ("ber", OtaLevel::Check), "{text}");
            assert!(texts_of(t).contains(&"bir".to_string()), "{text}");
        }
        // An Arabic word after بر decides nothing; a Turkish one rules out
        // "ber".
        let t = &run(&e, "بر کتاب").tokens[0];
        assert_eq!((chosen(t), t.level), ("bir", OtaLevel::Check));
        assert!(texts_of(t).contains(&"ber".to_string()));
        let t = &run(&e, "بر ایش").tokens[0];
        assert_eq!((chosen(t), t.level), ("bir", OtaLevel::Ok));
    }

    /// سن "sen" and "sinn", as the closed-class list gives them.
    fn sinn() -> Vec<(&'static str, LexRecord)> {
        vec![
            ("سن", closed_rec(&["sen"], Origin::Tr)),
            ("سن", closed_rec(&["sinn"], Origin::Ar)),
        ]
    }

    #[test]
    fn ambiguous_closed_word_is_check_with_every_reading() {
        let (_p, e) = engine_with(sinn());
        for (text, at, readings) in [
            ("سن رشده واصل اولدی", 0, ["sen", "sinn"]),
            ("سن و سال", 0, ["sen", "sinn"]),
            ("سسس بن ککک", 1, ["ben", "bin"]),
            ("دها", 0, ["daha", "dehâ"]),
            // After a front vowel: daha and dehâ are two words, not the
            // vowel variants of one.
            ("ایش دها", 1, ["daha", "dehâ"]),
            ("بر کتاب", 0, ["bir", "ber"]),
        ] {
            let t = &run(&e, text).tokens[at];
            assert_eq!(
                (t.source, chosen(t), t.level),
                (OtaSource::Lexicon, readings[0], OtaLevel::Check),
                "{text}"
            );
            for r in readings {
                assert!(texts_of(t).contains(&r.to_string()), "{text}: {r}");
            }
        }
    }

    #[test]
    fn ambiguous_word_may_be_an_atf_side() {
        let (_p, e) = engine_with(sinn());
        // sinn ü sâl: سن may be Arabic, so و is not settled as "ve".
        let s = run(&e, "سن و سال");
        let t = &s.tokens[1];
        assert_eq!((chosen(t), t.level), ("ve", OtaLevel::Check));
        assert!(texts_of(t).contains(&"ü".to_string()), "{:?}", texts_of(t));
    }

    #[test]
    fn izafet_ending_reads_the_dictionary_word_not_a_turkish_closed_one() {
        let (_p, e) = engine();
        let s = run(&e, "دهای عالی");
        let t = &s.tokens[0];
        assert_eq!((chosen(t), t.level), ("dehâ-yı", OtaLevel::Check));
        assert!(
            !texts_of(t).contains(&"daha".to_string()),
            "{:?}",
            texts_of(t)
        );
        assert_eq!(chosen(&s.tokens[1]), "âlî");
        // A Turkish word takes no izafet: اوی stays "ev".
        assert_eq!(chosen(&run(&e, "اوی").tokens[0]), "ev");
    }

    #[test]
    fn ali_before_a_turkish_word_with_al_is_the_name() {
        let (_p, e) = engine();
        let t = &run(&e, "علی الوب کیتدی").tokens[0];
        assert_eq!((chosen(t), t.level), ("Ali", OtaLevel::Check));
        assert!(texts_of(t).contains(&"alâ".to_string()));
        // The Arabic article on a known Arabic word still reads "alâ".
        let t = &run(&e, "علی الخصوص بو").tokens[0];
        assert_eq!(chosen(t), "alâ");
    }

    #[test]
    fn morph_keeps_every_slot_the_rule_reading_does_not_need() {
        let texts: Vec<String> = ["a", "b", "c", "d", "e"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        // A new rule reading takes the last slot.
        assert_eq!(morph_keep(&texts, Some("x".into())), (3, Some("x".into())));
        // No rule reading, or one already listed: all four slots stay.
        assert_eq!(morph_keep(&texts, None), (4, None));
        assert_eq!(morph_keep(&texts, Some("a".into())), (4, None));
        assert_eq!(morph_keep(&texts, Some("d".into())), (4, None));
        assert_eq!(
            morph_keep(&texts[..2], Some("x".into())),
            (2, Some("x".into()))
        );
    }

    #[test]
    fn ali_or_ala_by_the_next_word() {
        let (_p, e) = engine();
        for (text, at, want) in [
            ("علی افندی", 0, "Ali"),
            ("علی بک", 0, "Ali"),
            ("علی نک", 0, "Ali"),
            ("بناء علی کتاب", 1, "alâ"),
            ("کتاب علی ذلک", 1, "alâ"),
            ("علی الخصوص بو", 0, "alâ"),
        ] {
            let t = &run(&e, text).tokens[at];
            assert_eq!((chosen(t), t.level), (want, OtaLevel::Check), "{text}");
            let other = if want == "Ali" { "alâ" } else { "Ali" };
            assert!(texts_of(t).contains(&other.to_string()), "{text}");
        }
    }

    /// A suffix analysis on a stem without evidence (no closed-class row,
    /// no frequency) is never OK: ایکی may be "eyk-i" or the word iki, so
    /// the letter reading stays on offer for the reader to pick.
    #[test]
    fn short_unproven_stem_analysis_is_check_with_the_letter_reading() {
        let (_p, e) = engine_with(vec![
            ("ایک", rec("eyk", Origin::Ar, Harmony::Front, 0)),
            ("کل", rec("kal", Origin::Ar, Harmony::Back, 0)),
        ]);
        for word in ["ایکی", "کلدی"] {
            let t = &run(&e, &format!("کتاب {word}")).tokens[1];
            assert_ne!(t.level, OtaLevel::Ok, "{t:?}");
            let rule = rule_readings(word).into_iter().next().unwrap();
            assert!(texts_of(t).contains(&rule), "{rule}: {t:?}");
        }
    }

    /// A short stem with evidence keeps its analysis first: a frequency
    /// count (خلق halk) or a closed-class row, also one with two readings
    /// (بن ben/bin), outranks the letter reading.
    #[test]
    fn short_stem_with_evidence_keeps_its_analysis() {
        let (_p, e) = engine_with(vec![("خلق", rec("halk", Origin::Ar, Harmony::Back, 40))]);
        let t = &run(&e, "کتاب خلقک").tokens[1];
        assert_eq!(chosen(t), "halkın", "{t:?}");
        assert_ne!(t.source, OtaSource::Rule, "{t:?}");
        let e = OtaEngine::rules_only();
        for (word, want) in [("بنم", "benim"), ("سنک", "senin"), ("برینی", "birini")] {
            let t = &run(&e, &format!("کتاب {word}")).tokens[1];
            assert_eq!(chosen(t), want, "{t:?}");
            assert_ne!(t.source, OtaSource::Rule, "{t:?}");
        }
    }

    /// With the release pack a suffixed word keeps the analysis of its
    /// headword stem, and ایکی comes from the closed-class row.
    #[test]
    #[ignore = "needs the release lexicon pack: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn real_pack_short_stems_with_evidence_keep_their_reading() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let e = OtaEngine::open(dir).unwrap();
        for (word, want) in [
            ("بنم", "benim"),
            ("سنک", "senin"),
            ("برینک", "birinin"),
            ("بردن", "birden"),
            ("برینی", "birini"),
            ("برله", "birle"),
            ("سنهدر", "senedir"),
            ("اوله", "ola"),
            ("خلقک", "halkın"),
            ("آدمک", "adamın"),
            ("قوتی", "kuvveti"),
            ("فسخی", "feshi"),
            ("عقدی", "akdı"),
            ("ایلر", "eyler"),
            ("ایکی", "iki"),
        ] {
            let t = &run(&e, &format!("کتاب {word}")).tokens[1];
            assert_eq!(chosen(t), want, "{t:?}");
        }
    }

    #[test]
    fn allah_comes_from_the_list_not_from_el_and_le() {
        let (_p, e) = engine();
        let t = &run(&e, "الله").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Lexicon, "Allah"));
        // The Turkish stem ال "el" still takes suffixes (eller).
        let t = &run(&e, "اللر").tokens[0];
        assert_eq!((t.source, chosen(t)), (OtaSource::Morph, "eller"));
    }

    #[test]
    #[ignore = "needs the release lexicon pack: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn real_pack_reads_frequent_short_words_in_real_lines() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let e = OtaEngine::open(dir).unwrap();
        for (text, at, want) in [
            ("بناء علی ذلك بر كیمسه برینك مالنی تلف ایدوبده", 1, "alâ"),
            ("بناء علی ذلك بر كیمسه برینك مالنی تلف ایدوبده", 3, "bir"),
            ("علی خلاف القیاس ثابت اولان شی", 0, "alâ"),
            ("شك ایله یقین زائل اولماز", 1, "ile"),
            ("بو اصله متفرعدر", 0, "bu"),
            ("علی بك اوکونه قدر", 0, "Ali"),
            ("اوت بن بر سلاح", 1, "ben"),
            ("اوت بن بر سلاح", 2, "bir"),
            ("بك مسعود افندی اله", 3, "ile"),
            ("محمد بن علی", 1, "bin"),
            ("بر موجب فرمان", 0, "ber"),
            ("بر وجه آتی", 0, "ber"),
            ("الله", 0, "Allah"),
            ("قلم", 0, "kalem"),
        ] {
            let s = run(&e, text);
            assert_eq!(chosen(&s.tokens[at]), want, "{text}");
        }
    }

    #[test]
    #[ignore = "needs the release lexicon pack: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn real_pack_never_marks_an_undecided_homograph_ok() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let e = OtaEngine::open(dir).unwrap();
        for (text, at, first, other) in [
            ("عمر بن خطاب", 1, "ben", "bin"),
            ("سن رشده واصل اولدی", 0, "sen", "sinn"),
            ("سن و سال", 0, "sen", "sinn"),
        ] {
            let t = &run(&e, text).tokens[at];
            assert_eq!((chosen(t), t.level), (first, OtaLevel::Check), "{text}");
            assert!(texts_of(t).contains(&other.to_string()), "{text}");
        }
        let t = &run(&e, "دهای عالی").tokens[0];
        assert_eq!(chosen(t), "dehâ-yı");
        let t = &run(&e, "علی الوب کیتدی").tokens[0];
        assert_eq!(chosen(t), "Ali");
    }

    #[test]
    fn morph_check_keeps_the_rule_reading_on_offer() {
        let (_p, e) = engine();
        let t = &run(&e, "قلملر").tokens[0];
        assert_eq!((t.source, t.level), (OtaSource::Morph, OtaLevel::Check));
        let rule = rule_readings("قلملر")[0].clone();
        assert!(
            texts_of(t).contains(&rule),
            "{:?} lacks {rule}",
            texts_of(t)
        );
        assert!(t.latin.len() <= MAX_CANDIDATES);
    }

    #[test]
    fn ottoman_lines_are_not_copied_as_arabic() {
        let (_p, e) = engine();
        for text in [
            "الحاصل مسئله حل اولندی",
            "فی الحقیقه بویله",
            "علی الخصوص بو",
        ] {
            let s = run(&e, text);
            assert_eq!(s.quote, QuoteKind::None, "{text}");
            assert!(
                s.tokens.iter().all(|t| t.source != OtaSource::Quote),
                "{text}"
            );
            assert!(
                !s.latin
                    .chars()
                    .any(|c| ('\u{0600}'..='\u{06FF}').contains(&c)),
                "{text}: {}",
                s.latin
            );
        }
        let text = "لا ضرر و لا ضرار";
        let s = run(&e, text);
        assert_eq!(s.quote, QuoteKind::Arabic);
        assert_eq!(s.latin, text);
        assert!(
            s.tokens
                .iter()
                .all(|t| (t.source, t.level) == (OtaSource::Quote, OtaLevel::Check))
        );
    }

    #[test]
    fn turkish_word_cancels_a_persian_quote() {
        let (_p, e) = engine();
        // بویله is Turkish only: the line is Ottoman, not a Persian quote.
        let text = "از این شهر بویله دوست";
        assert_eq!(
            crate::ota::detect::classify_sentence(text.to_string()),
            QuoteKind::Persian
        );
        let s = run(&e, text);
        assert_eq!(s.quote, QuoteKind::None);
        assert!(s.tokens.iter().all(|t| t.source != OtaSource::Quote));
        // در, بر and او are Persian words as well: the quote stands.
        let text = "از این شهر در دوست";
        assert_eq!(
            crate::ota::detect::classify_sentence(text.to_string()),
            QuoteKind::Persian
        );
        assert_eq!(run(&e, text).quote, QuoteKind::Persian);
    }

    #[test]
    fn vav_between_loan_words_offers_the_atf_reading() {
        let (_p, e) = engine();
        let t = &run(&e, "خیال و حس").tokens[1];
        assert_eq!((chosen(t), t.level), ("ve", OtaLevel::Check));
        assert_eq!(texts(t)[1..], ["ü", "u"]);
        let t = &run(&e, "عشق و محبت").tokens[1];
        assert_eq!(texts(t)[1..], ["u", "ü"]);
        // A Turkish word on one side: plain "ve".
        let t = &run(&e, "او و کتاب").tokens[1];
        assert_eq!((texts(t), t.level), (vec!["ve"], OtaLevel::Ok));
    }

    #[test]
    fn eyle_reading_makes_a_line_final_ile_check() {
        let (_p, e) = engine();
        let t = &run(&e, "عفو ایله").tokens[1];
        assert_eq!((chosen(t), t.level), ("ile", OtaLevel::Check));
        assert!(texts(t).contains(&"eyle"));
        let t = &run(&e, "کتاب ایله قلم").tokens[1];
        assert_eq!((chosen(t), t.level), ("ile", OtaLevel::Ok));
    }

    #[test]
    fn override_scores_are_shared_out_again() {
        let (_p, e) = engine();
        let s = e.sentence(
            "قلم".to_string(),
            vec![],
            vec![over(0, OtaLayerKind::Latin, "kalemi")],
            false,
        );
        let sum: f32 = s.tokens[0].latin.iter().map(|c| c.score).sum();
        assert!((sum - 1.0).abs() < 1e-5, "{sum}");
    }

    #[test]
    fn enclitic_vowel_follows_an_override_and_is_check_after_an_unreadable_word() {
        let (_p, e) = engine();
        assert_eq!(chosen(&run(&e, "ایش ده").tokens[1]), "de");
        let s = e.sentence(
            "ایش ده".to_string(),
            vec![],
            vec![over(0, OtaLayerKind::Latin, "yol")],
            false,
        );
        assert_eq!(s.latin, "Yol da");
        let ocr = vec![OcrWordSpan {
            start: 0,
            end: 6,
            level: WordLevel::Unreadable,
        }];
        let s = e.sentence("قورتلش ده".to_string(), ocr, vec![], false);
        assert_eq!(s.tokens[1].level, OtaLevel::Check);
    }

    #[test]
    fn engine_reports_version_and_hit_rate() {
        let (_p, e) = engine();
        assert_eq!(e.lexicon_version(), "test-1");
        assert!(e.lexicon_id().starts_with("test-1+"), "{}", e.lexicon_id());
        assert_eq!(OtaEngine::rules_only().lexicon_id(), "");
        let words = ["کتاب", "کتابلر", "قورتلش", "قلم"]
            .map(String::from)
            .to_vec();
        assert!((e.hit_rate(words) - 0.75).abs() < 1e-6);
        assert_eq!(e.hit_rate(vec![]), 0.0);
    }
}
