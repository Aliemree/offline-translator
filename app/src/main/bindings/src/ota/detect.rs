//! Rule-based language detection for Arabic-script text (Ottoman Turkish,
//! Persian, Arabic, Urdu) and quotation classes for single sentences.
//!
//! The rules need no pack. They count cue words; a text that the rules
//! cannot decide is reported as `Undecided`, never guessed. When the
//! lexicon pack carries the n-gram model (`langid.bin`), it decides text
//! the rules leave undecided, and checks an Ottoman label that rests only
//! on endings Persian shares; any other rule decision stands.

use super::langid::LangId;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OtaLabel {
    Ottoman,
    Persian,
    Arabic,
    Urdu,
    Undecided,
    NotArabicScript,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OtaDetection {
    pub label: OtaLabel,
    pub ottoman_hits: u32,
    pub words: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum QuoteKind {
    None,
    Arabic,
    Persian,
}

/// Fewest words for a language decision; shorter text is `Undecided`
/// (cue rates over a handful of words are noise).
const MIN_WORDS: u32 = 20;
/// Cue words per 100 words a language needs before it can be chosen.
const MIN_CUES_PER_100: u32 = 3;
/// Most Ottoman cue words per full 100 words, counted over at least 100
/// words, a Persian, Arabic or Urdu text may carry: a page of 90 or 150
/// words may carry 1, a page of 200 words 2. Turkish suffixes and verb
/// endings are near absent from those languages, so a text with more
/// Ottoman cues is never labelled with them. Rounding down keeps real
/// Ottoman pages, which readers of this app open far more often than
/// Persian ones, out of the Arabic and Urdu labels.
const MAX_FOREIGN_OTTOMAN_PER_100: u32 = 1;
/// Lead in cue words the chosen language needs over the next count (over
/// Persian and Arabic together for Ottoman). A lead of one cue word is
/// within the noise of a single paragraph.
const MIN_LEAD: u32 = 2;
/// Share of Arabic-block letters (percent) that makes a text Arabic-script.
const MIN_ARABIC_LETTER_PERCENT: usize = 60;
/// Share of vowel-marked letters (percent) that makes a sentence Arabic.
const MIN_HARAKAT_PERCENT: usize = 30;
/// Share of the cue-carrying words (percent) that, in a vowelled sentence,
/// keeps an Ottoman sentence out of the Arabic class.
const MIN_VOWELLED_OTTOMAN_PERCENT: usize = 30;
/// Share of words (percent) that makes a sentence a quote.
const MIN_QUOTE_CUE_PERCENT: usize = 60;
/// Fewest words in a quote.
const MIN_QUOTE_WORDS: usize = 3;
/// Fewest Persian cue words in a Persian quote.
const MIN_PERSIAN_QUOTE_CUES: usize = 2;
/// Fewest words for a model decision on rule-undecided text.
const MIN_MODEL_WORDS: u32 = 3;
/// Least lead, in nats per n-gram, of the model's class over the next one
/// before an undecided text or sentence takes it. Chosen on a development
/// set of single lines (Wikipedia intros, Wikisource Ottoman) kept apart
/// from training and test text: 0.05 labelled 4 of 1 191 lines wrongly,
/// 0.1 two, at 1.8 % of lines left undecided.
const MIN_MODEL_MARGIN: f32 = 0.1;
/// Fewest Arabic or Persian cue words before the model may make an
/// undecided sentence a quote. One cue word is enough only for a Persian
/// quote whose cue word is Persian ([`MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN`]);
/// one cue word never makes an Arabic quote.
const MIN_MODEL_QUOTE_CUES: usize = 2;
/// Fewest words of a sentence the model may make a quote. A quote is
/// copied, not transliterated, so a false quote hides Ottoman text from the
/// Latin layer. Ottoman headings and set phrases full of Arabic material
/// (فصل اول فی بیان الطهارة, السلطان الغازی عبد الحمید خان ثانی,
/// بناء علیه مجلس عمومی الیوم) run to 4–7 words and the model reads them as
/// Arabic with leads up to 0.77. Chosen on reviewer probes of such phrases:
/// 6 words left two of them quotes, 7 one, 8 none.
const MIN_MODEL_QUOTE_WORDS: usize = 8;
/// Leading words of a sentence that may hold an opening formula
/// (فی الواقع, علی الخصوص, بناء علیه). A model quote needs a cue word after
/// them: an Ottoman sentence that only opens with an Arabic formula stays
/// unquoted at any length.
const OPENING_FORMULA_WORDS: usize = 2;
/// Least model lead for a quote with [`MIN_MODEL_QUOTE_CUES`] cue words,
/// set higher than [`MIN_MODEL_MARGIN`] because a false quote is costly.
/// Ottoman phrases that open with an Arabic formula carry two Arabic cue
/// words and a lead of 0.11–0.19 (علی الخصوص …, فی الحقیقه …,
/// شیخ الاسلام و مفتی الانام); their close variants reach 0.2–0.64, which
/// is why the word count and the opening rule above also apply.
const MIN_MODEL_QUOTE_MARGIN: f32 = 0.2;
/// Least model lead for a Persian quote with a single Persian cue word.
/// Both quote margins were chosen on the quote path itself
/// (`ota_langid_build --measure` on the test lines and on İntibâh, Mecelle
/// and Rübâb odd-page lines; the development set held no Ottoman false
/// quote to tune on): one cue word at 0.1 made 15 of 10 946 Ottoman book
/// lines Persian quotes, at 0.3 three (3-word OCR fragments), keeping a
/// Persian quote recall of 79 % against 66 % with two cue words required.
const MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN: f32 = 0.3;

const ZWNJ: char = '\u{200C}';

/// Ottoman cue words (key form). `بر` is left out: it is just as frequent
/// as a Persian preposition.
const OTTOMAN_WORDS: &[&str] = &[
    "ایله",
    "ایچون",
    "ایدی",
    "ایدر",
    "ایدن",
    "ایسه",
    "اشبو",
    "اولوب",
    "اولان",
    "دیو",
    "بو",
    "شو",
    "ده",
    "دن",
    "لر",
    "لری",
    "لرک",
    "یوق",
    "دکل",
    "اوراده",
    "بوراده",
    "شوراده",
    "اورادن",
    "بورادن",
    "شورادن",
];
/// Ottoman verb endings (key form): gerund, past, reported past, aorist,
/// progressive and copula. They are written only on Turkish verbs; each
/// keeps at least two letters before it, and none counts on an ال-initial
/// word (الطیور).
const OTTOMAN_VERB_ENDINGS: &[&str] = &[
    "مغله", "مکله", "یوب", "یلوب", "لنوب", "دوب", "لدی", "تدی", "لندی", "لمش", "تمش", "نمش", "یور",
    "لور", "لنور", "مشدر", "درلر", "یدر",
];
/// Ottoman plural and infinitive endings (key form); a word must keep at
/// least two letters before them.
const OTTOMAN_ENDINGS: &[&str] = &["لری", "لرک", "لر", "مق", "مک"];
/// Ottoman locative and ablative endings (key form); a word must keep at
/// least three letters before them, and see `has_case_ending` for the
/// Persian endings they are not.
const OTTOMAN_CASE_ENDINGS: &[&str] = &["ده", "دن"];
/// Persian participle, agentive, noun and infinitive endings that end in
/// ده or دن: ده/دن after a long vowel letter (رسیده, فرستاده, بوده,
/// آینده, پرونده, مانده, افتادن, نمودن), after ر (کرده, پرده, کردن),
/// and the -nd and -mad stems (خواندن, افکنده, آمده), the -kade place
/// nouns after ش and ه (دانشکده, دهکده; the Ottoman -mekte form مکده
/// stays a cue), Arabic loans in -ade and -ide (قاعده, مساعده, فائده,
/// مشاهده, معاهده; only these two -ahede words, so پادشاهده stays a cue),
/// the agentives درخشنده, ارزنده, شرمنده and the adjective متمدن. Each
/// entry is long enough to leave the common Ottoman locatives on ز, ر and
/// م (یوزنده, اوزرنده, مقامنده) as cues. The Ottoman plural case endings
/// لرده and لردن stay cues. Ottoman words with these endings (زمانده,
/// عثماندن, شهرده, اعضادن) are lost as cues; the Ottoman verb endings
/// carry the page instead.
const PERSIAN_DE_ENDINGS: &[&str] = &[
    "یده",
    "یدن",
    "رده",
    "ردن",
    "اده",
    "ادن",
    "وده",
    "ودن",
    "انده",
    "ینده",
    "ونده",
    "اندن",
    "کنده",
    "کندن",
    "آمده",
    "آمدن",
    "شکده",
    "هکده",
    "اعده",
    "ائده",
    "مشاهده",
    "معاهده",
    "خشنده",
    "ارزنده",
    "شرمنده",
    "تمدن",
];
/// Persian ده words matched whole: برنده (winner) as an ending would also
/// take the Ottoman قبرنده (kabrinde). The Ottoman برنده (birinde) is lost
/// as a cue.
const PERSIAN_DE_WORDS: &[&str] = &["برنده"];
/// Persian past participles شده and زده closing a compound (انجام‌شده,
/// حیرت‌زده). They are taken as Persian when written after ZWNJ, or joined
/// after a stem of at least 4 letters: the Ottoman locatives on ش and ز
/// (ایشده, باشده, یوزده, دکزده, کونشده) have shorter stems; longer ones
/// (اوموزده) are lost as cues.
const PERSIAN_PARTICIPLE_PARTS: &[&str] = &["شده", "زده"];
const MIN_PARTICIPLE_STEM: usize = 4;
/// Persian agentive nouns in -ande on a consonant stem, matched as word
/// endings so that compounds (استفاده‌کننده) count too.
const PERSIAN_AGENT_ENDINGS: &[&str] = &[
    "کننده",
    "خواننده",
    "نویسنده",
    "دارنده",
    "سازنده",
    "فروشنده",
    "گیرنده",
    "دهنده",
    "بخشنده",
    "پرنده",
    "زننده",
    "رساننده",
];
/// Persian cue words (key form). Standalone می and نمی are handled apart:
/// Ottoman writes the question particle as می after a verb.
const PERSIAN_WORDS: &[&str] = &["را", "است", "هست", "نیست"];
/// Persian suffixes written after ZWNJ (key form).
const PERSIAN_ZWNJ_SUFFIXES: &[&str] = &[
    "ها", "های", "هایی", "هایش", "تر", "ترین", "ام", "ایم", "اید", "اند", "ای", "است",
];
/// Persian verb prefixes (key form), written before ZWNJ or joined.
const PERSIAN_VERB_PREFIXES: &[&str] = &["می", "نمی", "همی"];
/// Persian present-tense personal endings that a joined می/نمی verb
/// carries: میکند, میرود, میگوید, میرویم.
const PERSIAN_VERB_ENDINGS: &[&str] = &["ند", "ید", "ود", "یم"];
/// Turkish and Persian words that start with ال but carry no Arabic
/// article: forms of almak, elli, altın and ile written after ال, and
/// الفبا (alphabet).
const TURKISH_AL_WORDS: &[&str] = &[
    "الدم",
    "الدی",
    "الدک",
    "الدق",
    "الدیلر",
    "الدیغی",
    "الور",
    "المش",
    "اللی",
    "التون",
    "الیله",
    "الوب",
    "الیر",
    "الفبا",
];
/// Turkish ordinal ending: التنجی (altıncı) is no Arabic article word.
const TURKISH_ORDINAL_ENDING: &str = "نجی";
/// Urdu cue words.
const URDU_WORDS: &[&str] = &["کے", "کی", "ہے"];
/// Urdu function words a page needs at least one of before it can be
/// Urdu: stray Urdu letters in an imported text layer are not enough.
const URDU_PAGE_WORDS: &[&str] = &[
    "کے", "ہے", "ہیں", "میں", "نے", "سے", "تھا", "تھی", "تھے", "کا", "کو",
];

/// Extra cues used only for single sentences, where the page cues are too
/// sparse: Arabic and Persian function words that Ottoman prose writes only
/// inside quotations, and Ottoman words and endings (genitive, copula,
/// past and progressive tense) that protect an Ottoman sentence holding an
/// Arabic phrase. `من` is both Arabic (from) and Persian (I).
const ARABIC_SENTENCE_WORDS: &[&str] = &[
    "فی", "من", "علی", "الی", "إلی", "عن", "إن", "إنما", "أن", "لا", "ولا", "الا", "إلا", "لم", "لن",
    "قد", "ثم", "قال", "کان", "هو", "هی", "علیه", "الله",
];
const PERSIAN_SENTENCE_WORDS: &[&str] = &[
    "از", "به", "این", "آن", "با", "ز", "چو", "بود", "شد", "من", "همی",
];
/// `بر`, `وار` and the Ottoman titles (خان, پاشا, افندی, چلبی): a title
/// marks a sultan's or official's name, which title pages and headers print
/// inside long Arabic phrases (السلطان الغازی عبد الحمید خان ثانی بن …).
const OTTOMAN_SENTENCE_WORDS: &[&str] = &["بر", "وار", "خان", "پاشا", "افندی", "چلبی"];
/// Persian compounds that Ottoman prose uses as fixed phrases; their words
/// are not Persian cues inside a sentence.
const PERSIAN_COMPOUNDS_IN_OTTOMAN: &[&[&str]] = &[
    &["از", "جمله"],
    &["از", "آن", "جمله"],
    &["از", "قبیل"],
    &["به", "هر", "حال"],
    &["با", "وجود"],
];
const OTTOMAN_SENTENCE_ENDINGS: &[&str] = &["نک", "ڭ", "در", "مش", "یور", "دی"];

#[derive(Debug, Default, Clone, Copy)]
struct Cues {
    ottoman: bool,
    /// The Ottoman cue is only a locative or ablative ending (ـده, ـدن),
    /// which Persian words also end in (میکده, تابنده, خواندن).
    ottoman_case_only: bool,
    persian: bool,
    arabic: bool,
    urdu: bool,
}

/// One word as typed (ZWNJ kept) and as its key form.
struct Word {
    raw: String,
    key: String,
}

/// Language detection of a page or book sample.
///
/// Level 1: unless at least 60 % of the letters are in an Arabic block the
/// text is `NotArabicScript`. Level 2 counts words carrying a cue of each
/// language (one count per word and language). Fewer than 20 words is
/// `Undecided`. A language is chosen only with at least 3 cue words per
/// 100 words and a lead of at least 2 cue words: Urdu over each other
/// count, Ottoman over Persian and Arabic together, Persian and Arabic over
/// each other count. Turkish suffixes and verb endings are near absent
/// from Persian, Arabic and Urdu, so those labels need at most 1 Ottoman
/// cue word per full 100 words (at least 1): Ottoman legal text full of Arabic maxims stays
/// `Undecided`. Urdu also needs one Urdu function word (کے, ہے, میں), so
/// stray Urdu letters in a text layer do not make a page Urdu. Anything
/// else is `Undecided`: the rules choose no label they cannot support.
#[uniffi::export]
pub fn detect_ottoman(text: String) -> OtaDetection {
    rule_detect(&text).0
}

/// The rule detection, and whether an `Ottoman` label rests only on
/// locative and ablative endings (every Ottoman cue word is ـده/ـدن and
/// nothing else). Persian shares those endings, so with a language model
/// such a label is checked by the model (see [`detect_with_model`]).
fn rule_detect(text: &str) -> (OtaDetection, bool) {
    let text = super::normalize::fold_presentation_forms(text);
    let words = words(&text);
    let n = words.len() as u32;
    if !is_arabic_script(&text) {
        let d = OtaDetection {
            label: OtaLabel::NotArabicScript,
            ottoman_hits: 0,
            words: n,
        };
        return (d, false);
    }
    let (mut ott, mut fa, mut ar, mut ur) = (0u32, 0u32, 0u32, 0u32);
    let mut case_only = true;
    for i in 0..words.len() {
        let c = cues(&words, i);
        case_only &= !c.ottoman || c.ottoman_case_only;
        ott += u32::from(c.ottoman);
        fa += u32::from(c.persian);
        ar += u32::from(c.arabic);
        ur += u32::from(c.urdu);
    }
    let urdu_word = words
        .iter()
        .any(|w| URDU_PAGE_WORDS.contains(&w.raw.as_str()));
    let enough = |hits: u32| hits * 100 >= MIN_CUES_PER_100 * n;
    let leads = |hits: u32, others: &[u32]| others.iter().all(|&o| hits >= o + MIN_LEAD);
    let label = if n < MIN_WORDS {
        OtaLabel::Undecided
    } else if enough(ott) && leads(ott, &[fa + ar, ur]) {
        OtaLabel::Ottoman
    } else if ott > MAX_FOREIGN_OTTOMAN_PER_100 * (n.max(100) / 100) {
        OtaLabel::Undecided
    } else if urdu_word && enough(ur) && leads(ur, &[ott, fa, ar]) {
        OtaLabel::Urdu
    } else if enough(fa) && leads(fa, &[ott, ar, ur]) {
        OtaLabel::Persian
    } else if enough(ar) && leads(ar, &[ott, fa, ur]) {
        OtaLabel::Arabic
    } else {
        OtaLabel::Undecided
    };
    let d = OtaDetection {
        label,
        ottoman_hits: ott,
        words: n,
    };
    (d, label == OtaLabel::Ottoman && case_only)
}

/// Quotation class of one sentence inside an Ottoman book.
///
/// A quote sentence is not transliterated, so the rule leans to `None`:
/// a mixed sentence is transliterated and never lost.
///
/// Sentences of fewer than 3 words are never quotes. Each word is marked
/// Ottoman, Arabic or Persian by its cues (page cues plus the sentence-only
/// lists above; a word with cues of several languages counts for each).
/// - The last word carries an Ottoman verb ending or is an Ottoman
///   predicate word (یوق, دکل, ایدی): `None`. Arabic and Persian quotes do
///   not end in a Turkish verb.
/// - At least 30 % of the Arabic letters carry a vowel mark: Arabic when a
///   word carries an Arabic cue, unless at least 30 % of the cue-carrying
///   words are Ottoman (vowelled Ottoman primers and verse); else `None`.
/// - At least 60 % of all words carry an Arabic cue and Arabic cue words
///   outnumber Ottoman and Persian ones together: Arabic.
/// - At least 2 words carry a Persian cue, they are at least 60 % of the
///   cue-carrying words and outnumber Arabic ones: Persian. The share is
///   taken over cue-carrying words because Persian verse carries few cues.
///   Persian compounds that Ottoman uses as set phrases (از جمله, با وجود,
///   به هر حال), and an این or آن right after one, carry no Persian cue.
#[uniffi::export]
pub fn classify_sentence(text: String) -> QuoteKind {
    sentence_rule(&text).0
}

/// The rule class of one sentence and, when the rules left it undecided
/// (see [`classify_sentence_with_model`]), the [`Undecided`] counts the
/// model quote path checks.
fn sentence_rule(text: &str) -> (QuoteKind, Option<Undecided>) {
    let text = super::normalize::fold_presentation_forms(text);
    let words = words(&text);
    let n = words.len();
    if n < MIN_QUOTE_WORDS || !is_arabic_script(&text) || is_ottoman_predicate(&words[n - 1].key) {
        return (QuoteKind::None, None);
    }
    let (mut cued, mut ott, mut fa, mut ar) = (0usize, 0usize, 0usize, 0usize);
    for i in 0..n {
        let c = sentence_cues(&words, i);
        if c.ottoman || c.persian || c.arabic {
            cued += 1;
        }
        ott += usize::from(c.ottoman);
        fa += usize::from(c.persian);
        ar += usize::from(c.arabic);
    }
    let (letters, marked) = vowelled_letters(&text);
    if letters > 0 && marked * 100 >= MIN_HARAKAT_PERCENT * letters {
        let kind = if ar == 0 || (ott > 0 && ott * 100 >= MIN_VOWELLED_OTTOMAN_PERCENT * cued) {
            QuoteKind::None
        } else {
            QuoteKind::Arabic
        };
        return (kind, None);
    }
    if ar * 100 >= MIN_QUOTE_CUE_PERCENT * n && ar > fa + ott {
        (QuoteKind::Arabic, None)
    } else if fa >= MIN_PERSIAN_QUOTE_CUES && fa * 100 >= MIN_QUOTE_CUE_PERCENT * cued && fa > ar {
        (QuoteKind::Persian, None)
    } else if ott == 0 && ar + fa > 0 {
        // A word with both cues counts once.
        let mut u = Undecided {
            words: n,
            ..Undecided::default()
        };
        for i in 0..n {
            let c = sentence_cues(&words, i);
            if c.arabic || c.persian {
                u.cues += 1;
                u.persian += usize::from(c.persian);
                u.last_cue = i;
            }
        }
        u.non_arabic_spelling = words
            .iter()
            .any(|w| has_non_arabic_spelling(&w.raw) || is_ottoman_nisba(&w.key));
        (QuoteKind::None, Some(u))
    } else {
        (QuoteKind::None, None)
    }
}

/// A sentence the rules leave undecided, as the model quote path sees it.
#[derive(Debug, Default)]
struct Undecided {
    /// Words carrying an Arabic or Persian cue.
    cues: usize,
    /// Words carrying a Persian cue.
    persian: usize,
    /// Index of the last word carrying an Arabic or Persian cue.
    last_cue: usize,
    /// Words in the sentence.
    words: usize,
    /// A word is spelled in a way Arabic never writes
    /// ([`has_non_arabic_spelling`], [`is_ottoman_nisba`]).
    non_arabic_spelling: bool,
}

/// An Ottoman or Persian nisba adjective with a final ه where Arabic writes
/// ة (عثمانیه, رسمیه, ملکیه): ـیه after at least three letters, on a word
/// that is not ال-initial. Arabic ـیه words are a pronoun on a short stem
/// (علیه, الیه, لدیه); longer ones (والدیه) are rare.
fn is_ottoman_nisba(key: &str) -> bool {
    !key.starts_with("ال") && ends_with_after(key, "یه", 3)
}

/// A letter Arabic does not write (پ, چ, ژ, گ, ڭ) or the izafet he with
/// hamza (ۀ, هٔ) of Ottoman and Persian: such a word rules out an Arabic
/// quote, though not a Persian one.
fn has_non_arabic_spelling(raw: &str) -> bool {
    raw.chars()
        .any(|c| matches!(c, 'پ' | 'چ' | 'ژ' | 'گ' | 'ڭ' | '\u{06C0}'))
        || raw.contains("\u{0647}\u{0654}")
}

/// [`detect_ottoman`] with the n-gram model as level 3. A rule decision
/// stands, except an `Ottoman` label whose every Ottoman cue word is only a
/// ـده/ـدن ending, which Persian words share (میکده, تابنده): such a text,
/// like an `Undecided` one of at least 3 words, takes the model's class
/// when the model leads the next class by at least [`MIN_MODEL_MARGIN`]
/// nats per n-gram; otherwise it keeps the rule label. Without a model this
/// is [`detect_ottoman`].
pub fn detect_with_model(text: &str, model: Option<&LangId>) -> OtaDetection {
    let (d, case_only_ottoman) = rule_detect(text);
    let Some(model) = model else {
        return d;
    };
    let open = d.label == OtaLabel::Undecided || case_only_ottoman;
    if !open || d.words < MIN_MODEL_WORDS {
        return d;
    }
    match model.classify(text) {
        (label, margin) if label != OtaLabel::Undecided && margin >= MIN_MODEL_MARGIN => {
            OtaDetection { label, ..d }
        }
        _ => d,
    }
}

/// [`classify_sentence`] with the n-gram model for undecided sentences.
/// A sentence is undecided when the rules return `None` only because the
/// Arabic or Persian cue words fall short of the quote shares: it has at
/// least 3 words, at least one Arabic or Persian cue word, no Ottoman cue
/// word and no vowel marks deciding it. Such a sentence of at least
/// [`MIN_MODEL_QUOTE_WORDS`] words with a cue word after the first
/// [`OPENING_FORMULA_WORDS`] is an Arabic or Persian quote when the model
/// says so with at least [`MIN_MODEL_QUOTE_MARGIN`] and the sentence has at
/// least [`MIN_MODEL_QUOTE_CUES`] Arabic or Persian cue words, or a Persian
/// quote when it has a Persian cue word and the model leads by at least
/// [`MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN`]. A word Arabic never spells so
/// ([`has_non_arabic_spelling`], [`is_ottoman_nisba`]) rules out a model
/// Arabic quote. Every other sentence keeps the rule result.
pub fn classify_sentence_with_model(text: &str, model: Option<&LangId>) -> QuoteKind {
    let (kind, u) = sentence_rule(text);
    let (Some(u), Some(model)) = (u, model) else {
        return kind;
    };
    let cues = u.cues;
    let (label, margin) = model.classify(text);
    let quote = match label {
        OtaLabel::Arabic if !u.non_arabic_spelling => QuoteKind::Arabic,
        OtaLabel::Persian => QuoteKind::Persian,
        _ => return kind,
    };
    // Ottoman headings and set phrases are short and open with an Arabic
    // formula; a quote needs enough words and a cue word past the opening.
    let open = u.words >= MIN_MODEL_QUOTE_WORDS && u.last_cue >= OPENING_FORMULA_WORDS;
    let two_cues = open && cues >= MIN_MODEL_QUOTE_CUES && margin >= MIN_MODEL_QUOTE_MARGIN;
    let one_cue_persian = open
        && quote == QuoteKind::Persian
        && u.persian > 0
        && margin >= MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN;
    if two_cues || one_cue_persian {
        quote
    } else {
        kind
    }
}

/// Words carrying an Arabic or Persian cue in a sentence the rules leave
/// undecided, `None` for a sentence the rules decide. Used by measurement
/// to see which sentences the model may make quotes.
pub fn undecided_sentence_cues(text: &str) -> Option<usize> {
    sentence_rule(text).1.map(|u| u.cues)
}

fn is_mark(c: char) -> bool {
    matches!(c,
        '\u{0610}'..='\u{061A}' | '\u{064B}'..='\u{065F}' | '\u{0670}' | '\u{06D6}'..='\u{06ED}')
}

fn is_harakat(c: char) -> bool {
    matches!(c, '\u{064B}'..='\u{0652}' | '\u{0670}')
}

fn is_arabic_block(c: char) -> bool {
    matches!(c,
        '\u{0600}'..='\u{06FF}' | '\u{0750}'..='\u{077F}' | '\u{08A0}'..='\u{08FF}'
        | '\u{FB50}'..='\u{FDFF}' | '\u{FE70}'..='\u{FEFF}')
}

fn is_letter(c: char) -> bool {
    c.is_alphabetic() && !is_mark(c)
}

/// Level 1: at least 60 % of the letters lie in an Arabic block. Text
/// without letters is not Arabic-script.
fn is_arabic_script(text: &str) -> bool {
    let (mut letters, mut arabic) = (0usize, 0usize);
    for c in text.chars().filter(|&c| is_letter(c)) {
        letters += 1;
        arabic += usize::from(is_arabic_block(c));
    }
    letters > 0 && arabic * 100 >= MIN_ARABIC_LETTER_PERCENT * letters
}

/// Arabic letters, and those followed by at least one vowel mark.
fn vowelled_letters(text: &str) -> (usize, usize) {
    let (mut letters, mut marked) = (0usize, 0usize);
    let mut last_counted = false;
    for c in text.chars() {
        if is_harakat(c) {
            if !last_counted && letters > 0 {
                marked += 1;
                last_counted = true;
            }
        } else if is_letter(c) && is_arabic_block(c) {
            letters += 1;
            last_counted = false;
        } else if !is_mark(c) {
            last_counted = true;
        }
    }
    (letters, marked)
}

/// Words of `text`: runs of letters, marks, digits, tatweel and the
/// zero-width joiners; a run without a letter (a number, a verse mark) is
/// not a word.
fn words(text: &str) -> Vec<Word> {
    let part_of_word =
        |c: char| c.is_alphanumeric() || is_mark(c) || matches!(c, '\u{0640}' | ZWNJ | '\u{200D}');
    text.split(|c: char| !part_of_word(c))
        .filter(|w| w.chars().any(is_letter))
        .map(|w| Word {
            raw: w.to_string(),
            key: super::normalize::key_form(w),
        })
        .collect()
}

/// `key` ends with `suffix` and keeps at least `before` letters before it.
fn ends_with_after(key: &str, suffix: &str, before: usize) -> bool {
    key.ends_with(suffix) && key.chars().count() >= suffix.chars().count() + before
}

/// `key` ends with `suffix` and keeps at least two letters before it.
fn ends_with_suffix(key: &str, suffix: &str) -> bool {
    ends_with_after(key, suffix, 2)
}

/// Ottoman locative or ablative ending that is not a Persian ده/دن word
/// or an Arabic article word (المدن, البدن).
fn has_case_ending(key: &str) -> bool {
    let persian = PERSIAN_DE_ENDINGS
        .iter()
        .chain(PERSIAN_AGENT_ENDINGS)
        .any(|s| key.ends_with(s))
        || PERSIAN_DE_WORDS.contains(&key)
        || PERSIAN_PARTICIPLE_PARTS
            .iter()
            .any(|s| ends_with_after(key, s, MIN_PARTICIPLE_STEM));
    !key.starts_with("ال")
        && OTTOMAN_CASE_ENDINGS
            .iter()
            .any(|s| ends_with_after(key, s, 3))
        && (!persian || key.ends_with("لرده") || key.ends_with("لردن"))
}

/// Ottoman verb ending on a word that is not ال-initial.
fn has_verb_ending(key: &str) -> bool {
    !key.starts_with("ال")
        && OTTOMAN_VERB_ENDINGS
            .iter()
            .any(|s| ends_with_suffix(key, s))
}

/// A word that ends an Ottoman sentence and never an Arabic or Persian
/// quote: a verb ending, an infinitive, or a predicate word.
fn is_ottoman_predicate(key: &str) -> bool {
    has_verb_ending(key)
        || ["مق", "مک"].iter().any(|s| ends_with_suffix(key, s))
        || ["یوق", "دکل", "ایدی", "ایدر", "ایسه"].contains(&key)
}

/// Standalone می or نمی before a word with a Persian verb ending (می رود,
/// نمی کنم). After a verb, Ottoman writes the question particle as می
/// (اولور می), which is no Persian cue.
fn is_persian_particle(words: &[Word], i: usize) -> bool {
    PERSIAN_VERB_PREFIXES[..2].contains(&words[i].key.as_str())
        && words
            .get(i + 1)
            .is_some_and(|w| ['د', 'م', 'ی'].iter().any(|&c| w.key.ends_with(c)))
}

/// Word `i` lies inside a Persian compound that Ottoman uses as a set
/// phrase.
fn in_persian_compound(words: &[Word], i: usize) -> bool {
    PERSIAN_COMPOUNDS_IN_OTTOMAN.iter().any(|phrase| {
        (0..phrase.len()).any(|k| {
            i >= k
                && i - k + phrase.len() <= words.len()
                && phrase
                    .iter()
                    .enumerate()
                    .all(|(j, p)| words[i - k + j].key == *p)
        })
    })
}

/// A plural suffix written apart from its stem after a final ه:
/// خطبه لرده, امتیازیه لرینه.
fn is_detached_plural(words: &[Word], i: usize) -> bool {
    let key = words[i].key.as_str();
    i > 0 && key.starts_with("لر") && words[i - 1].key.ends_with('\u{0647}')
}

/// Arabic article word: ال (or a prefixed وال, بال, فال, کال, لل) before
/// a word, and not a Turkish word that happens to start with ال.
fn is_article_word(key: &str, ottoman: bool) -> bool {
    let len = key.chars().count();
    let article = (key.starts_with("ال") && len >= 4)
        || (["وال", "بال", "فال", "کال", "لل"]
            .iter()
            .any(|p| key.starts_with(p))
            && len >= 5);
    article
        && !ottoman
        && !TURKISH_AL_WORDS.contains(&key)
        && !key.ends_with(TURKISH_ORDINAL_ENDING)
}

/// A joined Persian present-tense verb: میکند, نمیرود.
fn is_joined_persian_verb(key: &str) -> bool {
    PERSIAN_VERB_PREFIXES.iter().any(|p| key.starts_with(p))
        && key.chars().count() >= 5
        && PERSIAN_VERB_ENDINGS.iter().any(|s| key.ends_with(s))
}

/// Page cues of word `i`.
fn cues(words: &[Word], i: usize) -> Cues {
    let w = &words[i];
    let key = w.key.as_str();
    let parts: Vec<String> = w.raw.split(ZWNJ).map(super::normalize::key_form).collect();
    let zwnj_participle = parts.len() > 1
        && parts
            .last()
            .is_some_and(|p| PERSIAN_PARTICIPLE_PARTS.contains(&p.as_str()));
    let case_ending = has_case_ending(key) && !zwnj_participle;
    let other_ottoman = OTTOMAN_WORDS.contains(&key)
        || key.contains('\u{06AD}')
        || OTTOMAN_ENDINGS.iter().any(|s| ends_with_suffix(key, s))
        || has_verb_ending(key)
        || is_detached_plural(words, i);
    let ottoman = case_ending || other_ottoman;

    let zwnj_prefix = parts.len() > 1 && PERSIAN_VERB_PREFIXES.contains(&parts[0].as_str());
    let zwnj_suffix = parts.len() > 1
        && parts[1..]
            .iter()
            .any(|p| PERSIAN_ZWNJ_SUFFIXES.contains(&p.as_str()));
    let persian = PERSIAN_WORDS.contains(&key)
        || is_persian_particle(words, i)
        || zwnj_prefix
        || zwnj_suffix
        || is_joined_persian_verb(key);

    let arabic = is_article_word(key, ottoman)
        || key == "الذی"
        || key == "التی"
        || key.ends_with('\u{0629}');

    let urdu = w
        .raw
        .chars()
        .any(|c| matches!(c, '\u{06D2}' | '\u{06D3}' | '\u{06BA}' | '\u{06C1}'))
        || URDU_WORDS.contains(&w.raw.as_str())
        || URDU_WORDS.contains(&key);

    Cues {
        ottoman,
        ottoman_case_only: case_ending && !other_ottoman,
        persian,
        arabic,
        urdu,
    }
}

/// Cues of word `i` inside a single sentence: page cues plus the
/// sentence-only lists.
fn sentence_cues(words: &[Word], i: usize) -> Cues {
    let mut c = cues(words, i);
    let key = words[i].key.as_str();
    c.ottoman |= OTTOMAN_SENTENCE_WORDS.contains(&key)
        || OTTOMAN_SENTENCE_ENDINGS
            .iter()
            .any(|s| ends_with_suffix(key, s));
    c.arabic |= ARABIC_SENTENCE_WORDS.contains(&key) && !c.ottoman;
    c.persian |= PERSIAN_SENTENCE_WORDS.contains(&key);
    if in_persian_compound(words, i) || is_compound_demonstrative(words, i) {
        c.persian = false;
    }
    c
}

/// این or آن right after a Persian compound that Ottoman uses as a set
/// phrase (با وجود این, از جمله این): part of the phrase, no Persian cue.
fn is_compound_demonstrative(words: &[Word], i: usize) -> bool {
    ["این", "آن"].contains(&words[i].key.as_str())
        && PERSIAN_COMPOUNDS_IN_OTTOMAN.iter().any(|phrase| {
            i >= phrase.len()
                && phrase
                    .iter()
                    .enumerate()
                    .all(|(j, p)| words[i - phrase.len() + j].key == *p)
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    // Kanun-ı Esasi (1876), articles 1-7, from tools/eval/ota/texts_pd_ota.txt.
    // Public-domain text; transcription by Vikikaynak contributors, CC BY-SA
    // 4.0, https://wikisource.org/w/index.php?oldid=1350739; no human check.
    const OTTOMAN_KANUN: &str = "برنجی ماده‌ - دولت عثمانیه‌ ممالك و قطعات \
حاضره‌یی و ایلات ممتزه‌یی محتوی و یكوجود اولمغله‌ حیچ \
بر زمانده‌ حیچ بر سببله‌ تفریق قبول ایتمز. \
ایكنجی ماده‌ - دولت عثمانیه‌نك پای تختی \
استانبول شهریدر و شهر مذكورن سئر بلاد \
ایرو اوله‌رق بر كونه‌ امتیاز و معافیتی \
اوچنجی ماده‌ - سلطنت سنیه‌ء عثمانیه‌ خلافت \
كبرای اسلامیه‌یی حائز اوله‌رق سلاله‌ء آل \
عثماندن اصول قدیمه‌سی وجهله‌ اكبر اولاده‌ \
دردنجی ماده‌ - ذات حضرت پادشاهی حسب \
الحلافه‌ دین اسلامك حامیسی و بالجمله‌ \
تبعه‌ء عثمانیه‌نك حكمدار و پادشاهیدر. \
بشنجی ماده‌ - ذات فضرت پادشهینك نفس \
همایونلری مقدس و غیر مسئولدر. \
التنجی ماده‌ - سلاله‌ء آل عثمانك حقوق \
حریه‌ و اموال و املاك ذاتیه‌ و مادم اخیاهّ \
تخصیصات مالیه‌لری تكافل عمومی تحتنده‌در. \
یدنجی ماده‌ - وکلانك عزل و نصبی و رتبه و \
مناصب توجیهی و نشان اعطاسی و ایالات ممتازه \
نك شرائط امتیازیه لرینه توفيقاً اجرای \
توجیهاتی و مسکوکات ضربی و خطبه لرده نامنك \
ذکری و دول اجنبیه ایله معاهدات عقدی و حرب";

    // Gülhane Hatt-ı Şerifi (1839), opening, same file. Vikikaynak
    // contributors, CC BY-SA 4.0, oldid=1355004; no human check.
    const OTTOMAN_GULHANE: &str = "جمله‌یه‌ معلوم اولدغی اوزره‌ دولت علیه‌مزك \
بدایت ظحورندنبرو احكام جلیله‌ء قرآنیه‌ و \
قوانین شرعیه‌یه‌ كمالیله‌ رعلیت اولندیغندن \
سلطنت سنیه‌مزك قوت و مكنت و بالجمله‌ \
تبعه‌سنك رفاح و معموریتش رتبه‌ء غایته‌ \
واصل اولمشیكن یوزاللی سنه‌ واردر كه‌ غوائل \
متعاقبه‌ و اسباب متنوعه‌یه‌ مبنی نه‌شرع \
شریفه‌ و نه‌ قوانین منیفه‌یه‌ انقیاد و \
امتثال اولنمامق حسبیله‌ اولكی قوت و \
معموریت بالعكس ضعف و فقره‌ مبدل اولمش و \
حالبوكه‌ قوانین شرعیه‌ تحتنده‌ اداره‌ \
اولنمیان ممالكك پایدار اوله‌میه‌جغی \
واضحاتدن بولنمش اولوب جلوس همایونمز روز \
فیروزندنبرو افكار خیریت آثار ملوكانه‌مز \
دحی مجرد اعمار ممالك و انحا و ترفیه‌ اهالی \
و فقرا قضیه‌ء نافعقسنه‌ منحصر و ممالك دولت \
علیه‌مزك موقع جغرافیسنه‌ و اراضیء \
منبته‌سنه‌ و خلقك قابلیت و استعدادلرینه‌ \
نظرا اسباب لازمه‌سنه‌ تشبث اولندیغی حالده‌ \
بش اون سنه‌ ظرفنده‌ بتوفیقه ‌تعالی صور";

    // Sened-i İttifak (1808), from "سبب تحریر", same file. Vikikaynak
    // contributors, CC BY-SA 4.0, oldid=1350004; no human check.
    const OTTOMAN_SENED: &str = "سبب تحریر كتاب میامن نصاب اولدركه‌ جمله‌نك \
ولی نعمتی اولان دولتعلیه‌ء عثمانیه‌ ساطنت \
محمدیه‌ اولوب باعون حضرت خدا ابتدای \
ظحورندن الی بومناهذا مظحر اولدیغی فتوح و \
غالبیت وشان و شوكت اتحاد و اتفاق و رفع \
نفسانیت و شقاق ایله‌ حاصل اولدیغی وارسته‌ء \
قیداشارت اكن بر مدتدنبرو اقتضای كردشچرخ \
كردانله‌ شیرازه‌ءاجزاءنظام پریشان و وكالی \
دولت بیننده‌ وطشره‌ ممالك خاندانلری \
میاننده‌ اسباب شتادن ناشی نفسانیت و شقاق \
حالاتی نمایان اولمق ملابسه‌سیله سلتنت \
سنیه‌نك قوتی صورت تشتته‌ مبدل و داخلا و \
خارجاّ نفوذی محنتل و بو حالت بای و كدا \
واعلی وادنی حقننه‌ یعنی عموماّملت بیضای \
احمدیه‌یه‌ مورث و هن وخلل اولمغله‌ رفته‌ \
رفته‌ نه‌ صورت كریهه‌یی منتج اولدیغی وبغیر";

    // Sa'di, Gulistan, preface (13th century, public domain); typed for this
    // test, not checked against a printed edition.
    const PERSIAN_GULISTAN: &str = "منت خدای را عز و جل که طاعتش موجب قربت است \
و به شکر اندرش مزید نعمت. هر نفسی که فرو می‌رود ممد حیات است و چون بر \
می‌آید مفرح ذات. پس در هر نفسی دو نعمت موجود است و بر هر نعمتی شکری واجب. \
از دست و زبان که برآید کز عهده شکرش به در آید. باران رحمت بی‌حسابش همه را \
رسیده و خوان نعمت بی‌دریغش همه جا کشیده. پرده ناموس بندگان به گناه فاحش \
ندرد و وظیفه روزی به خطای منکر نبرد.";

    // Synthetic Modern Standard Arabic paragraph written for this test.
    const ARABIC_SYNTHETIC: &str = "كان العلم في العصور الوسطى ينتقل من مدينة \
إلى أخرى عبر الرحلات الطويلة التي قام بها العلماء والطلاب. وقد اهتمت المدارس \
الكبيرة بجمع الكتب وحفظها في المكتبة العامة، وكانت المكتبة مفتوحة لكل من أراد \
القراءة والكتابة. ومن أشهر هذه المدارس المدرسة النظامية في بغداد التي أسسها \
الوزير نظام الملك، وهي المدرسة التي درس فيها كثير من العلماء المعروفين في \
التاريخ الإسلامي.";

    // Synthetic Urdu paragraph written for this test.
    const URDU_SYNTHETIC: &str = "یہ کتاب اردو زبان کے بارے میں ہے۔ اس میں بہت \
سے پرانے شاعروں کی نظمیں شامل ہیں۔ ہم نے اسے لاہور کے ایک کتب خانے سے خریدا \
تھا۔ بچے اسکول میں روزانہ اردو پڑھتے ہیں اور گھر میں بھی اپنی ماں سے کہانیاں \
سنتے ہیں۔ شہر کے پرانے حصے میں ایک بڑی مسجد ہے جہاں لوگ شام کو جمع ہوتے ہیں۔";

    // Modern Persian news-style paragraph, written for this test.
    const PERSIAN_MODERN: &str = "امروز صبح هوا بسیار سرد بود و مردم در خیابان‌ها با عجله \
به سر کار می‌رفتند. دولت اعلام کرده است که مدارس تا پایان هفته تعطیل خواهند بود. \
کارشناسان هواشناسی پیش‌بینی می‌کنند که برف سنگین در مناطق کوهستانی ادامه پیدا \
کند. بسیاری از خانواده‌ها ترجیح دادند در خانه بمانند و از وسایل گرمایشی استفاده \
کنند. شهرداری نیز گروه‌های ویژه‌ای را برای پاک کردن راه‌ها به مناطق مختلف شهر \
فرستاد و از مردم خواست تا جای ممکن از خودروی شخصی استفاده نکنند.";

    // Sa'di, Gulistan, chapter 1, story 1 (public domain); typed from memory,
    // not checked against a printed edition. Few است, used as held-out text.
    const PERSIAN_GULISTAN_STORY: &str = "پادشاهی را شنیدم که به کشتن اسیری اشارت \
کرد. بیچاره در آن حالت نومیدی ملک را دشنام دادن گرفت و سقط گفتن که گفته‌اند هر که \
دست از جان بشوید هر چه در دل دارد بگوید. ملک پرسید چه می‌گوید. یکی از وزرای \
نیک‌محضر گفت ای خداوند همی گوید والکاظمین الغیظ والعافین عن الناس. ملک را رحمت \
آمد و از سر خون او درگذشت. وزیر دیگر که ضد او بود گفت ابنای جنس ما را نشاید در \
حضرت پادشاهان جز به راستی سخن گفتن. این ملک را دشنام داد و ناسزا گفت. ملک روی از \
این سخن درهم آورد و گفت آن دروغ وی پسندیده‌تر آمد مرا زین راست که تو گفتی.";

    // Synthetic Arabic paragraph written for this test, held out.
    const ARABIC_SYNTHETIC_2: &str = "سافر الرحالة ابن بطوطة من مدينة طنجة في \
شبابه، وزار مصر والشام والحجاز والعراق قبل أن يصل إلى الهند والصين. وقد كتب \
عن عادات الناس في كل بلد، ووصف الأسواق والمساجد والقصور التي رآها. ويعد كتابه \
من أهم المصادر عن الحياة في القرن الرابع عشر، لأنه يجمع بين المشاهدة الدقيقة \
والرواية الممتعة. وقد ترجم الكتاب إلى لغات كثيرة.";

    // Synthetic South Azerbaijani paragraph in Arabic script, written for
    // this test. There is no Azerbaijani label; it is measured, not asserted.
    const AZERBAIJANI_SYNTHETIC: &str = "من بو گون مکتبه گئتدیم. اوشاقلار حیاطدا \
اوینایردیلار. معلم بیزه تازا بیر کیتاب گتیردی و دئدی کی بو کیتابی هامیمیز \
اوخومالیییق. آذربایجان دیلی چوخ گؤزل بیر دیلدیر و اونون ادبیاتی زنگیندیر. تبریز \
شهرینده چوخلو کیتابخانا وار و هر گون اورادا اوخوجولار اوتوروب کیتاب اوخویورلار.";

    // Mecelle-i Ahkâm-ı Adliye (1869-1876), articles 2-8 (public domain);
    // typed from memory, not checked against the 1887 print. Arabic legal
    // maxims each followed by Ottoman text.
    const OTTOMAN_MECELLE: &str = "ایکنجی ماده الامور بمقاصدها یعنی بر ایشدن \
مقصد نه ایسه حکم اکا گوره در. اوچنجی ماده العبرة فی العقود للمقاصد والمعانی \
لا للالفاظ والمبانی. اونک ایچون بیع بالوفا عقدی رهن حکمنده در. دردنجی ماده \
الیقین لا یزول بالشك. بشنجی ماده الاصل بقاء ما كان على ما كان. التنجی ماده \
القدیم یترك على قدمه. یدنجی ماده الضرر لا یكون قدیما. سکزنجی ماده الاصل \
براءة الذمة. بناء علیه بر کمسه دیگرینک مالنی تلف ایتسه مقدارنده اختلاف \
اولنسه قول متلفک اولوب مدعی اولان مال صاحبی فضله‌یی اثبات ایدر.";

    // Modern Persian prose dense in agentive nouns and participles that end
    // in ده (نویسنده, نماینده, فرستاده, مانده), written for this test.
    const PERSIAN_AGENTIVE: &str = "نویسنده این کتاب در خانواده‌ای فرهنگی به دنیا آمد. \
نماینده مجلس گفت که آینده کشور به نسل جوان بستگی دارد. خواننده باید بداند که \
نویسنده چه چیزی را در نظر داشته است. پرونده این دانشجو به دادگاه فرستاده شد. او \
سال‌ها در شهر مانده بود و کار ساده‌ای نداشت. گوینده رادیو خبر تازه‌ای را خواند. \
شاهزاده جوان با اراده‌ای قوی به سفر رفت. کتاب‌های این نویسنده بارها چاپ شده و \
خوانندگان بسیاری دارد. نمایندگان دولت در جلسه حاضر بودند و درباره آینده صحبت کردند.";

    // Persian infinitives and agentives on -nd and consonant stems, written
    // for this test.
    const PERSIAN_INFINITIVES: &str = "خواندن کتاب برای کودکان مفید است و ماندن در \
خانه در روزهای سرد بهتر است. افتادن از درخت برای او درسی بود. نمودن راه به \
مسافران کار نیکی است. شرکت کننده‌های مسابقه و فروشنده‌های بازار و سازنده‌های این \
ساختمان همه آمده بودند. دارنده این کارت می‌تواند از کتابخانه استفاده کند و \
گیرنده نامه باید آن را امضا کند. دهنده و گیرنده هر دو راضی بودند.";

    /// OCR-like damage: ZWNJ dropped.
    fn without_zwnj(text: &str) -> String {
        text.replace('\u{200C}', "")
    }

    /// OCR-like damage on Arabic: ta marbuta read as ha.
    fn ta_marbuta_as_ha(text: &str) -> String {
        text.replace('\u{0629}', "\u{0647}")
    }

    /// Urdu typed with Persian letters: yeh barree as yeh, heh goal and heh
    /// doachashmee as heh, noon ghunna as noon.
    fn urdu_as_persian_letters(text: &str) -> String {
        text.replace('\u{06D2}', "\u{06CC}")
            .replace(['\u{06C1}', '\u{06BE}'], "\u{0647}")
            .replace('\u{06BA}', "\u{0646}")
    }

    /// Cue counts and labels of every paragraph fixture. "HO" marks
    /// held-out text the thresholds were not tuned on.
    #[test]
    #[ignore = "measurement printout"]
    fn measure_fixtures() {
        let cases: Vec<(&str, String)> = vec![
            ("kanun", OTTOMAN_KANUN.into()),
            ("gulhane", OTTOMAN_GULHANE.into()),
            ("sened", OTTOMAN_SENED.into()),
            ("mecelle", OTTOMAN_MECELLE.into()),
            ("gulistan", PERSIAN_GULISTAN.into()),
            ("gulistan-nozwnj", without_zwnj(PERSIAN_GULISTAN)),
            ("fa-modern", PERSIAN_MODERN.into()),
            ("fa-modern-nozwnj", without_zwnj(PERSIAN_MODERN)),
            ("HO gulistan-story", PERSIAN_GULISTAN_STORY.into()),
            (
                "HO gulistan-story-nozwnj",
                without_zwnj(PERSIAN_GULISTAN_STORY),
            ),
            ("ar", ARABIC_SYNTHETIC.into()),
            ("HO ar-ta-ha", ta_marbuta_as_ha(ARABIC_SYNTHETIC)),
            ("HO ar2", ARABIC_SYNTHETIC_2.into()),
            ("HO ar2-ta-ha", ta_marbuta_as_ha(ARABIC_SYNTHETIC_2)),
            ("ur", URDU_SYNTHETIC.into()),
            ("HO ur-fa-letters", urdu_as_persian_letters(URDU_SYNTHETIC)),
            ("HO az", AZERBAIJANI_SYNTHETIC.into()),
            ("fa-agentive", PERSIAN_AGENTIVE.into()),
            ("fa-agentive-nozwnj", without_zwnj(PERSIAN_AGENTIVE)),
            ("fa-infinitive", PERSIAN_INFINITIVES.into()),
            ("fa-infinitive-nozwnj", without_zwnj(PERSIAN_INFINITIVES)),
        ];
        for (name, text) in cases {
            let t = super::super::normalize::fold_presentation_forms(&text);
            let ws = words(&t);
            let (mut o, mut f, mut a, mut u) = (0, 0, 0, 0);
            for i in 0..ws.len() {
                let c = cues(&ws, i);
                o += u32::from(c.ottoman);
                f += u32::from(c.persian);
                a += u32::from(c.arabic);
                u += u32::from(c.urdu);
            }
            println!(
                "{name}: n={} ott={o} fa={f} ar={a} ur={u} -> {:?}",
                ws.len(),
                label(&text)
            );
        }
    }

    fn label(text: &str) -> OtaLabel {
        detect_ottoman(text.to_string()).label
    }

    #[test]
    fn ottoman_paragraph_detected() {
        for text in [OTTOMAN_KANUN, OTTOMAN_GULHANE, OTTOMAN_SENED] {
            let d = detect_ottoman(text.to_string());
            assert_eq!(d.label, OtaLabel::Ottoman, "{d:?}");
            assert!(d.words >= 20, "{d:?}");
            assert!(d.ottoman_hits * 100 >= 3 * d.words, "{d:?}");
        }
    }

    #[test]
    fn persian_paragraph_is_persian() {
        assert_eq!(label(PERSIAN_GULISTAN), OtaLabel::Persian);
    }

    #[test]
    fn arabic_paragraph_is_arabic() {
        assert_eq!(label(ARABIC_SYNTHETIC), OtaLabel::Arabic);
    }

    #[test]
    fn urdu_paragraph_is_not_ottoman() {
        assert_eq!(label(URDU_SYNTHETIC), OtaLabel::Urdu);
    }

    #[test]
    fn latin_text_is_not_arabic_script() {
        let d = detect_ottoman(
            "Kanun-ı Esasi'nin birinci maddesi: Devlet-i Osmaniye memalik ve \
             kıtaat-ı hazırayı ve eyalat-ı mümtazeyi muhtevi ve yekvücud olmağla \
             hiçbir zamanda hiçbir sebeple tefrik kabul etmez. سنه ١٢٩٣"
                .to_string(),
        );
        assert_eq!(d.label, OtaLabel::NotArabicScript);
    }

    #[test]
    fn empty_and_digit_only_text_is_not_arabic_script() {
        assert_eq!(label(""), OtaLabel::NotArabicScript);
        assert_eq!(label("١٣٢٦ - 1908"), OtaLabel::NotArabicScript);
    }

    #[test]
    fn short_line_is_undecided() {
        let d = detect_ottoman("بر زمانده‌ حیچ بر سببله‌".to_string());
        assert_eq!(d.words, 5);
        assert_eq!(d.label, OtaLabel::Undecided);
    }

    #[test]
    fn presentation_forms_are_folded_before_counting() {
        // "ایله" as presentation forms (U+FE8D U+FEF3 U+FEE0 U+FEEA) must
        // still be a cue.
        let folded = detect_ottoman(OTTOMAN_KANUN.to_string());
        assert!(OTTOMAN_KANUN.contains(" ایله "));
        let shaped =
            detect_ottoman(OTTOMAN_KANUN.replace(" ایله ", " \u{FE8D}\u{FEF3}\u{FEE0}\u{FEEA} "));
        assert_eq!(shaped, folded);
    }

    #[test]
    fn persian_without_zwnj_is_not_ottoman() {
        assert_eq!(label(&without_zwnj(PERSIAN_GULISTAN)), OtaLabel::Persian);
        assert_eq!(label(PERSIAN_MODERN), OtaLabel::Persian);
        assert_ne!(label(&without_zwnj(PERSIAN_MODERN)), OtaLabel::Ottoman);
    }

    #[test]
    fn held_out_negatives_are_not_ottoman() {
        for (name, text) in [
            ("fa story", PERSIAN_GULISTAN_STORY.to_string()),
            ("fa story, no ZWNJ", without_zwnj(PERSIAN_GULISTAN_STORY)),
            ("ar, ta marbuta as ha", ta_marbuta_as_ha(ARABIC_SYNTHETIC)),
            ("ar 2", ARABIC_SYNTHETIC_2.to_string()),
            (
                "ar 2, ta marbuta as ha",
                ta_marbuta_as_ha(ARABIC_SYNTHETIC_2),
            ),
            (
                "ur in Persian letters",
                urdu_as_persian_letters(URDU_SYNTHETIC),
            ),
        ] {
            assert_ne!(label(&text), OtaLabel::Ottoman, "{name}");
        }
    }

    #[test]
    fn mecelle_style_text_is_never_arabic() {
        // Ottoman legal text with an Arabic maxim in most sentences: the
        // rules may leave it Undecided, but never call it Arabic or Persian.
        let l = label(OTTOMAN_MECELLE);
        assert!(
            matches!(l, OtaLabel::Ottoman | OtaLabel::Undecided),
            "{l:?}"
        );
    }

    #[test]
    fn persian_de_words_are_not_ottoman_cues() {
        for key in [
            "رسیده",
            "کشیده",
            "پرده",
            "عهده",
            "کرده",
            "کردن",
            "رسیدن",
            "المدن",
            "نویسنده",
            "نماینده",
            "آینده",
            "خواننده",
            "گوینده",
            "پرونده",
            "مانده",
            "فرستاده",
            "شاهزاده",
            "استفاده",
            "کننده",
            "استفادهکننده",
            "افتادن",
            "خواندن",
            "نمودن",
            "آلوده",
        ] {
            assert!(!has_case_ending(key), "{key}");
        }
        for key in [
            "تحتنده",
            "حقنده",
            "طرفندن",
            "ایچندن",
            "خطبهلرده",
            "اولردن",
            "میاننده",
        ] {
            assert!(has_case_ending(key), "{key}");
        }
    }

    #[test]
    fn ottoman_case_words_lost_to_persian_endings() {
        // Known recall cost of the Persian ده/دن endings: these Ottoman
        // locatives and ablatives carry no cue. Pages keep their label
        // through the other cues and the verb endings.
        for key in [
            "شهرده",
            "دفترده",
            "نظرده",
            "شهردن",
            "زمانده",
            "عثماندن",
            "اعضادن",
            "دوغرودن",
        ] {
            assert!(!has_case_ending(key), "{key}");
        }
    }

    #[test]
    fn persian_agentive_prose_is_not_ottoman() {
        for (name, text) in [
            ("agentive", PERSIAN_AGENTIVE.to_string()),
            ("agentive, no ZWNJ", without_zwnj(PERSIAN_AGENTIVE)),
            ("infinitive", PERSIAN_INFINITIVES.to_string()),
            ("infinitive, no ZWNJ", without_zwnj(PERSIAN_INFINITIVES)),
        ] {
            let l = label(&text);
            assert_ne!(l, OtaLabel::Ottoman, "{name}");
        }
        assert_eq!(label(PERSIAN_AGENTIVE), OtaLabel::Persian);
        assert_eq!(label(PERSIAN_INFINITIVES), OtaLabel::Persian);
    }

    #[test]
    fn ottoman_verb_endings_are_page_cues() {
        for key in [
            "اولمغله",
            "ایلیوب",
            "ویریلوب",
            "اولنوب",
            "ایدوب",
            "اولندی",
            "ایتدی",
            "اولمش",
            "اولیور",
            "اولور",
            "اولنور",
            "ایسه",
            "اشبو",
            "ایدن",
        ] {
            let ws = words(key);
            assert!(cues(&ws, 0).ottoman, "{key}");
        }
        for key in ["الطیور", "خوب", "جنوب", "آزادی", "کشور"] {
            let ws = words(key);
            assert!(!cues(&ws, 0).ottoman, "{key}");
        }
    }

    #[test]
    fn page_with_ottoman_cues_is_never_foreign() {
        // An Arabic paragraph with Ottoman verbs mixed in: too many Ottoman
        // cues for an Arabic label, too few for Ottoman.
        let text = format!("{ARABIC_SYNTHETIC} اولندی ایتدی");
        assert_eq!(label(&text), OtaLabel::Undecided);
        assert_eq!(label(ARABIC_SYNTHETIC), OtaLabel::Arabic);
    }

    #[test]
    fn urdu_letters_without_urdu_words_are_not_urdu() {
        // Stray heh goal and yeh barree, as a noisy text layer gives them,
        // over Persian-letter words with no Urdu function word.
        let text = "ہ ے ں ہ ے ں ہ ے ں ہ ے ں ہ ے ں ہ ے ں ہ ے ں ہ ے ں \
                    ذکا نفسقة اوقو متصل دوش وره";
        assert_ne!(label(text), OtaLabel::Urdu);
        assert_eq!(label(URDU_SYNTHETIC), OtaLabel::Urdu);
    }

    #[test]
    fn question_particle_mi_is_not_persian() {
        let ws = words("اولور می یاره عرض حالمز");
        assert!(!cues(&ws, 1).persian);
        let ws = words("هر روز می رود");
        assert!(cues(&ws, 2).persian);
        let ws = words("یار اوصانماز می");
        assert!(!cues(&ws, 2).persian);
    }

    // Persian health-news paragraph of 90 words, written for this test. Its
    // only word near an Ottoman cue is مشاهده.
    const PERSIAN_SHORT_NEWS: &str = "در گزارش تازه سازمان بهداشت جهانی آمده که \
بیماری‌های قلبی همچنان مهم‌ترین علت مرگ در جهان است. بر پایه این گزارش، مشاهده شده \
که شیوه زندگی کم‌تحرک و تغذیه نامناسب از عوامل اصلی این بیماری‌ها هستند. پزشکان \
توصیه می‌کنند که هر فرد دست‌کم روزی سی دقیقه ورزش کند. این گزارش همچنین نشان \
می‌دهد که در کشورهای در حال توسعه دسترسی به خدمات درمانی هنوز محدود است و فایده \
برنامه‌های پیشگیری در این مناطق بیشتر خواهد بود. نویسندگان گزارش از دولت‌ها \
خواسته‌اند که بودجه بیشتری برای آموزش همگانی در نظر بگیرند.";

    #[test]
    fn short_page_allows_one_ottoman_cue_for_foreign_label() {
        // The 1-per-100-words allowance is taken over at least 100 words, so
        // a page under 100 words may still carry one stray Ottoman cue.
        for text in [
            PERSIAN_SHORT_NEWS.to_string(),
            without_zwnj(PERSIAN_SHORT_NEWS),
        ] {
            assert_eq!(label(&text), OtaLabel::Persian);
            let one = format!("{text} اولندی");
            let d = detect_ottoman(one);
            assert!(d.words < 100, "{d:?}");
            assert_eq!((d.label, d.ottoman_hits), (OtaLabel::Persian, 1), "{d:?}");
            let two = format!("{text} اولندی ایتدی");
            assert_eq!(label(&two), OtaLabel::Undecided);
        }
    }

    #[test]
    fn page_under_200_words_allows_one_ottoman_cue_for_foreign_label() {
        // The allowance counts full hundreds only, so a page of 100 to 199
        // words carries one stray Ottoman cue at most, the same as a short page.
        let text = format!("{PERSIAN_SHORT_NEWS} {PERSIAN_MODERN}");
        let d = detect_ottoman(text.clone());
        assert!((100..200).contains(&d.words), "{d:?}");
        assert_eq!((d.label, d.ottoman_hits), (OtaLabel::Persian, 0), "{d:?}");
        let one = format!("{text} اولندی");
        assert_eq!(
            (label(&one), detect_ottoman(one).ottoman_hits),
            (OtaLabel::Persian, 1)
        );
        let two = format!("{text} اولندی ایتدی");
        let d = detect_ottoman(two);
        assert_eq!((d.label, d.ottoman_hits), (OtaLabel::Undecided, 2), "{d:?}");
    }

    #[test]
    fn persian_held_out_de_words_are_not_ottoman_cues() {
        for raw in [
            "دانشکده",
            "دهکده",
            "مشاهده",
            "معاهده",
            "قاعده",
            "مساعده",
            "فائده",
            "فایده",
            "انجامشده",
            "انجام‌شده",
            "ذکر‌شده",
            "حیرتزده",
            "شگفت‌زده",
            "برنده",
            "شرمنده",
            "ارزنده",
            "درخشنده",
            "متمدن",
        ] {
            let ws = words(raw);
            assert!(!cues(&ws, 0).ottoman, "{raw}");
        }
    }

    #[test]
    fn ottoman_de_words_near_persian_endings_stay_cues() {
        for raw in [
            "اولمقده",
            "ایتمکده",
            "مدرسه‌ده",
            "مدرسهده",
            "موقعده",
            "پادشاهده",
            "ایشده",
            "باشده",
            "یوزده",
            "دکزده",
            "کونشده",
            "اوزرنده",
            "یرنده",
            "یوزنده",
            "مقامنده",
            "قسمدن",
        ] {
            let ws = words(raw);
            assert!(cues(&ws, 0).ottoman, "{raw}");
        }
    }

    /// The rule layer gives the recorded label on every held-out probe of
    /// the shared language-model acceptance set, so a rule change that
    /// moves one shows up here; rows whose recorded label differs from the
    /// expected one are known rule-layer limits.
    #[test]
    fn acceptance_probes_keep_recorded_rule_labels() {
        let path = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../test/resources/ota/langid_acceptance.tsv"
        );
        let tsv = std::fs::read_to_string(path).expect("shared language-model acceptance set");
        let mut rows = 0;
        for row in tsv
            .lines()
            .filter(|r| !r.trim().is_empty() && !r.starts_with('#'))
        {
            let cols: Vec<&str> = row.split('\t').collect();
            assert_eq!(cols.len(), 4, "{row}");
            let (expected, rule, name, text) = (cols[0], cols[1], cols[2], cols[3]);
            if let Some(kind) = expected.strip_prefix("quote:") {
                assert!(["None", "Arabic", "Persian"].contains(&kind), "{name}");
                let got = classify_sentence(text.to_string());
                assert_eq!(format!("quote:{got:?}"), rule, "{name}");
            } else {
                assert!(
                    ["Ottoman", "Persian", "Arabic", "Urdu"].contains(&expected),
                    "{name}"
                );
                assert_eq!(format!("{:?}", label(text)), rule, "{name}");
            }
            rows += 1;
        }
        assert!(rows >= 10, "{rows}");
    }

    #[test]
    fn detached_plural_is_ottoman_cue() {
        let ws = words("خطبه لرده نامنك");
        assert!(cues(&ws, 1).ottoman);
        let ws = words("ایالات ممتازه نك شرائط امتیازیه لرینه");
        assert!(cues(&ws, 5).ottoman);
    }

    #[test]
    fn turkish_al_words_are_not_arabic_cues() {
        for key in [
            "الدم",
            "الدی",
            "التنجی",
            "الیله",
            "اللی",
            "التون",
            "التونلر",
            "الوب",
            "الیر",
            "الفبا",
        ] {
            let ws = words(key);
            assert!(!cues(&ws, 0).arabic, "{key}");
        }
        for key in ["الخصوص", "الحلافه", "بالجمله", "العالمین"] {
            let ws = words(key);
            assert!(cues(&ws, 0).arabic, "{key}");
        }
    }

    #[test]
    fn joined_persian_verb_is_persian_cue() {
        for key in ["میکند", "میرود", "نمیگوید"] {
            let ws = words(key);
            assert!(cues(&ws, 0).persian, "{key}");
        }
        for key in ["میاننده", "میلاد", "میدان"] {
            let ws = words(key);
            assert!(!cues(&ws, 0).persian, "{key}");
        }
    }

    #[test]
    fn ayah_with_harakat_is_arabic_quote() {
        // Qur'an 1:2-4 with full vowel marks.
        let ayah = "اَلْحَمْدُ لِلّٰهِ رَبِّ الْعَالَمِينَ ﴿٢﴾ اَلرَّحْمٰنِ الرَّحِيمِ ﴿٣﴾ \
                    مَالِكِ يَوْمِ الدِّينِ";
        assert_eq!(classify_sentence(ayah.to_string()), QuoteKind::Arabic);
    }

    #[test]
    fn unvowelled_arabic_sentence_is_arabic_quote() {
        let s = "قال رسول الله صلى الله عليه وسلم إنما الأعمال بالنيات";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::Arabic);
    }

    #[test]
    fn persian_couplet_is_persian_quote() {
        // Hafez, ghazal 3, first couplet (public domain).
        let couplet = "اگر آن ترک شیرازی به دست آرد دل ما را \
                       به خال هندویش بخشم سمرقند و بخارا را";
        assert_eq!(classify_sentence(couplet.to_string()), QuoteKind::Persian);
    }

    #[test]
    fn half_mixed_sentence_is_not_quote() {
        // Abridged from Kanun-ı Esasi art. 4: two Arabic-article words
        // (الحلافه, بالجمله) and two Ottoman-suffix words (اسلامك, عثمانیه‌نك).
        let s = "حسب الحلافه‌ دین اسلامك حامیسی و بالجمله‌ تبعه‌ء عثمانیه‌نك حكمدار";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
    }

    #[test]
    fn ottoman_sentence_with_arabic_phrase_is_not_quote() {
        // Kanun-ı Esasi art. 4 in full: the copula ending outweighs the phrase.
        let s = "ذات حضرت پادشاهی حسب الحلافه‌ دین اسلامك حامیسی و بالجمله‌ \
                 تبعه‌ء عثمانیه‌نك حكمدار و پادشاهیدر.";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
    }

    #[test]
    fn ottoman_sentence_is_not_quote() {
        let s = "بر زمانده‌ حیچ بر سببله‌ تفریق قبول ایتمز.";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
    }

    #[test]
    fn ottoman_sentence_with_arabic_compounds_is_not_quote() {
        // Three Arabic cue words out of seven, below the share of all words
        // that makes a quote, and an Ottoman verb at the end.
        let s = "بالجمله اهالی علی الخصوص بو حکمی قبول ایتدی";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
        let s = "اهالی علی الدوام بالذات و بالفعل بو حکمی قبول ایتمشلر";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
    }

    #[test]
    fn ottoman_sentences_with_persian_compounds_are_not_quotes() {
        for s in [
            "از جمله به هر حال با وجود آن کتاب اوقوندی",
            "با وجود این از آن جمله بر شی یوق",
            "علی الاکثر فی الواقع من حیث المجموع اولمق",
            "دَرْسِ اَوَّل اَلِفْبَا",
            "ای نسیم صبح اولور می یاره عرض حالمز",
        ] {
            assert_eq!(classify_sentence(s.to_string()), QuoteKind::None, "{s}");
        }
    }

    #[test]
    fn vowelled_ottoman_sentence_is_not_quote() {
        for s in [
            "بِر چُوجُوق مَکْتَبَه کِیتْدِی وَ دَرْسِنِی اُوقُودِی",
            "بُو کِتَابِی اُوقُویَانْلَر بَخْتِیَار اُولُورْلَر",
        ] {
            assert_eq!(classify_sentence(s.to_string()), QuoteKind::None, "{s}");
        }
    }

    #[test]
    fn turkish_al_verb_does_not_make_a_quote() {
        assert_eq!(
            classify_sentence("من بو کتابی الدم".to_string()),
            QuoteKind::None
        );
    }

    #[test]
    fn persian_lines_without_zwnj_are_persian_quotes() {
        // Rumi, Masnavi 1:1 (public domain), and a line written for this test.
        for s in [
            "بشنو این نی چون شکایت میکند",
            "از من بگذر که من از خود گذشتم",
        ] {
            assert_eq!(classify_sentence(s.to_string()), QuoteKind::Persian, "{s}");
        }
    }

    #[test]
    fn unvowelled_arabic_formula_is_arabic_quote() {
        let s = "لا حول ولا قوة إلا بالله";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::Arabic);
    }

    #[test]
    fn two_word_sentence_is_never_quote() {
        assert_eq!(classify_sentence("بِسْمِ اللّٰهِ".to_string()), QuoteKind::None);
        assert_eq!(classify_sentence("الحمد لله".to_string()), QuoteKind::None);
        assert_eq!(classify_sentence("دل را".to_string()), QuoteKind::None);
    }

    #[test]
    fn undecided_rule_falls_back_to_model() {
        let m = crate::ota::langid::tests::tiny_model();
        // Fewer than 20 words: the rules leave it undecided.
        let text = "است می‌کند را نیست خواهد بود شده‌اند";
        assert_eq!(label(text), OtaLabel::Undecided);
        assert_eq!(detect_with_model(text, None).label, OtaLabel::Undecided);
        let d = detect_with_model(text, Some(&m));
        assert_eq!(d.label, OtaLabel::Persian, "{d:?}");
        assert_eq!(d.words, detect_ottoman(text.to_string()).words);
        assert_eq!(
            detect_with_model("الذي التي في على كانت", Some(&m)).label,
            OtaLabel::Arabic
        );
        assert_eq!(
            detect_with_model("hello world", Some(&m)).label,
            OtaLabel::NotArabicScript
        );
        // Too few words for the model as well.
        assert_eq!(
            detect_with_model("است را", Some(&m)).label,
            OtaLabel::Undecided
        );
    }

    #[test]
    fn rule_decision_not_overridden_by_model() {
        // A model taught the wrong way round: Ottoman text as Persian and
        // Persian text as Ottoman.
        let mut t = crate::ota::langid::LangIdTrainer::new();
        t.add(OtaLabel::Persian, OTTOMAN_KANUN);
        t.add(OtaLabel::Ottoman, PERSIAN_GULISTAN);
        t.add(OtaLabel::Arabic, URDU_SYNTHETIC);
        t.add(OtaLabel::Urdu, ARABIC_SYNTHETIC);
        let m = t.build(0.5).unwrap();
        assert_eq!(m.classify(OTTOMAN_KANUN).0, OtaLabel::Persian);
        assert_eq!(m.classify(PERSIAN_GULISTAN).0, OtaLabel::Ottoman);
        for (text, rule) in [
            (OTTOMAN_KANUN, OtaLabel::Ottoman),
            (PERSIAN_GULISTAN, OtaLabel::Persian),
            (ARABIC_SYNTHETIC, OtaLabel::Arabic),
            (URDU_SYNTHETIC, OtaLabel::Urdu),
        ] {
            assert_eq!(
                detect_with_model(text, Some(&m)),
                detect_ottoman(text.to_string())
            );
            assert_eq!(detect_with_model(text, Some(&m)).label, rule);
        }
    }

    /// Eight words, Arabic cue words at 2 and 6.
    const AR8: &str = "کتاب مکتب المدينة حسن کتاب مکتب الدولة حسن";

    /// A model trained on `s` as `label` and on short stock text for the
    /// other classes: it reads `s` as `label` with a wide lead.
    fn sure_model(label: OtaLabel, s: &str) -> LangId {
        let mut t = crate::ota::langid::LangIdTrainer::new();
        for (class, stock) in [
            (OtaLabel::Ottoman, "اولدی ایدی ایچون"),
            (OtaLabel::Persian, "است را نیست"),
            (OtaLabel::Arabic, "الذي التي في"),
            (OtaLabel::Urdu, "ہے کے کی"),
        ] {
            let text = if class == label { s } else { stock };
            t.add(class, &format!("{text} ").repeat(20));
        }
        t.build(0.5).unwrap()
    }

    #[test]
    fn undecided_sentence_uses_model() {
        // Two Arabic cue words of eight: below the rule's 60 %, no Ottoman cue.
        assert_eq!(classify_sentence(AR8.to_string()), QuoteKind::None);
        assert_eq!(undecided_sentence_cues(AR8), Some(2));
        let m = sure_model(OtaLabel::Arabic, AR8);
        assert_eq!(
            classify_sentence_with_model(AR8, Some(&m)),
            QuoteKind::Arabic
        );
        assert_eq!(classify_sentence_with_model(AR8, None), QuoteKind::None);
    }

    #[test]
    fn short_sentence_never_becomes_a_model_quote() {
        // Seven words, cue words past the opening, a sure model: Ottoman
        // headings of this length (فصل اول فی بیان الطهارة) stay unquoted.
        let s = "کتاب المدينة حسن کتاب مکتب الدولة حسن";
        assert_eq!(undecided_sentence_cues(s), Some(2));
        let m = sure_model(OtaLabel::Arabic, s);
        let (label, margin) = m.classify(s);
        assert_eq!(label, OtaLabel::Arabic);
        assert!(margin >= MIN_MODEL_QUOTE_MARGIN, "{margin}");
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::None);
    }

    #[test]
    fn opening_formula_alone_never_makes_a_model_quote() {
        // Both Arabic cue words in the first two words (فی الواقع …, علی
        // الخصوص …): no quote at any length or lead.
        let s = "المدينة الدولة کتاب مکتب حسن کتاب مکتب حسن قلم";
        assert_eq!(undecided_sentence_cues(s), Some(2));
        let m = sure_model(OtaLabel::Arabic, s);
        let (label, margin) = m.classify(s);
        assert_eq!(label, OtaLabel::Arabic);
        assert!(margin >= MIN_MODEL_QUOTE_MARGIN, "{margin}");
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::None);
        // The same words with the second cue word past the opening.
        let s = "المدينة کتاب مکتب حسن کتاب الدولة مکتب حسن قلم";
        let m = sure_model(OtaLabel::Arabic, s);
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::Arabic);
    }

    #[test]
    fn one_arabic_cue_word_never_makes_a_model_quote() {
        // One Arabic cue word: however wide the model's lead, and whichever
        // of Arabic or Persian the model says, the sentence stays unquoted.
        let s = "کتاب مکتب حسن فی کتاب مکتب حسن قلم";
        assert_eq!(undecided_sentence_cues(s), Some(1));
        for label in [OtaLabel::Arabic, OtaLabel::Persian] {
            let m = sure_model(label, s);
            let (got, margin) = m.classify(s);
            assert_eq!(got, label);
            assert!(margin >= MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN, "{margin}");
            assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::None);
        }
    }

    #[test]
    fn two_cue_quote_needs_the_quote_margin() {
        assert_eq!(undecided_sentence_cues(AR8), Some(2));
        // Ottoman training text that shares most of the sentence, at a
        // given weight, sets how far the model's Arabic lead falls.
        let model = |ottoman: &str, times: usize| {
            let mut t = crate::ota::langid::LangIdTrainer::new();
            t.add(OtaLabel::Arabic, &format!("{AR8} ").repeat(20));
            t.add(OtaLabel::Ottoman, &format!("{ottoman} ").repeat(times));
            t.add(OtaLabel::Persian, &"است را نیست ".repeat(20));
            t.add(OtaLabel::Urdu, &"ہے کے کی ".repeat(20));
            t.build(0.5).unwrap()
        };
        let sure = model("اولدی ایدی ایچون", 20);
        let (label, margin) = sure.classify(AR8);
        assert_eq!(label, OtaLabel::Arabic);
        assert!(margin >= MIN_MODEL_QUOTE_MARGIN, "{margin}");
        assert_eq!(
            classify_sentence_with_model(AR8, Some(&sure)),
            QuoteKind::Arabic
        );
        let close = model("کتاب مکتب المدينة حسن کتابی مکتب الدولة حسن", 18);
        let (label, margin) = close.classify(AR8);
        assert_eq!(label, OtaLabel::Arabic);
        assert!(
            (MIN_MODEL_MARGIN..MIN_MODEL_QUOTE_MARGIN).contains(&margin),
            "{margin}"
        );
        assert_eq!(
            classify_sentence_with_model(AR8, Some(&close)),
            QuoteKind::None
        );
    }

    #[test]
    fn one_persian_cue_word_needs_the_higher_margin() {
        let s = "کتاب مکتب حسن است کتاب مکتب حسن قلم";
        assert_eq!(undecided_sentence_cues(s), Some(1));
        let model = |ottoman: &str| {
            let mut t = crate::ota::langid::LangIdTrainer::new();
            t.add(OtaLabel::Persian, &format!("{s} ").repeat(20));
            t.add(OtaLabel::Ottoman, &format!("{ottoman} ").repeat(20));
            t.add(OtaLabel::Arabic, &"الذي التي في ".repeat(20));
            t.add(OtaLabel::Urdu, &"ہے کے کی ".repeat(20));
            t.build(0.5).unwrap()
        };
        let sure = model("اولدی ایدی ایچون");
        let (label, margin) = sure.classify(s);
        assert_eq!(label, OtaLabel::Persian);
        assert!(margin >= MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN, "{margin}");
        assert_eq!(
            classify_sentence_with_model(s, Some(&sure)),
            QuoteKind::Persian
        );
        // A model that leads by less than the one-cue margin: no quote.
        let close = model("کتاب مکتب حسن است کتابی مکتبی حسنی قلمی");
        let (label, margin) = close.classify(s);
        assert_eq!(label, OtaLabel::Persian);
        assert!(
            (MIN_MODEL_MARGIN..MIN_ONE_CUE_PERSIAN_QUOTE_MARGIN).contains(&margin),
            "{margin}"
        );
        assert_eq!(
            classify_sentence_with_model(s, Some(&close)),
            QuoteKind::None
        );
    }

    #[test]
    fn ottoman_title_word_keeps_a_long_sentence_unquoted() {
        // The sultan's title as title pages print it: 8+ words, Arabic cue
        // words past the opening, a model that reads it as Arabic.
        for s in [
            "السلطان ابن السلطان السلطان الغازی عبد الحمید خان ثانی",
            "السلطان الغازی عبد الحمید خان ثانی بن السلطان الغازی عبد المجید خان",
            "حضرت شیخ الاسلام و مفتی الانام السید احمد افندی علیه الرحمة",
            "المرحوم و المغفور له الحاج علی پاشا ابن الحاج محمد",
        ] {
            assert_eq!(undecided_sentence_cues(s), None, "{s}");
            let m = sure_model(OtaLabel::Arabic, s);
            assert_eq!(m.classify(s).0, OtaLabel::Arabic, "{s}");
            assert_eq!(
                classify_sentence_with_model(s, Some(&m)),
                QuoteKind::None,
                "{s}"
            );
        }
    }

    #[test]
    fn non_arabic_spelling_rules_out_a_model_arabic_quote() {
        let s = "کتاب المدينة حسن کتاب الدولة مکتب حسن قلم";
        let m = sure_model(OtaLabel::Arabic, s);
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::Arabic);
        for s in [
            "کتاب المدينة حسن کتابهٔ الدولة مکتب حسن قلم",
            "کتاب المدينة حسن کتابۀ الدولة مکتب حسن قلم",
            "کتاب المدينة حسن پکتاب الدولة مکتب حسن قلم",
            "کتاب المدينة حسن عثمانیه الدولة مکتب حسن قلم",
        ] {
            let m = sure_model(OtaLabel::Arabic, s);
            assert_eq!(m.classify(s).0, OtaLabel::Arabic, "{s}");
            assert_eq!(
                classify_sentence_with_model(s, Some(&m)),
                QuoteKind::None,
                "{s}"
            );
        }
        // Persian writes the same letters: a Persian quote stands.
        let s = "کتاب المدينة حسن کتابهٔ الدولة مکتب حسن قلم";
        let m = sure_model(OtaLabel::Persian, s);
        assert_eq!(
            classify_sentence_with_model(s, Some(&m)),
            QuoteKind::Persian
        );
    }

    #[test]
    fn demonstrative_after_ottoman_persian_compound_is_no_cue() {
        // با وجود این …: the whole opening is an Ottoman set phrase.
        let s = "با وجود این حال پریشان و مشکلات کثیره";
        assert_eq!(undecided_sentence_cues(s), None);
        let m = sure_model(OtaLabel::Persian, s);
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::None);
        assert_eq!(undecided_sentence_cues("از جمله آن مکاتب عالیه"), None);
        // Without the compound, این stays a Persian cue word.
        assert_eq!(
            undecided_sentence_cues("حال این پریشان و مشکلات کثیره"),
            Some(1)
        );
    }

    #[test]
    fn decided_sentence_not_overridden_by_model() {
        let m = crate::ota::langid::tests::tiny_model();
        // An Ottoman verb at the end decides None, whatever the model says.
        let s = "في المدينة كانت الدولة على اولدی";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::None);
        // An Ottoman cue word keeps a sentence Ottoman.
        let s = "المدينة الدولة کتاب ایچون یازیلان";
        assert_eq!(classify_sentence(s.to_string()), QuoteKind::None);
        assert_eq!(m.classify(s).0, OtaLabel::Arabic);
        assert_eq!(classify_sentence_with_model(s, Some(&m)), QuoteKind::None);
        // A rule quote stays a quote.
        let s = "قال رسول الله صلى الله عليه وسلم إنما الأعمال بالنيات";
        let mut t = crate::ota::langid::LangIdTrainer::new();
        t.add(OtaLabel::Ottoman, s);
        t.add(OtaLabel::Persian, "است را");
        t.add(OtaLabel::Arabic, "اولدی");
        t.add(OtaLabel::Urdu, "ہے");
        let wrong = t.build(0.5).unwrap();
        assert_eq!(
            classify_sentence_with_model(s, Some(&wrong)),
            QuoteKind::Arabic
        );
    }

    #[test]
    fn ottoman_label_from_case_endings_only_is_checked_by_model() {
        // Every Ottoman cue of this ZWNJ-less Persian paragraph is a ـده
        // word, so the rules call it Ottoman.
        let text = "شاعر جوان در شب تابنده زیر ستاره پاینده نشست و از میکده قدیمی و \
                    بتکده ویران شهر یاد کرد. مردم غمزده دهکده با چهره های افسرده به \
                    خانه بازگشتند. هر بیننده ای که از آنجا گذشت سکوت را دید و رفت.";
        assert_eq!(rule_detect(text).0.label, OtaLabel::Ottoman);
        assert!(rule_detect(text).1);
        let mut t = crate::ota::langid::LangIdTrainer::new();
        t.add(OtaLabel::Ottoman, OTTOMAN_KANUN);
        t.add(
            OtaLabel::Persian,
            &format!("{PERSIAN_GULISTAN} {PERSIAN_MODERN} {text}"),
        );
        t.add(OtaLabel::Arabic, ARABIC_SYNTHETIC);
        t.add(OtaLabel::Urdu, URDU_SYNTHETIC);
        let m = t.build(0.5).unwrap();
        assert_eq!(detect_with_model(text, Some(&m)).label, OtaLabel::Persian);
        assert_eq!(detect_with_model(text, None).label, OtaLabel::Ottoman);
        // A model that also reads it as Ottoman keeps the rule label.
        let mut t = crate::ota::langid::LangIdTrainer::new();
        t.add(OtaLabel::Ottoman, &format!("{OTTOMAN_KANUN} {text}"));
        t.add(OtaLabel::Persian, PERSIAN_GULISTAN);
        t.add(OtaLabel::Arabic, ARABIC_SYNTHETIC);
        t.add(OtaLabel::Urdu, URDU_SYNTHETIC);
        let m = t.build(0.5).unwrap();
        assert_eq!(detect_with_model(text, Some(&m)).label, OtaLabel::Ottoman);
        // Strong Ottoman cues are not open to the model.
        for strong in [OTTOMAN_KANUN, OTTOMAN_GULHANE, OTTOMAN_SENED] {
            assert!(!rule_detect(strong).1);
        }
    }
}
