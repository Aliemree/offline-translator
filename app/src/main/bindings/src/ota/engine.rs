//! The transliteration engine as one object for the app: an open lexicon
//! pack, the user's own entries and the placeholder text of unreadable words.

use super::detect::{OtaDetection, QuoteKind, classify_sentence_with_model, detect_with_model};
use super::lexicon::{Lexicon, OtaError};
use super::simplify::{self, LexEntryView};
use super::translit::{
    OcrWordSpan, OtaSentence, TokenOverride, UserLexEntry, UserLexicon, has_pack_reading,
    transliterate, user_lexicon,
};
use std::path::Path;
use std::sync::{Arc, RwLock};

/// Shown for an unreadable word until the app sets its own text.
const DEFAULT_PLACEHOLDER: &str = "[?]";

#[derive(uniffi::Object)]
pub struct OtaEngine {
    lexicon: Lexicon,
    user: RwLock<UserLexicon>,
    placeholder: RwLock<String>,
}

#[uniffi::export]
impl OtaEngine {
    /// Opens the lexicon pack in `lexicon_dir` (see [`Lexicon::open`]).
    #[uniffi::constructor]
    pub fn open(lexicon_dir: String) -> Result<Arc<Self>, OtaError> {
        let lexicon = Lexicon::open(Path::new(&lexicon_dir))?;
        Ok(Arc::new(OtaEngine {
            lexicon,
            user: RwLock::new(UserLexicon::new()),
            placeholder: RwLock::new(DEFAULT_PLACEHOLDER.to_string()),
        }))
    }

    /// An engine without a lexicon pack: the built-in closed-class list
    /// ([`Lexicon::builtin`]) reads the function words and `olmak`/`etmek`
    /// forms, the user's own entries come next, and every other word is
    /// read by the spelling rules, never `Ok`. [`OtaEngine::lexicon_version`]
    /// is empty.
    #[uniffi::constructor]
    pub fn rules_only() -> Arc<Self> {
        Arc::new(OtaEngine {
            lexicon: Lexicon::builtin(),
            user: RwLock::new(UserLexicon::new()),
            placeholder: RwLock::new(DEFAULT_PLACEHOLDER.to_string()),
        })
    }

    /// Replaces the user's entries; a later entry for the same form wins.
    pub fn set_user_lexicon(&self, entries: Vec<UserLexEntry>) {
        let map = user_lexicon(entries);
        *self.user.write().unwrap_or_else(|e| e.into_inner()) = map;
    }

    /// Text the Latin layer shows for an unreadable word.
    pub fn set_placeholder(&self, text: String) {
        *self.placeholder.write().unwrap_or_else(|e| e.into_inner()) = text;
    }

    /// Transliterates one sentence; see [`transliterate`].
    pub fn sentence(
        &self,
        text: String,
        ocr: Vec<OcrWordSpan>,
        overrides: Vec<TokenOverride>,
        quote_off: bool,
    ) -> OtaSentence {
        let user = self.user.read().unwrap_or_else(|e| e.into_inner());
        let placeholder = self.placeholder.read().unwrap_or_else(|e| e.into_inner());
        transliterate(
            &self.lexicon,
            &user,
            &placeholder,
            &text,
            &ocr,
            &overrides,
            quote_off,
        )
    }

    /// Language of `text`: the rules first, then the pack's n-gram model
    /// for text they leave undecided (see [`detect_with_model`]). Without
    /// `langid.bin` in the pack this equals `detect_ottoman`.
    pub fn detect(&self, text: String) -> OtaDetection {
        detect_with_model(&text, self.lexicon.langid())
    }

    /// Quotation class of one sentence with the pack's n-gram model (see
    /// [`classify_sentence_with_model`]); the class [`OtaEngine::sentence`]
    /// uses.
    pub fn quote_kind(&self, text: String) -> QuoteKind {
        classify_sentence_with_model(&text, self.lexicon.langid())
    }

    /// The pack's records for `form` as the meaning card shows them (see
    /// [`simplify::lookup`]); empty when the word is not in the lexicon.
    pub fn lookup(&self, form: String) -> Vec<LexEntryView> {
        simplify::lookup(&self.lexicon, &form)
    }

    /// Record `lex_id` of a reading's candidate as the meaning card shows it
    /// (see [`simplify::lookup_record`]): the record a suffixed or izafet
    /// word was read by. `None` for an id this lexicon does not have.
    pub fn lookup_record(&self, lex_id: u32) -> Option<LexEntryView> {
        simplify::lookup_record(&self.lexicon, lex_id)
    }

    /// Whether the open pack carries the n-gram language model.
    pub fn has_language_model(&self) -> bool {
        self.lexicon.langid().is_some()
    }

    /// Data version of the open pack.
    pub fn lexicon_version(&self) -> String {
        self.lexicon.version().to_string()
    }

    /// Identity of the open pack's content (see [`Lexicon::id`]): readings
    /// and their record ids hold only for this id. Two packs with the same
    /// data version but other files have different ids. Empty without a
    /// pack.
    pub fn lexicon_id(&self) -> String {
        self.lexicon.id().to_string()
    }

    /// Share of the non-empty `words` the pack or the user's entries can
    /// read (as a headword or a stem with suffixes); 0 when there are none.
    pub fn hit_rate(&self, words: Vec<String>) -> f32 {
        let user = self.user.read().unwrap_or_else(|e| e.into_inner());
        let words: Vec<&str> = words
            .iter()
            .map(|w| w.trim())
            .filter(|w| !w.is_empty())
            .collect();
        if words.is_empty() {
            return 0.0;
        }
        let hits = words
            .iter()
            .filter(|w| {
                user.get(&super::lexicon::pack_key(w))
                    .is_some_and(|e| e.latin.is_some())
                    || has_pack_reading(&self.lexicon, w)
            })
            .count();
        hits as f32 / words.len() as f32
    }
}

#[cfg(test)]
mod tests {
    use super::super::translit::{OtaLevel, OtaSource};
    use super::*;

    /// Without a pack the engine still reads every word by the spelling
    /// rules, and none of those readings is trusted as OK.
    #[test]
    fn rules_only_engine_reads_without_a_pack() {
        let engine = OtaEngine::rules_only();
        assert_eq!(engine.lexicon_version(), "");
        assert!(!engine.has_language_model());
        let sentence = engine.sentence("مکتب کتاب".to_string(), vec![], vec![], false);
        let words: Vec<_> = sentence
            .tokens
            .iter()
            .filter(|t| t.source != super::super::translit::OtaSource::Punct)
            .collect();
        assert_eq!(words.len(), 2);
        assert!(words.iter().all(|t| !t.latin.is_empty()), "{sentence:?}");
        assert!(
            words
                .iter()
                .all(|t| t.level != super::super::translit::OtaLevel::Ok)
        );
        assert!(!sentence.latin.trim().is_empty());
        assert!(engine.lookup("کتاب".to_string()).is_empty());
    }

    /// Without a pack the most common function words and verb forms still
    /// get their hand-checked reading, not a letter-rule guess.
    #[test]
    fn rules_only_reads_the_closed_class() {
        let engine = OtaEngine::rules_only();
        assert_eq!(engine.lexicon_version(), "");
        for (word, want) in [
            ("و", "ve"),
            ("بو", "bu"),
            ("بر", "bir"),
            ("اولمق", "olmak"),
            ("اولدی", "oldı"),
            ("ایتمک", "etmek"),
            ("اولور", "olur"),
            ("ایکی", "iki"),
        ] {
            let s = engine.sentence(format!("کتاب {word}"), vec![], vec![], false);
            let token = s
                .tokens
                .iter()
                .find(|t| t.source != super::super::translit::OtaSource::Punct && t.src_start > 0)
                .expect("second word");
            let chosen = &token.latin[token.chosen as usize].text;
            assert_eq!(chosen, want, "{word}: {s:?}");
        }
    }

    /// The built-in list keeps the pack builder's rules: each row is one
    /// record of the closed-class source, a spelling with two readings
    /// keeps both in list order, and no short key may be replaced.
    #[test]
    fn builtin_lexicon_holds_every_closed_class_row() {
        let lex = Lexicon::builtin();
        assert_eq!(lex.version(), "");
        assert_eq!(lex.records("بو")[0].latin, ["bu"]);
        let ben: Vec<_> = lex
            .records("بن")
            .iter()
            .map(|r| r.latin[0].as_str())
            .collect();
        assert_eq!(ben, ["ben", "bin"]);
        assert!(lex.records("و").iter().all(|r| !r.safe_replace));
        assert!(lex.records("اولمق").iter().all(|r| r.safe_replace));
        assert!(!lex.suffixes().is_empty());
    }

    /// Without a pack a suffixed closed-class word keeps its analysis: a
    /// short stem with two hand-checked readings (بن ben/bin, سن sen/sinn,
    /// بر bir/ber) is evidence, not a word cut in two.
    #[test]
    fn rules_only_reads_suffixed_closed_class_stems() {
        let engine = OtaEngine::rules_only();
        for (word, want) in [
            ("بنم", "benim"),
            ("سنک", "senin"),
            ("برینک", "birinin"),
            ("بردن", "birden"),
            ("برینی", "birini"),
            ("برله", "birle"),
            ("سنهدر", "senedir"),
            ("اوله", "ola"),
            ("ایکی", "iki"),
        ] {
            let s = engine.sentence(format!("کتاب {word}"), vec![], vec![], false);
            let token = &s.tokens[1];
            assert_eq!(
                token.latin[token.chosen as usize].text, want,
                "{word}: {s:?}"
            );
        }
    }

    /// Bare اول in running text is the demonstrative "ol" before a noun;
    /// the public-domain law text has it seven times and never "evvel".
    #[test]
    fn rules_only_reads_bare_ol_in_public_domain_lines() {
        let engine = OtaEngine::rules_only();
        for line in [
            "ایلیه‌ و اول امر و نهی محضا امر و نهی",
            "مداخله‌ ایتمش دیو اول ماموریتدن رفع",
            "سویلدیلر دیو اول وكیل مطلق سویلیانلردن",
            "جمله‌ وكلا ضامن و متعهد اولملریله‌ اول",
            "وكالت مطلقه‌دن بالاستیذان دفع و رفعنه‌ اول",
            "جنحه‌سی ظهور ایدر ایسه‌ اول جنده‌ جمله‌",
            "ایدوب متجلسر اولنلرك و اول اوجاغك",
        ] {
            let s = engine.sentence(line.to_string(), vec![], vec![], false);
            let token = s.tokens.iter().find(|t| t.form == "اول").expect(line);
            assert_eq!(
                token.latin[token.chosen as usize].text, "ol",
                "{line}: {s:?}"
            );
        }
    }

    /// Bare اول is "evvel" after an ablative (bundan evvel), a time word
    /// (iki gün evvel, yarım saat evvel), "en" (en evvel) or a chapter word
    /// (fasl-ı evvel), and before "emirde" (evvel emirde); elsewhere it
    /// stays the demonstrative "ol" (Mecelle, held-out pages).
    #[test]
    fn rules_only_reads_evvel_by_its_context() {
        let engine = OtaEngine::rules_only();
        for (line, want) in [
            ("ایسه ده ایران دخت چند كون اول پادشاهك", "evvel"),
            ("بوندن اول", "evvel"),
            ("ایکی کون اول کلدی", "evvel"),
            ("هر شیدن اول", "evvel"),
            ("بارم ساعت اول بالدن چیقمش", "evvel"),
            ("برهفته اول ذهننده", "evvel"),
            ("وهمان اک اول تصادف", "evvel"),
            ("وحال ایسه اول امرده", "evvel"),
            ("فصل اول", "evvel"),
            ("بر عذر ایچون جائز اولان شی اول عذرك زوالیله باطل", "ol"),
            ("بر شیئه مالك اولان كیمسه اول شیئك ضروریاتندن", "ol"),
            ("ترتب ایدهجك حكم اول ایشدن مقصد نه ایسه", "ol"),
            ("ایلیه‌ و اول امر و نهی محضا امر و نهی", "ol"),
        ] {
            let s = engine.sentence(line.to_string(), vec![], vec![], false);
            let token = s.tokens.iter().find(|t| t.form == "اول").expect(line);
            assert_eq!(
                token.latin[token.chosen as usize].text, want,
                "{line}: {s:?}"
            );
            assert_eq!(token.level, OtaLevel::Check, "{line}");
            let other = if want == "ol" { "evvel" } else { "ol" };
            assert!(token.latin.iter().any(|c| c.text == other), "{line}");
        }
    }

    /// Without a pack a suffix analysis that breaks Turkish sound rules is
    /// no reading: a buffer-y suffix after a consonant (سنیه "senye",
    /// بریه "birye") or two vowels meeting at a joint (علیه "Ali'e",
    /// اویله "oula"). The word stays a letter-rule guess.
    #[test]
    fn rules_only_drops_analyses_that_break_the_suffix_joint() {
        let engine = OtaEngine::rules_only();
        for (word, wrong) in [
            ("سنیه", "senye"),
            ("بریه", "birye"),
            ("علیه", "Ali'e"),
            ("اویله", "oula"),
            ("اویلهمی", "oulamı"),
        ] {
            let s = engine.sentence(format!("کتاب {word}"), vec![], vec![], false);
            let token = &s.tokens[1];
            assert_eq!(
                (token.source, token.level),
                (OtaSource::Rule, OtaLevel::Guess),
                "{word}: {s:?}"
            );
            assert!(token.latin.iter().all(|c| c.text != wrong), "{word}: {s:?}");
        }
        // A buffer letter after a vowel is the joint Turkish wants.
        let s = engine.sentence("کتاب نهیه".to_string(), vec![], vec![], false);
        let token = &s.tokens[1];
        assert_eq!(token.latin[token.chosen as usize].text, "neye", "{s:?}");
    }

    /// A name read as the stem of a short suffixed word (علی "Ali" in علیم
    /// alîm) is a guess: the letter reading leads, the analysis stays on
    /// offer.
    #[test]
    fn rules_only_name_stem_with_a_suffix_is_a_guess() {
        let engine = OtaEngine::rules_only();
        let s = engine.sentence("کتاب علیم".to_string(), vec![], vec![], false);
        let token = &s.tokens[1];
        assert_eq!(
            (token.source, token.level),
            (OtaSource::Rule, OtaLevel::Guess),
            "{s:?}"
        );
        assert_ne!(token.latin[token.chosen as usize].text, "Ali'm", "{s:?}");
        assert!(token.latin.iter().any(|c| c.text == "Ali'm"), "{s:?}");
    }

    /// The user's own entries are read without a pack too.
    #[test]
    fn rules_only_engine_uses_user_entries() {
        let engine = OtaEngine::rules_only();
        engine.set_user_lexicon(vec![UserLexEntry {
            form: "کتاب".to_string(),
            latin: Some("kitâb".to_string()),
            modern: None,
        }]);
        let sentence = engine.sentence("کتاب".to_string(), vec![], vec![], false);
        // The first word of a sentence is capitalised.
        assert_eq!(sentence.latin, "Kitâb");
    }

    /// Acceptance set with the real pack: every row, including the
    /// rows the rules alone leave undecided or label wrongly, gets its
    /// expected label, and every `quote:` row its expected quote kind.
    #[test]
    #[ignore = "needs a lexicon pack with langid.bin: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn acceptance_set_gets_expected_labels() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let engine = OtaEngine::open(dir).unwrap();
        assert!(engine.has_language_model());
        let tsv = std::fs::read_to_string(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../test/resources/ota/langid_acceptance.tsv"
        ))
        .unwrap();
        let (mut labels, mut quotes) = (0, 0);
        for row in tsv
            .lines()
            .filter(|r| !r.trim().is_empty() && !r.starts_with('#'))
        {
            let cols: Vec<&str> = row.split('\t').collect();
            let (expected, name, text) = (cols[0], cols[2], cols[3]);
            if let Some(kind) = expected.strip_prefix("quote:") {
                let got = engine.quote_kind(text.to_string());
                assert_eq!(format!("{got:?}"), kind, "{name}");
                quotes += 1;
            } else {
                let got = engine.detect(text.to_string());
                assert_eq!(format!("{:?}", got.label), expected, "{name}: {got:?}");
                labels += 1;
            }
        }
        assert_eq!((labels, quotes), (13, 46));
    }
}
