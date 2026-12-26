//! Word-level present-day Turkish draft of a transliterated sentence and
//! the lexicon view behind the meaning card.
//!
//! The modern layer keeps the Latin layer's tokens, order and syntax; only
//! a token's text may change, in this order of precedence:
//!
//! 1. the user's modern-layer override of the token;
//! 2. the user's own modern word for the form ([`UserLexEntry::modern`]);
//! 3. a fixed phrase whose record is `safe_replace`: its first word shows
//!    the record's first modern equivalent, the other words show nothing;
//! 4. a headword or stem whose record, found under the word's exact key,
//!    is `safe_replace`: the stem becomes the first modern equivalent and
//!    the suffixes are formed again for the new stem;
//! 5. otherwise the Latin text.
//!
//! A suffix is formed again only where regular Turkish rules decide it.
//! Where the new stem's own properties would decide it (final p/ç/t/k
//! voicing, a dropped narrow vowel, loans that take front suffixes, buffer
//! consonants), the word keeps its Latin text: no replacement is better
//! than a wrong one. A stem from the closed-class list (function words and
//! inflected verbs such as etdi, oldı, edüp) takes no suffix at all: what
//! follows it is a further verb ending or an enclitic (ettiği, edip de),
//! which the suffix table cannot form. A bare `ده` may be the conjunction
//! `de` written joined (kitabda = kitapta or kitap da), and `کی` after it the
//! conjunction `ki`; a chain with either keeps the Latin text, except `کی`
//! after the pronominal locative `نده` (kitabındaki). A joined `ایله`
//! (ile or -(y)le) and a vowel-initial suffix after a vowel at any place
//! in the chain (dünyası + ı) also keep the Latin text.

use super::lexicon::{
    Harmony, LexMatch, LexRecord, Lexicon, MAX_PHRASE_WORDS, Origin, Suffix, gaf_letters, gaf_mask,
    pack_key,
};
use super::translit::{
    CLOSED_CLASS_SOURCE, OtaSource, OtaToken, UserLexEntry, UserLexicon, Vowel, analyses,
    is_closed_class, is_latin_vowel, pick_form,
};
use std::collections::BTreeMap;

/// One lexicon record as the meaning card shows it. `sources` are the
/// manifest names of the record's sources.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LexEntryView {
    pub latin: Vec<String>,
    pub modern: Vec<String>,
    pub origin: Origin,
    pub gloss: String,
    pub sources: Vec<String>,
    pub unverified: bool,
}

/// Records whose headword key is exactly the key of `form` and fits its
/// `گ` letters. A respelled match is left out: it may be another word, and
/// the card must not show another word's meaning. Empty means the word is
/// not a headword; [`lookup_record`] finds the record a reading used.
pub fn lookup(lex: &Lexicon, form: &str) -> Vec<LexEntryView> {
    let mask = gaf_mask(form);
    let Some((LexMatch::Exact, records)) = lex.lookup(form) else {
        return Vec::new();
    };
    records
        .iter()
        .filter(|r| r.fits_gaf(mask))
        .map(|r| view(lex, r))
        .collect()
}

/// Record `id` ([`OtaCandidate::lex_id`](super::translit::OtaCandidate))
/// as the meaning card shows it: the record a suffixed or izafet word was
/// read by. `None` for an id the lexicon does not have.
pub fn lookup_record(lex: &Lexicon, id: u32) -> Option<LexEntryView> {
    lex.record(id).map(|r| view(lex, r))
}

/// The card's view of `record`. The closed-class list is named without the
/// file it is built from.
fn view(lex: &Lexicon, record: &LexRecord) -> LexEntryView {
    LexEntryView {
        latin: record.latin.clone(),
        modern: record.modern.clone(),
        origin: record.origin,
        gloss: record.gloss.clone(),
        sources: record
            .source_ids
            .iter()
            .map(|&id| lex.source_name(id))
            .filter(|name| !name.is_empty())
            .map(|name| {
                if name.starts_with(CLOSED_CLASS_SOURCE) {
                    CLOSED_CLASS_SOURCE
                } else {
                    name
                }
            })
            .map(str::to_string)
            .collect(),
        unverified: record.unverified,
    }
}

/// Modern-layer text of every token (see the module notes). `words` holds
/// each token's written form, `None` for numbers and punctuation;
/// `latin` holds the Latin layer texts; `overrides` the user's modern-layer
/// texts by token. A quoted sentence changes only by overrides.
pub(super) fn modern_layer(
    lex: &Lexicon,
    user: &UserLexicon,
    tokens: &[OtaToken],
    words: &[Option<&str>],
    latin: &[String],
    overrides: &BTreeMap<usize, String>,
    quoted: bool,
) -> Vec<String> {
    let mut out: Vec<Option<String>> = vec![None; tokens.len()];
    for (&i, text) in overrides {
        if let Some(slot) = out.get_mut(i) {
            *slot = Some(text.clone());
        }
    }
    if !quoted {
        for (i, word) in words.iter().enumerate() {
            if out[i].is_none()
                && let Some(word) = word
                && let Some(text) = user
                    .get(&pack_key(word))
                    .and_then(|e: &UserLexEntry| e.modern.clone())
                    .filter(|t| !t.trim().is_empty())
            {
                out[i] = Some(text);
            }
        }
        replace_phrases(lex, tokens, words, &mut out);
        for i in 0..tokens.len() {
            if out[i].is_none()
                && let Some(word) = words[i]
            {
                out[i] = replace_word(lex, &tokens[i], word);
            }
        }
    }
    out.into_iter()
        .zip(latin)
        .map(|(m, l)| m.unwrap_or_else(|| l.clone()))
        .collect()
}

/// The chosen candidate's pack record, when the token was read from the
/// pack and the user has not typed a reading of their own.
fn chosen_id(t: &OtaToken) -> Option<u32> {
    if !matches!(
        t.source,
        OtaSource::Lexicon | OtaSource::Morph | OtaSource::User
    ) {
        return None;
    }
    t.latin.get(t.chosen as usize)?.lex_id
}

/// Whether `id` names one of `records` in `lex`.
fn among(lex: &Lexicon, records: &[LexRecord], id: u32) -> bool {
    records.iter().any(|r| lex.record_id(r) == Some(id))
}

/// A record whose first modern equivalent may stand in for the word.
fn replacement(record: &LexRecord) -> Option<&str> {
    record
        .modern
        .first()
        .filter(|_| record.safe_replace)
        .map(String::as_str)
}

/// Fixed phrases read as one by the Latin layer: every word of the phrase
/// still has no modern text and its chosen reading comes from one of the
/// phrase's records, and the record at the first word is `safe_replace`.
fn replace_phrases(
    lex: &Lexicon,
    tokens: &[OtaToken],
    words: &[Option<&str>],
    out: &mut [Option<String>],
) {
    let mut i = 0;
    while i < tokens.len() {
        let run: Vec<&str> = (i..tokens.len().min(i + MAX_PHRASE_WORDS))
            .map_while(|j| {
                words[j].filter(|_| out[j].is_none() && tokens[j].source == OtaSource::Lexicon)
            })
            .collect();
        let found = lex.phrase(&run).and_then(|(n, records)| {
            let ids: Option<Vec<u32>> = tokens[i..i + n].iter().map(chosen_id).collect();
            let ids = ids?;
            if !ids.iter().all(|&id| among(lex, records, id)) {
                return None;
            }
            let text = replacement(lex.record(ids[0])?)?;
            Some((n, text.to_string()))
        });
        match found {
            Some((n, text)) => {
                out[i] = Some(text);
                for slot in &mut out[i + 1..i + n] {
                    *slot = Some(String::new());
                }
                i += n;
            }
            None => i += 1,
        }
    }
}

/// Modern text of one word read as a headword or as a stem with suffixes,
/// when its record is found under the word's exact key and is
/// `safe_replace`; `None` otherwise or when the suffixes cannot be formed.
fn replace_word(lex: &Lexicon, t: &OtaToken, word: &str) -> Option<String> {
    let id = chosen_id(t)?;
    let chosen = t.latin.get(t.chosen as usize)?;
    if chosen.stem.is_none() {
        let Some((LexMatch::Exact, records)) = lex.lookup(word) else {
            return None;
        };
        let record = lex.record(id)?;
        // An izafet twin or a lower-cased name is not the record's word.
        if !among(lex, records, id) || !record.latin.contains(&chosen.text) {
            return None;
        }
        return replacement(record).map(str::to_string);
    }
    let record = lex.record(id)?;
    if is_closed_class(lex, record) {
        return None;
    }
    let stem = replacement(record)?;
    let analysis = analyses(lex, &pack_key(word), &gaf_letters(word))
        .into_iter()
        .find(|a| a.text == chosen.text && a.lex_id == Some(id))?;
    // The record's vowel class holds only for its own word.
    let harmony = if record.latin.first().map(String::as_str) == Some(stem) {
        record.harmony
    } else {
        Harmony::Unknown
    };
    with_suffixes(stem, harmony, &analysis.chain)
}

/// `stem` followed by `chain`, each suffix in the form the stem calls for;
/// `None` where regular rules do not decide the form (see the module
/// notes).
fn with_suffixes(stem: &str, harmony: Harmony, chain: &[&Suffix]) -> Option<String> {
    let first = chain.first()?;
    // A joined ایله is "ile" or "-(y)le", which the table does not decide.
    if has_conjunction(chain) || chain.iter().any(|s| s.arabic == "ایله") {
        return None;
    }
    if stem.is_empty()
        || !stem.chars().all(char::is_alphabetic)
        || stem.chars().next().is_some_and(char::is_uppercase)
    {
        return None;
    }
    let vowel = Vowel::of(stem, harmony);
    if harmony == Harmony::Unknown && irregular_harmony(stem) {
        return None;
    }
    let form = pick_form(first, vowel, stem);
    let last = stem.chars().last()?;
    let after_vowel = is_latin_vowel(last);
    match form.chars().next() {
        None => return None,
        // Hiatus (oda + ı) or an unknown voicing / vowel drop before a vowel.
        Some(c) if is_latin_vowel(c) => {
            if after_vowel || "pçtk".contains(last) || drops_vowel(stem) {
                return None;
            }
        }
        // A buffer consonant belongs after a vowel only.
        Some('y' | 's') if !after_vowel => return None,
        Some(_) => {}
    }
    let mut text = format!("{stem}{form}");
    let mut vowel = vowel;
    if form.chars().any(is_latin_vowel) {
        vowel = Vowel::of(&form, Harmony::Unknown);
    }
    for s in &chain[1..] {
        let form = pick_form(s, vowel, &text);
        let hiatus = text.chars().last().is_some_and(is_latin_vowel)
            && form.chars().next().is_some_and(is_latin_vowel);
        if form.is_empty() || hiatus {
            return None;
        }
        if form.chars().any(is_latin_vowel) {
            vowel = Vowel::of(&form, Harmony::Unknown);
        }
        text.push_str(&form);
    }
    Some(text)
}

/// A chain that may hold the conjunction `de` or `ki` written joined: a
/// bare `ده`, or a `کی` not after the pronominal locative `نده`.
fn has_conjunction(chain: &[&Suffix]) -> bool {
    chain.iter().enumerate().any(|(k, s)| {
        s.arabic == "ده" || (s.arabic == "کی" && (k == 0 || chain[k - 1].arabic != "نده"))
    })
}

/// Stems whose suffix vowels Turkish does not take from the last vowel in
/// every word: a circumflexed last vowel (hâl → hâli), a back vowel before
/// a final l (hayal → hayaller), a doubled vowel (saat → saati) and a final
/// consonant cluster (kalp → kalpler).
fn irregular_harmony(stem: &str) -> bool {
    let chars: Vec<char> = stem.chars().collect();
    let Some(last_vowel) = chars.iter().rposition(|&c| is_latin_vowel(c)) else {
        return true;
    };
    let v = chars[last_vowel];
    let tail = &chars[last_vowel + 1..];
    let doubled = last_vowel > 0 && chars[last_vowel - 1] == v;
    matches!(v, 'â' | 'î' | 'û')
        || ("aıou".contains(v) && tail == ['l'])
        || doubled
        || tail.len() >= 2
}

/// A stem whose last syllable may lose its narrow vowel before a vowel
/// suffix (oğul → oğlu, akıl → aklı): two vowels or more, the last narrow
/// and between two consonants.
fn drops_vowel(stem: &str) -> bool {
    let chars: Vec<char> = stem.chars().collect();
    let vowels = chars.iter().filter(|&&c| is_latin_vowel(c)).count();
    let n = chars.len();
    vowels >= 2
        && n >= 3
        && "ıiuü".contains(chars[n - 2])
        && !is_latin_vowel(chars[n - 3])
        && !is_latin_vowel(chars[n - 1])
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ota::engine::OtaEngine;
    use crate::ota::lexicon::{ManifestInput, SourceInfo, parse_suffixes, write_pack};
    use crate::ota::translit::{
        OtaLayerKind, OtaSentence, OtaSource, TokenOverride, UserLexEntry, turkish_lower,
    };
    use std::path::PathBuf;
    use std::sync::Arc;

    const KAMUS: &str = "Kâmûs-ı Türkî (1901)";

    fn rec(latin: &str, origin: Origin, modern: &[&str], safe: bool) -> LexRecord {
        LexRecord {
            latin: vec![latin.to_string()],
            latin_scholarly: None,
            pos: None,
            origin,
            harmony: Harmony::Unknown,
            freq: 100,
            modern: modern.iter().map(|s| s.to_string()).collect(),
            gloss: String::new(),
            source_ids: vec![0],
            safe_replace: safe,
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

    fn engine() -> (Pack, Arc<OtaEngine>) {
        use std::sync::atomic::{AtomicUsize, Ordering};
        static N: AtomicUsize = AtomicUsize::new(0);
        let dir = std::env::temp_dir().join(format!(
            "ota-simplify-{}-{}",
            std::process::id(),
            N.fetch_add(1, Ordering::SeqCst)
        ));
        let _ = std::fs::remove_dir_all(&dir);
        let mut kutubhane = rec("kütübhâne", Origin::Mix, &["kitaplık", "kütüphane"], true);
        kutubhane.gloss = "Kitapların saklandığı yer.".to_string();
        kutubhane.source_ids = vec![1, 0];
        let entries: Vec<(String, LexRecord)> = vec![
            ("کتبخانه".into(), kutubhane),
            ("تألیف".into(), rec("te'lîf", Origin::Ar, &["yazma"], false)),
            (
                "حکومت".into(),
                rec("hükûmet", Origin::Ar, &["hükümet"], true),
            ),
            ("سنیه".into(), rec("seniyye", Origin::Ar, &[], false)),
            ("کتاب".into(), rec("kitap", Origin::Ar, &[], false)),
            ("دنیا".into(), rec("dünyâ", Origin::Ar, &["dünya"], true)),
            ("مکتب".into(), rec("mekteb", Origin::Ar, &["okul"], true)),
            ("شمس".into(), rec("şems", Origin::Ar, &["güneş"], true)),
        ];
        // Inflected verbs from the closed-class list (source id 2).
        let closed = |latin: &str, modern: &str| {
            let mut r = rec(latin, Origin::Tr, &[modern], true);
            r.source_ids = vec![2];
            r
        };
        let mut entries = entries;
        entries.push(("ایتدی".into(), closed("etdi", "etti")));
        entries.push(("ایدوب".into(), closed("edüp", "edip")));
        entries.push(("اولدی".into(), closed("oldı", "oldu")));
        // The phrase's second reading is one word long, as a word's reading
        // would be: a phrase record must still never replace a single word.
        let mut hukumet_seniyye = rec("hükûmet-i seniyye", Origin::Ar, &["Osmanlı hükümeti"], true);
        hukumet_seniyye.latin.push("hükûmet-i".to_string());
        let phrases = vec![(
            vec!["حکومت".to_string(), "سنیه".to_string()],
            hukumet_seniyye,
        )];
        let table = std::fs::read_to_string(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../../../tools/ota/suffixes.tsv"
        ))
        .expect("shipped suffix table");
        let source = |name: &str| SourceInfo {
            name: name.to_string(),
            license: "CC-BY-SA-4.0".to_string(),
            url: "https://example.org".to_string(),
            sha256: "00".repeat(32),
        };
        let manifest = ManifestInput {
            version: "test-1".to_string(),
            created: "2026-12-25T00:00:00Z".to_string(),
            license: "CC-BY-SA-4.0".to_string(),
            attribution: "Test".to_string(),
            sources: vec![
                source("Vikisözlük"),
                source(KAMUS),
                source(&format!("{CLOSED_CLASS_SOURCE} (test)")),
            ],
            extra_files: vec![],
            langid_scale: None,
        };
        write_pack(
            &entries,
            &phrases,
            &parse_suffixes(&table).unwrap(),
            &manifest,
            &dir,
        )
        .unwrap();
        let engine = OtaEngine::open(dir.to_string_lossy().into_owned()).unwrap();
        (Pack(dir), engine)
    }

    fn run(e: &OtaEngine, text: &str) -> OtaSentence {
        e.sentence(text.to_string(), vec![], vec![], false)
    }

    fn slice(s: &str, start: u32, end: u32) -> String {
        let units: Vec<u16> = s.encode_utf16().collect();
        String::from_utf16(&units[start as usize..end as usize]).unwrap()
    }

    fn modern_of(s: &OtaSentence, i: usize) -> String {
        let r = s.modern_ranges[i];
        slice(&s.modern, r.start, r.end)
    }

    fn latin_of(s: &OtaSentence, i: usize) -> String {
        let r = s.latin_ranges[i];
        slice(&s.latin, r.start, r.end)
    }

    #[test]
    fn safe_single_word_replaced_with_suffix_regenerated() {
        let (_p, e) = engine();
        let s = run(&e, "کتب کتبخانه‌لر");
        assert_eq!(latin_of(&s, 1), "kütübhâneler");
        assert_eq!(modern_of(&s, 1), "kitaplıklar");
        let s = run(&e, "کتبخانه");
        assert_eq!(s.modern, "Kitaplık");
        assert_eq!(s.latin, "Kütübhâne");
        assert_eq!(s.modern_replaced, [0]);
        // dünyâ → dünya: the plural follows the new stem's last vowel.
        assert_eq!(run(&e, "دنیالر").modern, "Dünyalar");
    }

    #[test]
    fn unsafe_record_not_replaced() {
        let (_p, e) = engine();
        let s = run(&e, "تألیف");
        assert_eq!(s.modern, s.latin);
        assert!(s.modern_replaced.is_empty());
        // A respelled match (izafet ی dropped) may be another word: never replaced.
        let s = run(&e, "دنیای");
        assert_eq!(s.modern, s.latin);
        assert!(s.modern_replaced.is_empty());
    }

    #[test]
    fn suffix_failure_keeps_latin() {
        let (_p, e) = engine();
        // hükümet + accusative: whether t voices is a property of the word.
        let s = run(&e, "حکومتی");
        assert_eq!(s.latin, "Hükûmeti");
        assert_eq!(s.modern, s.latin);
        assert!(s.modern_replaced.is_empty());
        // okul ends in a back vowel + l, where loans take front suffixes
        // (hayaller): the plural is not generated.
        let s = run(&e, "مکتبلر");
        assert_eq!(s.modern, s.latin);
        // kitaplık + -sı: the buffer form after a consonant would be wrong.
        let s = run(&e, "کتبخانه‌سی");
        assert_eq!(s.modern, s.latin);
        assert!(s.modern_replaced.is_empty());
        // The chosen izafet reading hükûmet-i carries an ending the record's
        // modern word lacks.
        let s = e.sentence(
            "حکومت کتاب".to_string(),
            vec![],
            vec![TokenOverride {
                token: 0,
                layer: OtaLayerKind::Latin,
                text: "hükûmet-i".to_string(),
            }],
            false,
        );
        assert_eq!(s.latin, "Hükûmet-i kitap");
        assert_eq!(s.modern, s.latin);
    }

    #[test]
    fn inflected_verb_takes_no_suffix() {
        let (_p, e) = engine();
        assert_eq!(run(&e, "ایتدی").modern, "Etti");
        assert_eq!(run(&e, "ایدوب").modern, "Edip");
        // ettiği, ettiğinin, olduğu, edip de: the suffix table would make
        // ettiki, ettinnin, olduki and edipte.
        for word in ["ایتدیکی", "ایتدیکنک", "اولدیکی", "ایدوبده"] {
            let s = run(&e, word);
            assert_eq!(s.modern, s.latin, "{word}");
            assert!(s.modern_replaced.is_empty(), "{word}");
        }
    }

    #[test]
    fn joined_conjunction_keeps_latin() {
        let (_p, e) = engine();
        // dünyada or dünya da: a bare ده may be the conjunction.
        let s = run(&e, "دنیاده");
        assert_eq!(s.modern, s.latin);
        assert!(s.modern_replaced.is_empty());
        let s = run(&e, "دنیادهکی");
        assert_eq!(s.modern, s.latin);
        assert!(s.modern_replaced.is_empty());
    }

    #[test]
    fn later_suffix_hiatus_or_joined_ile_keeps_latin() {
        let (_p, e) = engine();
        assert_eq!(run(&e, "دنیاسی").modern, "Dünyası");
        // dünyası + a vowel-initial case form, and a joined ile: the table
        // would make dünyasıı, dünyasıa and güneşile.
        for word in ["دنیاسیی", "دنیاسیه", "شمسایله", "دنیاسیایله"] {
            let s = run(&e, word);
            assert_eq!(s.modern, s.latin, "{word}");
            assert!(s.modern_replaced.is_empty(), "{word}");
        }
    }

    #[test]
    fn case_only_override_is_not_replaced() {
        let (_p, e) = engine();
        let s = e.sentence(
            "کتاب کتاب".to_string(),
            vec![],
            vec![TokenOverride {
                token: 1,
                layer: OtaLayerKind::Modern,
                text: "Kitap".to_string(),
            }],
            false,
        );
        assert_eq!(s.modern, "Kitap Kitap");
        assert!(s.modern_replaced.is_empty());
    }

    #[test]
    fn phrase_replaces_izafet_chain() {
        let (_p, e) = engine();
        let s = run(&e, "حکومت سنیه کتاب");
        assert_eq!(s.latin, "Hükûmet-i seniyye kitap");
        assert_eq!(s.modern, "Osmanlı hükümeti kitap");
        assert_eq!(modern_of(&s, 0), "Osmanlı hükümeti");
        assert_eq!(modern_of(&s, 1), "");
        assert_eq!(s.modern_replaced, [0, 1]);
    }

    #[test]
    fn syntax_order_unchanged() {
        let (_p, e) = engine();
        let text = "کتبخانه‌لر ، حکومت سنیه تألیف کتاب ١٣٢٦ .";
        let s = run(&e, text);
        let plain = e.sentence(text.to_string(), vec![], vec![], true);
        assert_eq!(s.tokens.len(), plain.tokens.len());
        assert_eq!(s.modern_ranges.len(), s.tokens.len());
        let mut last = 0;
        for (i, r) in s.modern_ranges.iter().enumerate() {
            assert_eq!(r.token as usize, i);
            assert!(r.start >= last && r.end >= r.start);
            last = r.end;
            assert_eq!(s.tokens[i].src_start, plain.tokens[i].src_start);
        }
        assert_eq!(s.modern, "Kitaplıklar, Osmanlı hükümeti te'lîf kitap 1326.");
    }

    #[test]
    fn modern_override_wins() {
        let (_p, e) = engine();
        let over = |token: u32, text: &str| TokenOverride {
            token,
            layer: OtaLayerKind::Modern,
            text: text.to_string(),
        };
        let s = e.sentence(
            "کتبخانه کتاب".to_string(),
            vec![],
            vec![over(0, "kütüphane")],
            false,
        );
        assert_eq!(s.modern, "Kütüphane kitap");
        assert_eq!(s.modern_replaced, [0]);
        // An override inside a phrase keeps the phrase from replacing its words.
        let s = e.sentence(
            "حکومت سنیه".to_string(),
            vec![],
            vec![over(1, "yüce")],
            false,
        );
        assert_eq!(s.modern, "Hükûmet-i yüce");
        assert_eq!(s.modern_replaced, [1]);
        // The user's own modern word applies wherever the form occurs.
        e.set_user_lexicon(vec![UserLexEntry {
            form: "تألیف".to_string(),
            latin: None,
            modern: Some("yazma".to_string()),
        }]);
        assert_eq!(run(&e, "تألیف").modern, "Yazma");
    }

    #[test]
    fn lookup_returns_sources_by_name() {
        let (_p, e) = engine();
        let got = e.lookup("كتبخانه".to_string());
        assert_eq!(got.len(), 1);
        let v = &got[0];
        assert_eq!(v.latin, ["kütübhâne"]);
        assert_eq!(v.modern, ["kitaplık", "kütüphane"]);
        assert_eq!(v.origin, Origin::Mix);
        assert_eq!(v.gloss, "Kitapların saklandığı yer.");
        assert_eq!(v.sources, [KAMUS, "Vikisözlük"]);
        assert!(!v.unverified);
    }

    #[test]
    fn lookup_missing_is_empty() {
        let (_p, e) = engine();
        assert!(e.lookup("قلم".to_string()).is_empty());
        assert!(e.lookup(String::new()).is_empty());
        // Only a respelling matches: the card does not show another word's meaning.
        assert!(e.lookup("دنیای".to_string()).is_empty());
    }

    /// The record the Latin layer read a word by: the chosen candidate of
    /// a word that is no headword itself.
    fn read_record(e: &OtaEngine, text: &str, token: usize) -> Option<LexEntryView> {
        let s = run(e, text);
        let t = &s.tokens[token];
        let id = t.latin[t.chosen as usize].lex_id?;
        e.lookup_record(id)
    }

    /// A suffixed word is no headword, and its candidate's stem is Latin
    /// text, but the record its reading used is found by the candidate's id.
    #[test]
    fn suffixed_word_finds_the_record_its_reading_used() {
        let (_p, e) = engine();
        assert!(e.lookup("کتابلری".to_string()).is_empty());
        let s = run(&e, "کتابلری");
        let t = &s.tokens[0];
        assert_eq!(t.latin[t.chosen as usize].stem.as_deref(), Some("kitap"));
        assert!(e.lookup("kitap".to_string()).is_empty());
        let got = read_record(&e, "کتابلری", 0).expect("the reading's record");
        assert_eq!(got.latin, ["kitap"]);
        assert_eq!(got.sources, ["Vikisözlük"]);
        assert!(e.lookup_record(u32::MAX).is_none());
    }

    /// An izafet ending is read through the bare headword; the card finds
    /// the same record the reading used.
    #[test]
    fn izafet_word_finds_the_record_its_reading_used() {
        let (_p, e) = engine();
        assert!(e.lookup("دنیای".to_string()).is_empty());
        let got = read_record(&e, "دنیای عمان", 0).expect("the reading's record");
        assert_eq!(got.latin, ["dünyâ"]);
        assert_eq!(got.modern, ["dünya"]);
    }

    /// The closed-class list is named without the file it is built from.
    #[test]
    fn closed_class_source_is_named_without_its_file() {
        let (_p, e) = engine();
        let got = e.lookup("ایتدی".to_string());
        assert_eq!(got[0].sources, [CLOSED_CLASS_SOURCE]);
        let rules = OtaEngine::rules_only();
        let got = rules.lookup("و".to_string());
        assert_eq!(got[0].sources, [CLOSED_CLASS_SOURCE]);
    }

    #[test]
    fn replaced_indices_match_changed_tokens() {
        let (_p, e) = engine();
        let s = run(&e, "کتبخانه‌لر حکومت سنیه تألیف حکومتی کتبخانه ، دنیالر");
        let changed: Vec<u32> = (0..s.tokens.len())
            .filter(|&i| turkish_lower(&modern_of(&s, i)) != turkish_lower(&latin_of(&s, i)))
            .map(|i| i as u32)
            .collect();
        assert_eq!(s.modern_replaced, changed);
        assert_eq!(s.modern_replaced, [0, 1, 2, 5, 7]);
    }

    /// With the real pack, over the acceptance set's Ottoman rows and any
    /// files named in `OKUMAHANE_OTA_TEXT` (`:`-separated, one sentence per
    /// line): every sentence keeps one modern range per token and
    /// `modern_replaced` names exactly the tokens whose text changed. Prints
    /// how many word tokens were replaced.
    #[test]
    #[ignore = "needs a lexicon pack: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn real_pack_replacements_match_changed_tokens() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let e = OtaEngine::open(dir).unwrap();
        // Checked by hand against present-day Turkish: the expected modern
        // word, or `None` where the word must keep its Latin text.
        let expected: [(&str, Option<&str>); 10] = [
            ("ایتدی", Some("Etti")),
            ("ایدوب", Some("Edip")),
            ("اولدیغی", Some("Olduğu")),
            ("اولدقده", Some("Olduğunda")),
            ("ایتدیکی", None),
            ("ایتدیکنک", None),
            ("ایتدیکنده", None),
            ("اولدیکی", None),
            ("اولدییی", None),
            ("ایدوبده", None),
        ];
        for (word, want) in expected {
            let s = run(&e, word);
            match want {
                Some(want) => assert_eq!(s.modern, want, "{word}"),
                None => {
                    assert_eq!(s.modern, s.latin, "{word}");
                    assert!(s.modern_replaced.is_empty(), "{word}");
                }
            }
        }
        let tsv = std::fs::read_to_string(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../test/resources/ota/langid_acceptance.tsv"
        ))
        .unwrap();
        let mut lines: Vec<String> = tsv
            .lines()
            .filter(|r| r.starts_with("Ottoman\t"))
            .filter_map(|r| r.split('\t').nth(3).map(str::to_string))
            .collect();
        for path in std::env::var("OKUMAHANE_OTA_TEXT")
            .unwrap_or_default()
            .split(':')
            .filter(|p| !p.is_empty())
        {
            let text = std::fs::read_to_string(path).unwrap();
            lines.extend(
                text.lines()
                    .filter(|l| !l.trim().is_empty())
                    .map(str::to_string),
            );
        }
        let (mut words, mut replaced) = (0, 0);
        for line in &lines {
            let s = run(&e, line);
            assert_eq!(s.modern_ranges.len(), s.tokens.len());
            let changed: Vec<u32> = (0..s.tokens.len())
                .filter(|&i| turkish_lower(&modern_of(&s, i)) != turkish_lower(&latin_of(&s, i)))
                .map(|i| i as u32)
                .collect();
            assert_eq!(s.modern_replaced, changed, "{line}");
            for &i in &s.modern_replaced {
                let i = i as usize;
                println!("{} → {}", latin_of(&s, i), modern_of(&s, i));
            }
            words += s
                .tokens
                .iter()
                .filter(|t| {
                    t.src_end > t.src_start
                        && t.source != OtaSource::Punct
                        && t.source != OtaSource::Number
                })
                .count();
            replaced += s.modern_replaced.len();
        }
        println!(
            "lines {} word tokens {words} replaced {replaced}",
            lines.len()
        );
    }

    /// With the real pack: the card's two paths that the synthetic pack
    /// alone cannot prove. A word of the fixed phrase بناء علیه is read by
    /// the phrase record, not by its own headword; an izafet ending (دنیای)
    /// is no headword and is read by the bare headword's record.
    #[test]
    #[ignore = "needs a lexicon pack: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn real_pack_card_records_for_phrase_and_izafet() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let e = OtaEngine::open(dir).unwrap();
        let s = run(&e, "بناء علیه");
        for (i, form) in ["بناء", "علیه"].into_iter().enumerate() {
            let id = chosen_id(&s.tokens[i]).expect("phrase id");
            let record = e.lookup_record(id).expect("phrase record");
            println!("{form}: {:?} / {:?}", record.latin, record.modern);
            assert_eq!(record.latin[0].split_whitespace().count(), 2, "{form}");
            assert!(!e.lookup(form.to_string()).contains(&record), "{form}");
        }
        assert!(e.lookup("دنیای".to_string()).is_empty());
        let s = run(&e, "دنیای فانی");
        let id = chosen_id(&s.tokens[0]).expect("izafet id");
        let record = e.lookup_record(id).expect("izafet record");
        println!("دنیای: {:?} / {:?}", record.latin, record.modern);
        assert!(e.lookup("دنیا".to_string()).contains(&record));
    }
}
