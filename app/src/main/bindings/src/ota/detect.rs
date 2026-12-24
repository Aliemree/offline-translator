//! Rule-based language detection for Arabic-script text (Ottoman Turkish,
//! Persian, Arabic, Urdu) and quotation classes for single sentences.
//!
//! The rules need no pack. They count cue words; a text that the rules
//! cannot decide is reported as `Undecided`, never guessed.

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
/// Share of Arabic-block letters (percent) that makes a text Arabic-script.
const MIN_ARABIC_LETTER_PERCENT: usize = 60;
/// Share of vowel-marked letters (percent) that makes a sentence Arabic.
const MIN_HARAKAT_PERCENT: usize = 30;
/// Share of cue-carrying words (percent) that makes a sentence a quote.
const MIN_QUOTE_CUE_PERCENT: usize = 60;
/// Fewest words in a quote.
const MIN_QUOTE_WORDS: usize = 3;
/// Fewest cue-carrying words in a quote without vowel marks.
const MIN_QUOTE_CUE_WORDS: usize = 2;

const ZWNJ: char = '\u{200C}';

/// Ottoman cue words (key form), spec 8.1.
const OTTOMAN_WORDS: &[&str] = &[
    "ایله",
    "ایچون",
    "ایدی",
    "ایدر",
    "اولوب",
    "اولان",
    "دیو",
    "بر",
    "بو",
    "شو",
    "ده",
    "دن",
];
/// Ottoman cue endings (key form), spec 8.1: plural, locative, ablative and
/// infinitive suffixes. A word must keep at least two letters before them.
const OTTOMAN_ENDINGS: &[&str] = &["لری", "لرک", "لر", "ده", "دن", "مق", "مک"];
/// Persian suffixes written after ZWNJ (key form).
const PERSIAN_ZWNJ_SUFFIXES: &[&str] = &[
    "ها", "های", "هایی", "هایش", "تر", "ترین", "ام", "ایم", "اید", "اند", "ای", "است",
];
/// Persian prefixes written before ZWNJ (key form).
const PERSIAN_ZWNJ_PREFIXES: &[&str] = &["می", "نمی", "همی"];
/// Urdu cue words.
const URDU_WORDS: &[&str] = &["کے", "کی", "ہے"];

/// Extra cues used only for single sentences, where the spec 8.1 cues are
/// too sparse: Arabic and Persian function words that Ottoman prose writes
/// only inside quotations, and Ottoman case and copula endings that protect
/// an Ottoman sentence holding an Arabic phrase.
const ARABIC_SENTENCE_WORDS: &[&str] = &[
    "فی", "من", "علی", "الی", "إلی", "عن", "إن", "إنما", "أن", "لا", "لم", "لن", "قد", "ثم", "قال",
    "کان", "هو", "هی", "علیه", "الله",
];
const PERSIAN_SENTENCE_WORDS: &[&str] = &[
    "از", "به", "این", "آن", "با", "ز", "چو", "هست", "نیست", "بود", "شد",
];
const OTTOMAN_SENTENCE_ENDINGS: &[&str] = &["نک", "ڭ", "در", "مش", "یور"];

#[derive(Debug, Default, Clone, Copy)]
struct Cues {
    ottoman: bool,
    persian: bool,
    arabic: bool,
    urdu: bool,
}

/// One word as typed (ZWNJ kept) and as its key form.
struct Word {
    raw: String,
    key: String,
}

/// Language detection of a page or book sample, spec 8.1.
///
/// Level 1: unless at least 60 % of the letters are in an Arabic block the
/// text is `NotArabicScript`. Level 2 counts words carrying a cue of each
/// language (one count per word and language). Fewer than 20 words is
/// `Undecided`. Urdu wins when its count is the highest; Ottoman needs at
/// least 3 cue words per 100 words and more cue words than Persian and
/// Arabic together; otherwise the higher of Persian and Arabic wins when it
/// beats every other count and reaches the same rate; anything else is
/// `Undecided`.
#[uniffi::export]
pub fn detect_ottoman(text: String) -> OtaDetection {
    let text = super::normalize::fold_presentation_forms(&text);
    let words = words(&text);
    let n = words.len() as u32;
    if !is_arabic_script(&text) {
        return OtaDetection {
            label: OtaLabel::NotArabicScript,
            ottoman_hits: 0,
            words: n,
        };
    }
    let (mut ott, mut fa, mut ar, mut ur) = (0u32, 0u32, 0u32, 0u32);
    for w in &words {
        let c = cues(w);
        ott += u32::from(c.ottoman);
        fa += u32::from(c.persian);
        ar += u32::from(c.arabic);
        ur += u32::from(c.urdu);
    }
    let enough = |hits: u32| hits * 100 >= MIN_CUES_PER_100 * n;
    let label = if n < MIN_WORDS {
        OtaLabel::Undecided
    } else if ur > ott && ur > fa && ur > ar && enough(ur) {
        OtaLabel::Urdu
    } else if enough(ott) && ott > fa + ar {
        OtaLabel::Ottoman
    } else if fa > ott && fa > ar && fa > ur && enough(fa) {
        OtaLabel::Persian
    } else if ar > ott && ar > fa && ar > ur && enough(ar) {
        OtaLabel::Arabic
    } else {
        OtaLabel::Undecided
    };
    OtaDetection {
        label,
        ottoman_hits: ott,
        words: n,
    }
}

/// Quotation class of one sentence inside an Ottoman book, spec 19.10.
///
/// Sentences of fewer than 3 words are never quotes. A sentence where at
/// least 30 % of the Arabic letters carry a vowel mark is an Arabic quote.
/// Otherwise each word is marked Ottoman, Arabic or Persian by its cues
/// (spec 8.1 cues plus the sentence-only lists above; a word with cues of
/// several languages counts for each); the sentence is a quote of a
/// language when at least 2 words carry a cue and at least 60 % of the
/// cue-carrying words carry that language's cue. Everything else is
/// `None`, so the sentence is transliterated and never lost.
#[uniffi::export]
pub fn classify_sentence(text: String) -> QuoteKind {
    let text = super::normalize::fold_presentation_forms(&text);
    let words = words(&text);
    if words.len() < MIN_QUOTE_WORDS || !is_arabic_script(&text) {
        return QuoteKind::None;
    }
    let (letters, marked) = vowelled_letters(&text);
    if letters > 0 && marked * 100 >= MIN_HARAKAT_PERCENT * letters {
        return QuoteKind::Arabic;
    }
    let (mut cued, mut fa, mut ar) = (0usize, 0usize, 0usize);
    for w in &words {
        let c = sentence_cues(w);
        if c.ottoman || c.persian || c.arabic {
            cued += 1;
        }
        fa += usize::from(c.persian);
        ar += usize::from(c.arabic);
    }
    if cued < MIN_QUOTE_CUE_WORDS {
        return QuoteKind::None;
    }
    if ar * 100 >= MIN_QUOTE_CUE_PERCENT * cued && ar > fa {
        QuoteKind::Arabic
    } else if fa * 100 >= MIN_QUOTE_CUE_PERCENT * cued && fa > ar {
        QuoteKind::Persian
    } else {
        QuoteKind::None
    }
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

/// Level 1 of spec 8.1: at least 60 % of the letters lie in an Arabic block.
/// Text without letters is not Arabic-script.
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

/// `key` ends with `suffix` and keeps at least two letters before it.
fn ends_with_suffix(key: &str, suffix: &str) -> bool {
    key.ends_with(suffix) && key.chars().count() >= suffix.chars().count() + 2
}

fn starts_with_article(key: &str) -> bool {
    let len = key.chars().count();
    (key.starts_with("ال") && len >= 4)
        || (["وال", "بال", "فال", "کال", "لل"]
            .iter()
            .any(|p| key.starts_with(p))
            && len >= 5)
}

/// Spec 8.1 cues of one word.
fn cues(w: &Word) -> Cues {
    let key = w.key.as_str();
    let ottoman = OTTOMAN_WORDS.contains(&key)
        || key.contains('\u{06AD}')
        || OTTOMAN_ENDINGS.iter().any(|s| ends_with_suffix(key, s));

    let parts: Vec<String> = w.raw.split(ZWNJ).map(super::normalize::key_form).collect();
    let zwnj_prefix = parts.len() > 1 && PERSIAN_ZWNJ_PREFIXES.contains(&parts[0].as_str());
    let zwnj_suffix = parts.len() > 1
        && parts[1..]
            .iter()
            .any(|p| PERSIAN_ZWNJ_SUFFIXES.contains(&p.as_str()));
    let persian = key == "را" || key == "است" || zwnj_prefix || zwnj_suffix;

    let arabic =
        starts_with_article(key) || key == "الذی" || key == "التی" || key.ends_with('\u{0629}');

    let urdu = w
        .raw
        .chars()
        .any(|c| matches!(c, '\u{06D2}' | '\u{06D3}' | '\u{06BA}' | '\u{06C1}'))
        || URDU_WORDS.contains(&w.raw.as_str())
        || URDU_WORDS.contains(&key);

    Cues {
        ottoman,
        persian,
        arabic,
        urdu,
    }
}

/// Cues of one word inside a single sentence: spec 8.1 cues plus the
/// sentence-only lists.
fn sentence_cues(w: &Word) -> Cues {
    let mut c = cues(w);
    let key = w.key.as_str();
    c.arabic |= ARABIC_SENTENCE_WORDS.contains(&key);
    c.persian |= PERSIAN_SENTENCE_WORDS.contains(&key);
    c.ottoman |= OTTOMAN_SENTENCE_ENDINGS
        .iter()
        .any(|s| ends_with_suffix(key, s));
    c
}

#[cfg(test)]
mod tests {
    use super::*;

    // Kanun-ı Esasi (1876), articles 1-7, from tools/eval/ota/texts_pd_ota.txt
    // (public-domain text; Wikisource transcription, no human check).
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

    // Gülhane Hatt-ı Şerifi (1839), opening, same file and labels.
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

    // Sened-i İttifak (1808), from "سبب تحریر", same file and labels.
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
        // "بر" as isolated presentation forms (U+FE8F U+FEAE) must still be a cue.
        let folded = detect_ottoman(OTTOMAN_KANUN.to_string());
        let shaped = detect_ottoman(OTTOMAN_KANUN.replace(" بر ", " \u{FE8F}\u{FEAE} "));
        assert_eq!(shaped, folded);
    }

    #[test]
    fn every_s1_group_is_ottoman() {
        let text = include_str!("../../../../../../tools/eval/ota/texts_pd_ota.txt");
        let mut groups: Vec<(String, String)> = Vec::new();
        for line in text.lines() {
            if let Some(head) = line.strip_prefix("## ") {
                let id = head.split('|').next().unwrap_or("").trim().to_string();
                groups.push((id, String::new()));
            } else if !line.starts_with('#')
                && let Some((_, body)) = groups.last_mut()
            {
                body.push_str(line);
                body.push('\n');
            }
        }
        assert!(groups.len() >= 4, "{}", groups.len());
        for (id, body) in groups {
            let d = detect_ottoman(body);
            assert_eq!(d.label, OtaLabel::Ottoman, "{id}: {d:?}");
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
    fn two_word_sentence_is_never_quote() {
        assert_eq!(classify_sentence("بِسْمِ اللّٰهِ".to_string()), QuoteKind::None);
        assert_eq!(classify_sentence("الحمد لله".to_string()), QuoteKind::None);
        assert_eq!(classify_sentence("دل را".to_string()), QuoteKind::None);
    }
}
