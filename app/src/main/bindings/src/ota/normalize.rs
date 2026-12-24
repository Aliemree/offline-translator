//! Normalization of Arabic-script Ottoman text for lookup keys and
//! measurement. None of these functions change the text shown to the reader;
//! they build comparison keys only.

/// Lookup key of one word: a letter followed by a combining madda or hamza
/// (U+0653–U+0655) becomes its precomposed letter (`ا`+`ٔ` → `أ`,
/// `ه`+`ٔ` → `ۀ`, `ی`+`ٔ` → `ئ`, …), so decomposed and precomposed spellings
/// share a key. Every character this function removes is transparent to that
/// composition by design: a mark after harakat, tatweel, ZWNJ or ZWJ still
/// joins the letter before them (`ه`+ZWNJ+`ٔ` and `ه`+`ـ`+`ٔ` → `ۀ`), because
/// those characters only shape or annotate the letter and never spell one.
/// The kef and ye variants are unified (`ك`/`ک` → `ک`, `ي`/`ى`/`ی` → `ی`);
/// harakat (U+064B–U+065F, U+0670), tatweel (U+0640) and the zero-width
/// joiners (U+200C, U+200D) are removed; and extended Arabic-Indic digits
/// (U+06F0–U+06F9) become Arabic-Indic digits (U+0660–U+0669).
/// Precomposed hamza letters (`ئ`, `ؤ`, `أ`, `إ`, `آ`, `ۀ`) are kept,
/// because the hamza there spells a letter.
pub fn key_form(word: &str) -> String {
    let mut out: Vec<char> = Vec::with_capacity(word.len());
    for c in word.chars() {
        match c {
            '\u{0653}'..='\u{0655}' => {
                if let Some(last) = out.last_mut()
                    && let Some(composed) = compose_hamza(*last, c)
                {
                    *last = composed;
                }
            }
            '\u{064B}'..='\u{065F}' | '\u{0670}' | '\u{0640}' | '\u{200C}' | '\u{200D}' => {}
            '\u{0643}' => out.push('\u{06A9}'),
            '\u{064A}' | '\u{0649}' => out.push('\u{06CC}'),
            '\u{06F0}'..='\u{06F9}' => {
                out.extend(char::from_u32(c as u32 - 0x06F0 + 0x0660));
            }
            _ => out.push(c),
        }
    }
    out.into_iter().collect()
}

/// Precomposed letter for `base` followed by the combining `mark`
/// (U+0653 madda, U+0654 hamza above, U+0655 hamza below), as in Unicode
/// canonical composition; `ه` and the ye variants also take hamza above,
/// which is how the izafet hamza and `ئ` are often typed. `base` is already
/// in key form (ye is `ی`).
fn compose_hamza(base: char, mark: char) -> Option<char> {
    match (base, mark) {
        ('\u{0627}', '\u{0653}') => Some('\u{0622}'),
        ('\u{0627}', '\u{0654}') => Some('\u{0623}'),
        ('\u{0627}', '\u{0655}') => Some('\u{0625}'),
        ('\u{0648}', '\u{0654}') => Some('\u{0624}'),
        ('\u{06CC}', '\u{0654}') => Some('\u{0626}'),
        ('\u{0647}' | '\u{06D5}', '\u{0654}') => Some('\u{06C0}'),
        ('\u{06C1}', '\u{0654}') => Some('\u{06C2}'),
        ('\u{06D2}', '\u{0654}') => Some('\u{06D3}'),
        _ => None,
    }
}

/// Replaces Arabic presentation forms (U+FB50–U+FDFF, U+FE70–U+FEFF) with
/// the letters they stand for, so text extracted from a PDF that stores
/// shaped glyphs compares equal to logical text. Ligatures expand to all of
/// their letters (lam-alef → `لا`); a ligature of several words (U+FDFA)
/// keeps the spaces between them. Code points without a positional
/// decomposition (U+FEFF, U+FD3E, U+FDFD, unassigned) are kept. Every
/// replacement lies outside both blocks, so folding twice equals folding
/// once.
pub fn fold_presentation_forms(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match PRESENTATION_FORMS.binary_search_by_key(&c, |&(form, _)| form) {
            Ok(i) => out.push_str(PRESENTATION_FORMS[i].1),
            Err(_) => out.push(c),
        }
    }
    out
}

/// Measurement form of a text: every whitespace-separated word through
/// `key_form` with ASCII digits read as Arabic-Indic digits and ASCII `,`
/// `;` `?` read as Arabic `،` `؛` `؟` (ground truth is often typed with the
/// ASCII forms while the page prints the Arabic ones), words that become
/// empty dropped, joined by single spaces. Applied to ground truth and
/// recognizer output alike.
pub fn eval_normalize(text: &str) -> String {
    text.split_whitespace()
        .map(|word| key_form(word).chars().map(arabic_form).collect::<String>())
        .filter(|word| !word.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

fn arabic_form(c: char) -> char {
    const DIGITS: [char; 10] = ['٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩'];
    match c {
        '0'..='9' => DIGITS[c as usize - '0' as usize],
        ',' => '،',
        ';' => '؛',
        '?' => '؟',
        _ => c,
    }
}

/// Drops the circumflex from `â`, `î`, `û` (and `Â`, `Î`, `Û`), which
/// transliterations mark inconsistently; every other letter is unchanged.
pub fn fold_latin_circumflex(text: &str) -> String {
    text.chars()
        .map(|c| match c {
            'â' => 'a',
            'î' => 'i',
            'û' => 'u',
            'Â' => 'A',
            'Î' => 'I',
            'Û' => 'U',
            _ => c,
        })
        .collect()
}

/// Presentation form → letters, sorted by code point for binary search.
/// Built from the `<isolated>`, `<initial>`, `<medial>` and `<final>`
/// decompositions in UnicodeData with leading and trailing U+0020 removed.
// Generated by tools/eval/ota/gen_presentation_forms.py from the Unicode Character Database; 731 entries.
#[rustfmt::skip]
const PRESENTATION_FORMS: &[(char, &str)] = &[
    ('\u{FB50}', "\u{0671}"),
    ('\u{FB51}', "\u{0671}"),
    ('\u{FB52}', "\u{067B}"),
    ('\u{FB53}', "\u{067B}"),
    ('\u{FB54}', "\u{067B}"),
    ('\u{FB55}', "\u{067B}"),
    ('\u{FB56}', "\u{067E}"),
    ('\u{FB57}', "\u{067E}"),
    ('\u{FB58}', "\u{067E}"),
    ('\u{FB59}', "\u{067E}"),
    ('\u{FB5A}', "\u{0680}"),
    ('\u{FB5B}', "\u{0680}"),
    ('\u{FB5C}', "\u{0680}"),
    ('\u{FB5D}', "\u{0680}"),
    ('\u{FB5E}', "\u{067A}"),
    ('\u{FB5F}', "\u{067A}"),
    ('\u{FB60}', "\u{067A}"),
    ('\u{FB61}', "\u{067A}"),
    ('\u{FB62}', "\u{067F}"),
    ('\u{FB63}', "\u{067F}"),
    ('\u{FB64}', "\u{067F}"),
    ('\u{FB65}', "\u{067F}"),
    ('\u{FB66}', "\u{0679}"),
    ('\u{FB67}', "\u{0679}"),
    ('\u{FB68}', "\u{0679}"),
    ('\u{FB69}', "\u{0679}"),
    ('\u{FB6A}', "\u{06A4}"),
    ('\u{FB6B}', "\u{06A4}"),
    ('\u{FB6C}', "\u{06A4}"),
    ('\u{FB6D}', "\u{06A4}"),
    ('\u{FB6E}', "\u{06A6}"),
    ('\u{FB6F}', "\u{06A6}"),
    ('\u{FB70}', "\u{06A6}"),
    ('\u{FB71}', "\u{06A6}"),
    ('\u{FB72}', "\u{0684}"),
    ('\u{FB73}', "\u{0684}"),
    ('\u{FB74}', "\u{0684}"),
    ('\u{FB75}', "\u{0684}"),
    ('\u{FB76}', "\u{0683}"),
    ('\u{FB77}', "\u{0683}"),
    ('\u{FB78}', "\u{0683}"),
    ('\u{FB79}', "\u{0683}"),
    ('\u{FB7A}', "\u{0686}"),
    ('\u{FB7B}', "\u{0686}"),
    ('\u{FB7C}', "\u{0686}"),
    ('\u{FB7D}', "\u{0686}"),
    ('\u{FB7E}', "\u{0687}"),
    ('\u{FB7F}', "\u{0687}"),
    ('\u{FB80}', "\u{0687}"),
    ('\u{FB81}', "\u{0687}"),
    ('\u{FB82}', "\u{068D}"),
    ('\u{FB83}', "\u{068D}"),
    ('\u{FB84}', "\u{068C}"),
    ('\u{FB85}', "\u{068C}"),
    ('\u{FB86}', "\u{068E}"),
    ('\u{FB87}', "\u{068E}"),
    ('\u{FB88}', "\u{0688}"),
    ('\u{FB89}', "\u{0688}"),
    ('\u{FB8A}', "\u{0698}"),
    ('\u{FB8B}', "\u{0698}"),
    ('\u{FB8C}', "\u{0691}"),
    ('\u{FB8D}', "\u{0691}"),
    ('\u{FB8E}', "\u{06A9}"),
    ('\u{FB8F}', "\u{06A9}"),
    ('\u{FB90}', "\u{06A9}"),
    ('\u{FB91}', "\u{06A9}"),
    ('\u{FB92}', "\u{06AF}"),
    ('\u{FB93}', "\u{06AF}"),
    ('\u{FB94}', "\u{06AF}"),
    ('\u{FB95}', "\u{06AF}"),
    ('\u{FB96}', "\u{06B3}"),
    ('\u{FB97}', "\u{06B3}"),
    ('\u{FB98}', "\u{06B3}"),
    ('\u{FB99}', "\u{06B3}"),
    ('\u{FB9A}', "\u{06B1}"),
    ('\u{FB9B}', "\u{06B1}"),
    ('\u{FB9C}', "\u{06B1}"),
    ('\u{FB9D}', "\u{06B1}"),
    ('\u{FB9E}', "\u{06BA}"),
    ('\u{FB9F}', "\u{06BA}"),
    ('\u{FBA0}', "\u{06BB}"),
    ('\u{FBA1}', "\u{06BB}"),
    ('\u{FBA2}', "\u{06BB}"),
    ('\u{FBA3}', "\u{06BB}"),
    ('\u{FBA4}', "\u{06C0}"),
    ('\u{FBA5}', "\u{06C0}"),
    ('\u{FBA6}', "\u{06C1}"),
    ('\u{FBA7}', "\u{06C1}"),
    ('\u{FBA8}', "\u{06C1}"),
    ('\u{FBA9}', "\u{06C1}"),
    ('\u{FBAA}', "\u{06BE}"),
    ('\u{FBAB}', "\u{06BE}"),
    ('\u{FBAC}', "\u{06BE}"),
    ('\u{FBAD}', "\u{06BE}"),
    ('\u{FBAE}', "\u{06D2}"),
    ('\u{FBAF}', "\u{06D2}"),
    ('\u{FBB0}', "\u{06D3}"),
    ('\u{FBB1}', "\u{06D3}"),
    ('\u{FBD3}', "\u{06AD}"),
    ('\u{FBD4}', "\u{06AD}"),
    ('\u{FBD5}', "\u{06AD}"),
    ('\u{FBD6}', "\u{06AD}"),
    ('\u{FBD7}', "\u{06C7}"),
    ('\u{FBD8}', "\u{06C7}"),
    ('\u{FBD9}', "\u{06C6}"),
    ('\u{FBDA}', "\u{06C6}"),
    ('\u{FBDB}', "\u{06C8}"),
    ('\u{FBDC}', "\u{06C8}"),
    ('\u{FBDD}', "\u{0677}"),
    ('\u{FBDE}', "\u{06CB}"),
    ('\u{FBDF}', "\u{06CB}"),
    ('\u{FBE0}', "\u{06C5}"),
    ('\u{FBE1}', "\u{06C5}"),
    ('\u{FBE2}', "\u{06C9}"),
    ('\u{FBE3}', "\u{06C9}"),
    ('\u{FBE4}', "\u{06D0}"),
    ('\u{FBE5}', "\u{06D0}"),
    ('\u{FBE6}', "\u{06D0}"),
    ('\u{FBE7}', "\u{06D0}"),
    ('\u{FBE8}', "\u{0649}"),
    ('\u{FBE9}', "\u{0649}"),
    ('\u{FBEA}', "\u{0626}\u{0627}"),
    ('\u{FBEB}', "\u{0626}\u{0627}"),
    ('\u{FBEC}', "\u{0626}\u{06D5}"),
    ('\u{FBED}', "\u{0626}\u{06D5}"),
    ('\u{FBEE}', "\u{0626}\u{0648}"),
    ('\u{FBEF}', "\u{0626}\u{0648}"),
    ('\u{FBF0}', "\u{0626}\u{06C7}"),
    ('\u{FBF1}', "\u{0626}\u{06C7}"),
    ('\u{FBF2}', "\u{0626}\u{06C6}"),
    ('\u{FBF3}', "\u{0626}\u{06C6}"),
    ('\u{FBF4}', "\u{0626}\u{06C8}"),
    ('\u{FBF5}', "\u{0626}\u{06C8}"),
    ('\u{FBF6}', "\u{0626}\u{06D0}"),
    ('\u{FBF7}', "\u{0626}\u{06D0}"),
    ('\u{FBF8}', "\u{0626}\u{06D0}"),
    ('\u{FBF9}', "\u{0626}\u{0649}"),
    ('\u{FBFA}', "\u{0626}\u{0649}"),
    ('\u{FBFB}', "\u{0626}\u{0649}"),
    ('\u{FBFC}', "\u{06CC}"),
    ('\u{FBFD}', "\u{06CC}"),
    ('\u{FBFE}', "\u{06CC}"),
    ('\u{FBFF}', "\u{06CC}"),
    ('\u{FC00}', "\u{0626}\u{062C}"),
    ('\u{FC01}', "\u{0626}\u{062D}"),
    ('\u{FC02}', "\u{0626}\u{0645}"),
    ('\u{FC03}', "\u{0626}\u{0649}"),
    ('\u{FC04}', "\u{0626}\u{064A}"),
    ('\u{FC05}', "\u{0628}\u{062C}"),
    ('\u{FC06}', "\u{0628}\u{062D}"),
    ('\u{FC07}', "\u{0628}\u{062E}"),
    ('\u{FC08}', "\u{0628}\u{0645}"),
    ('\u{FC09}', "\u{0628}\u{0649}"),
    ('\u{FC0A}', "\u{0628}\u{064A}"),
    ('\u{FC0B}', "\u{062A}\u{062C}"),
    ('\u{FC0C}', "\u{062A}\u{062D}"),
    ('\u{FC0D}', "\u{062A}\u{062E}"),
    ('\u{FC0E}', "\u{062A}\u{0645}"),
    ('\u{FC0F}', "\u{062A}\u{0649}"),
    ('\u{FC10}', "\u{062A}\u{064A}"),
    ('\u{FC11}', "\u{062B}\u{062C}"),
    ('\u{FC12}', "\u{062B}\u{0645}"),
    ('\u{FC13}', "\u{062B}\u{0649}"),
    ('\u{FC14}', "\u{062B}\u{064A}"),
    ('\u{FC15}', "\u{062C}\u{062D}"),
    ('\u{FC16}', "\u{062C}\u{0645}"),
    ('\u{FC17}', "\u{062D}\u{062C}"),
    ('\u{FC18}', "\u{062D}\u{0645}"),
    ('\u{FC19}', "\u{062E}\u{062C}"),
    ('\u{FC1A}', "\u{062E}\u{062D}"),
    ('\u{FC1B}', "\u{062E}\u{0645}"),
    ('\u{FC1C}', "\u{0633}\u{062C}"),
    ('\u{FC1D}', "\u{0633}\u{062D}"),
    ('\u{FC1E}', "\u{0633}\u{062E}"),
    ('\u{FC1F}', "\u{0633}\u{0645}"),
    ('\u{FC20}', "\u{0635}\u{062D}"),
    ('\u{FC21}', "\u{0635}\u{0645}"),
    ('\u{FC22}', "\u{0636}\u{062C}"),
    ('\u{FC23}', "\u{0636}\u{062D}"),
    ('\u{FC24}', "\u{0636}\u{062E}"),
    ('\u{FC25}', "\u{0636}\u{0645}"),
    ('\u{FC26}', "\u{0637}\u{062D}"),
    ('\u{FC27}', "\u{0637}\u{0645}"),
    ('\u{FC28}', "\u{0638}\u{0645}"),
    ('\u{FC29}', "\u{0639}\u{062C}"),
    ('\u{FC2A}', "\u{0639}\u{0645}"),
    ('\u{FC2B}', "\u{063A}\u{062C}"),
    ('\u{FC2C}', "\u{063A}\u{0645}"),
    ('\u{FC2D}', "\u{0641}\u{062C}"),
    ('\u{FC2E}', "\u{0641}\u{062D}"),
    ('\u{FC2F}', "\u{0641}\u{062E}"),
    ('\u{FC30}', "\u{0641}\u{0645}"),
    ('\u{FC31}', "\u{0641}\u{0649}"),
    ('\u{FC32}', "\u{0641}\u{064A}"),
    ('\u{FC33}', "\u{0642}\u{062D}"),
    ('\u{FC34}', "\u{0642}\u{0645}"),
    ('\u{FC35}', "\u{0642}\u{0649}"),
    ('\u{FC36}', "\u{0642}\u{064A}"),
    ('\u{FC37}', "\u{0643}\u{0627}"),
    ('\u{FC38}', "\u{0643}\u{062C}"),
    ('\u{FC39}', "\u{0643}\u{062D}"),
    ('\u{FC3A}', "\u{0643}\u{062E}"),
    ('\u{FC3B}', "\u{0643}\u{0644}"),
    ('\u{FC3C}', "\u{0643}\u{0645}"),
    ('\u{FC3D}', "\u{0643}\u{0649}"),
    ('\u{FC3E}', "\u{0643}\u{064A}"),
    ('\u{FC3F}', "\u{0644}\u{062C}"),
    ('\u{FC40}', "\u{0644}\u{062D}"),
    ('\u{FC41}', "\u{0644}\u{062E}"),
    ('\u{FC42}', "\u{0644}\u{0645}"),
    ('\u{FC43}', "\u{0644}\u{0649}"),
    ('\u{FC44}', "\u{0644}\u{064A}"),
    ('\u{FC45}', "\u{0645}\u{062C}"),
    ('\u{FC46}', "\u{0645}\u{062D}"),
    ('\u{FC47}', "\u{0645}\u{062E}"),
    ('\u{FC48}', "\u{0645}\u{0645}"),
    ('\u{FC49}', "\u{0645}\u{0649}"),
    ('\u{FC4A}', "\u{0645}\u{064A}"),
    ('\u{FC4B}', "\u{0646}\u{062C}"),
    ('\u{FC4C}', "\u{0646}\u{062D}"),
    ('\u{FC4D}', "\u{0646}\u{062E}"),
    ('\u{FC4E}', "\u{0646}\u{0645}"),
    ('\u{FC4F}', "\u{0646}\u{0649}"),
    ('\u{FC50}', "\u{0646}\u{064A}"),
    ('\u{FC51}', "\u{0647}\u{062C}"),
    ('\u{FC52}', "\u{0647}\u{0645}"),
    ('\u{FC53}', "\u{0647}\u{0649}"),
    ('\u{FC54}', "\u{0647}\u{064A}"),
    ('\u{FC55}', "\u{064A}\u{062C}"),
    ('\u{FC56}', "\u{064A}\u{062D}"),
    ('\u{FC57}', "\u{064A}\u{062E}"),
    ('\u{FC58}', "\u{064A}\u{0645}"),
    ('\u{FC59}', "\u{064A}\u{0649}"),
    ('\u{FC5A}', "\u{064A}\u{064A}"),
    ('\u{FC5B}', "\u{0630}\u{0670}"),
    ('\u{FC5C}', "\u{0631}\u{0670}"),
    ('\u{FC5D}', "\u{0649}\u{0670}"),
    ('\u{FC5E}', "\u{064C}\u{0651}"),
    ('\u{FC5F}', "\u{064D}\u{0651}"),
    ('\u{FC60}', "\u{064E}\u{0651}"),
    ('\u{FC61}', "\u{064F}\u{0651}"),
    ('\u{FC62}', "\u{0650}\u{0651}"),
    ('\u{FC63}', "\u{0651}\u{0670}"),
    ('\u{FC64}', "\u{0626}\u{0631}"),
    ('\u{FC65}', "\u{0626}\u{0632}"),
    ('\u{FC66}', "\u{0626}\u{0645}"),
    ('\u{FC67}', "\u{0626}\u{0646}"),
    ('\u{FC68}', "\u{0626}\u{0649}"),
    ('\u{FC69}', "\u{0626}\u{064A}"),
    ('\u{FC6A}', "\u{0628}\u{0631}"),
    ('\u{FC6B}', "\u{0628}\u{0632}"),
    ('\u{FC6C}', "\u{0628}\u{0645}"),
    ('\u{FC6D}', "\u{0628}\u{0646}"),
    ('\u{FC6E}', "\u{0628}\u{0649}"),
    ('\u{FC6F}', "\u{0628}\u{064A}"),
    ('\u{FC70}', "\u{062A}\u{0631}"),
    ('\u{FC71}', "\u{062A}\u{0632}"),
    ('\u{FC72}', "\u{062A}\u{0645}"),
    ('\u{FC73}', "\u{062A}\u{0646}"),
    ('\u{FC74}', "\u{062A}\u{0649}"),
    ('\u{FC75}', "\u{062A}\u{064A}"),
    ('\u{FC76}', "\u{062B}\u{0631}"),
    ('\u{FC77}', "\u{062B}\u{0632}"),
    ('\u{FC78}', "\u{062B}\u{0645}"),
    ('\u{FC79}', "\u{062B}\u{0646}"),
    ('\u{FC7A}', "\u{062B}\u{0649}"),
    ('\u{FC7B}', "\u{062B}\u{064A}"),
    ('\u{FC7C}', "\u{0641}\u{0649}"),
    ('\u{FC7D}', "\u{0641}\u{064A}"),
    ('\u{FC7E}', "\u{0642}\u{0649}"),
    ('\u{FC7F}', "\u{0642}\u{064A}"),
    ('\u{FC80}', "\u{0643}\u{0627}"),
    ('\u{FC81}', "\u{0643}\u{0644}"),
    ('\u{FC82}', "\u{0643}\u{0645}"),
    ('\u{FC83}', "\u{0643}\u{0649}"),
    ('\u{FC84}', "\u{0643}\u{064A}"),
    ('\u{FC85}', "\u{0644}\u{0645}"),
    ('\u{FC86}', "\u{0644}\u{0649}"),
    ('\u{FC87}', "\u{0644}\u{064A}"),
    ('\u{FC88}', "\u{0645}\u{0627}"),
    ('\u{FC89}', "\u{0645}\u{0645}"),
    ('\u{FC8A}', "\u{0646}\u{0631}"),
    ('\u{FC8B}', "\u{0646}\u{0632}"),
    ('\u{FC8C}', "\u{0646}\u{0645}"),
    ('\u{FC8D}', "\u{0646}\u{0646}"),
    ('\u{FC8E}', "\u{0646}\u{0649}"),
    ('\u{FC8F}', "\u{0646}\u{064A}"),
    ('\u{FC90}', "\u{0649}\u{0670}"),
    ('\u{FC91}', "\u{064A}\u{0631}"),
    ('\u{FC92}', "\u{064A}\u{0632}"),
    ('\u{FC93}', "\u{064A}\u{0645}"),
    ('\u{FC94}', "\u{064A}\u{0646}"),
    ('\u{FC95}', "\u{064A}\u{0649}"),
    ('\u{FC96}', "\u{064A}\u{064A}"),
    ('\u{FC97}', "\u{0626}\u{062C}"),
    ('\u{FC98}', "\u{0626}\u{062D}"),
    ('\u{FC99}', "\u{0626}\u{062E}"),
    ('\u{FC9A}', "\u{0626}\u{0645}"),
    ('\u{FC9B}', "\u{0626}\u{0647}"),
    ('\u{FC9C}', "\u{0628}\u{062C}"),
    ('\u{FC9D}', "\u{0628}\u{062D}"),
    ('\u{FC9E}', "\u{0628}\u{062E}"),
    ('\u{FC9F}', "\u{0628}\u{0645}"),
    ('\u{FCA0}', "\u{0628}\u{0647}"),
    ('\u{FCA1}', "\u{062A}\u{062C}"),
    ('\u{FCA2}', "\u{062A}\u{062D}"),
    ('\u{FCA3}', "\u{062A}\u{062E}"),
    ('\u{FCA4}', "\u{062A}\u{0645}"),
    ('\u{FCA5}', "\u{062A}\u{0647}"),
    ('\u{FCA6}', "\u{062B}\u{0645}"),
    ('\u{FCA7}', "\u{062C}\u{062D}"),
    ('\u{FCA8}', "\u{062C}\u{0645}"),
    ('\u{FCA9}', "\u{062D}\u{062C}"),
    ('\u{FCAA}', "\u{062D}\u{0645}"),
    ('\u{FCAB}', "\u{062E}\u{062C}"),
    ('\u{FCAC}', "\u{062E}\u{0645}"),
    ('\u{FCAD}', "\u{0633}\u{062C}"),
    ('\u{FCAE}', "\u{0633}\u{062D}"),
    ('\u{FCAF}', "\u{0633}\u{062E}"),
    ('\u{FCB0}', "\u{0633}\u{0645}"),
    ('\u{FCB1}', "\u{0635}\u{062D}"),
    ('\u{FCB2}', "\u{0635}\u{062E}"),
    ('\u{FCB3}', "\u{0635}\u{0645}"),
    ('\u{FCB4}', "\u{0636}\u{062C}"),
    ('\u{FCB5}', "\u{0636}\u{062D}"),
    ('\u{FCB6}', "\u{0636}\u{062E}"),
    ('\u{FCB7}', "\u{0636}\u{0645}"),
    ('\u{FCB8}', "\u{0637}\u{062D}"),
    ('\u{FCB9}', "\u{0638}\u{0645}"),
    ('\u{FCBA}', "\u{0639}\u{062C}"),
    ('\u{FCBB}', "\u{0639}\u{0645}"),
    ('\u{FCBC}', "\u{063A}\u{062C}"),
    ('\u{FCBD}', "\u{063A}\u{0645}"),
    ('\u{FCBE}', "\u{0641}\u{062C}"),
    ('\u{FCBF}', "\u{0641}\u{062D}"),
    ('\u{FCC0}', "\u{0641}\u{062E}"),
    ('\u{FCC1}', "\u{0641}\u{0645}"),
    ('\u{FCC2}', "\u{0642}\u{062D}"),
    ('\u{FCC3}', "\u{0642}\u{0645}"),
    ('\u{FCC4}', "\u{0643}\u{062C}"),
    ('\u{FCC5}', "\u{0643}\u{062D}"),
    ('\u{FCC6}', "\u{0643}\u{062E}"),
    ('\u{FCC7}', "\u{0643}\u{0644}"),
    ('\u{FCC8}', "\u{0643}\u{0645}"),
    ('\u{FCC9}', "\u{0644}\u{062C}"),
    ('\u{FCCA}', "\u{0644}\u{062D}"),
    ('\u{FCCB}', "\u{0644}\u{062E}"),
    ('\u{FCCC}', "\u{0644}\u{0645}"),
    ('\u{FCCD}', "\u{0644}\u{0647}"),
    ('\u{FCCE}', "\u{0645}\u{062C}"),
    ('\u{FCCF}', "\u{0645}\u{062D}"),
    ('\u{FCD0}', "\u{0645}\u{062E}"),
    ('\u{FCD1}', "\u{0645}\u{0645}"),
    ('\u{FCD2}', "\u{0646}\u{062C}"),
    ('\u{FCD3}', "\u{0646}\u{062D}"),
    ('\u{FCD4}', "\u{0646}\u{062E}"),
    ('\u{FCD5}', "\u{0646}\u{0645}"),
    ('\u{FCD6}', "\u{0646}\u{0647}"),
    ('\u{FCD7}', "\u{0647}\u{062C}"),
    ('\u{FCD8}', "\u{0647}\u{0645}"),
    ('\u{FCD9}', "\u{0647}\u{0670}"),
    ('\u{FCDA}', "\u{064A}\u{062C}"),
    ('\u{FCDB}', "\u{064A}\u{062D}"),
    ('\u{FCDC}', "\u{064A}\u{062E}"),
    ('\u{FCDD}', "\u{064A}\u{0645}"),
    ('\u{FCDE}', "\u{064A}\u{0647}"),
    ('\u{FCDF}', "\u{0626}\u{0645}"),
    ('\u{FCE0}', "\u{0626}\u{0647}"),
    ('\u{FCE1}', "\u{0628}\u{0645}"),
    ('\u{FCE2}', "\u{0628}\u{0647}"),
    ('\u{FCE3}', "\u{062A}\u{0645}"),
    ('\u{FCE4}', "\u{062A}\u{0647}"),
    ('\u{FCE5}', "\u{062B}\u{0645}"),
    ('\u{FCE6}', "\u{062B}\u{0647}"),
    ('\u{FCE7}', "\u{0633}\u{0645}"),
    ('\u{FCE8}', "\u{0633}\u{0647}"),
    ('\u{FCE9}', "\u{0634}\u{0645}"),
    ('\u{FCEA}', "\u{0634}\u{0647}"),
    ('\u{FCEB}', "\u{0643}\u{0644}"),
    ('\u{FCEC}', "\u{0643}\u{0645}"),
    ('\u{FCED}', "\u{0644}\u{0645}"),
    ('\u{FCEE}', "\u{0646}\u{0645}"),
    ('\u{FCEF}', "\u{0646}\u{0647}"),
    ('\u{FCF0}', "\u{064A}\u{0645}"),
    ('\u{FCF1}', "\u{064A}\u{0647}"),
    ('\u{FCF2}', "\u{0640}\u{064E}\u{0651}"),
    ('\u{FCF3}', "\u{0640}\u{064F}\u{0651}"),
    ('\u{FCF4}', "\u{0640}\u{0650}\u{0651}"),
    ('\u{FCF5}', "\u{0637}\u{0649}"),
    ('\u{FCF6}', "\u{0637}\u{064A}"),
    ('\u{FCF7}', "\u{0639}\u{0649}"),
    ('\u{FCF8}', "\u{0639}\u{064A}"),
    ('\u{FCF9}', "\u{063A}\u{0649}"),
    ('\u{FCFA}', "\u{063A}\u{064A}"),
    ('\u{FCFB}', "\u{0633}\u{0649}"),
    ('\u{FCFC}', "\u{0633}\u{064A}"),
    ('\u{FCFD}', "\u{0634}\u{0649}"),
    ('\u{FCFE}', "\u{0634}\u{064A}"),
    ('\u{FCFF}', "\u{062D}\u{0649}"),
    ('\u{FD00}', "\u{062D}\u{064A}"),
    ('\u{FD01}', "\u{062C}\u{0649}"),
    ('\u{FD02}', "\u{062C}\u{064A}"),
    ('\u{FD03}', "\u{062E}\u{0649}"),
    ('\u{FD04}', "\u{062E}\u{064A}"),
    ('\u{FD05}', "\u{0635}\u{0649}"),
    ('\u{FD06}', "\u{0635}\u{064A}"),
    ('\u{FD07}', "\u{0636}\u{0649}"),
    ('\u{FD08}', "\u{0636}\u{064A}"),
    ('\u{FD09}', "\u{0634}\u{062C}"),
    ('\u{FD0A}', "\u{0634}\u{062D}"),
    ('\u{FD0B}', "\u{0634}\u{062E}"),
    ('\u{FD0C}', "\u{0634}\u{0645}"),
    ('\u{FD0D}', "\u{0634}\u{0631}"),
    ('\u{FD0E}', "\u{0633}\u{0631}"),
    ('\u{FD0F}', "\u{0635}\u{0631}"),
    ('\u{FD10}', "\u{0636}\u{0631}"),
    ('\u{FD11}', "\u{0637}\u{0649}"),
    ('\u{FD12}', "\u{0637}\u{064A}"),
    ('\u{FD13}', "\u{0639}\u{0649}"),
    ('\u{FD14}', "\u{0639}\u{064A}"),
    ('\u{FD15}', "\u{063A}\u{0649}"),
    ('\u{FD16}', "\u{063A}\u{064A}"),
    ('\u{FD17}', "\u{0633}\u{0649}"),
    ('\u{FD18}', "\u{0633}\u{064A}"),
    ('\u{FD19}', "\u{0634}\u{0649}"),
    ('\u{FD1A}', "\u{0634}\u{064A}"),
    ('\u{FD1B}', "\u{062D}\u{0649}"),
    ('\u{FD1C}', "\u{062D}\u{064A}"),
    ('\u{FD1D}', "\u{062C}\u{0649}"),
    ('\u{FD1E}', "\u{062C}\u{064A}"),
    ('\u{FD1F}', "\u{062E}\u{0649}"),
    ('\u{FD20}', "\u{062E}\u{064A}"),
    ('\u{FD21}', "\u{0635}\u{0649}"),
    ('\u{FD22}', "\u{0635}\u{064A}"),
    ('\u{FD23}', "\u{0636}\u{0649}"),
    ('\u{FD24}', "\u{0636}\u{064A}"),
    ('\u{FD25}', "\u{0634}\u{062C}"),
    ('\u{FD26}', "\u{0634}\u{062D}"),
    ('\u{FD27}', "\u{0634}\u{062E}"),
    ('\u{FD28}', "\u{0634}\u{0645}"),
    ('\u{FD29}', "\u{0634}\u{0631}"),
    ('\u{FD2A}', "\u{0633}\u{0631}"),
    ('\u{FD2B}', "\u{0635}\u{0631}"),
    ('\u{FD2C}', "\u{0636}\u{0631}"),
    ('\u{FD2D}', "\u{0634}\u{062C}"),
    ('\u{FD2E}', "\u{0634}\u{062D}"),
    ('\u{FD2F}', "\u{0634}\u{062E}"),
    ('\u{FD30}', "\u{0634}\u{0645}"),
    ('\u{FD31}', "\u{0633}\u{0647}"),
    ('\u{FD32}', "\u{0634}\u{0647}"),
    ('\u{FD33}', "\u{0637}\u{0645}"),
    ('\u{FD34}', "\u{0633}\u{062C}"),
    ('\u{FD35}', "\u{0633}\u{062D}"),
    ('\u{FD36}', "\u{0633}\u{062E}"),
    ('\u{FD37}', "\u{0634}\u{062C}"),
    ('\u{FD38}', "\u{0634}\u{062D}"),
    ('\u{FD39}', "\u{0634}\u{062E}"),
    ('\u{FD3A}', "\u{0637}\u{0645}"),
    ('\u{FD3B}', "\u{0638}\u{0645}"),
    ('\u{FD3C}', "\u{0627}\u{064B}"),
    ('\u{FD3D}', "\u{0627}\u{064B}"),
    ('\u{FD50}', "\u{062A}\u{062C}\u{0645}"),
    ('\u{FD51}', "\u{062A}\u{062D}\u{062C}"),
    ('\u{FD52}', "\u{062A}\u{062D}\u{062C}"),
    ('\u{FD53}', "\u{062A}\u{062D}\u{0645}"),
    ('\u{FD54}', "\u{062A}\u{062E}\u{0645}"),
    ('\u{FD55}', "\u{062A}\u{0645}\u{062C}"),
    ('\u{FD56}', "\u{062A}\u{0645}\u{062D}"),
    ('\u{FD57}', "\u{062A}\u{0645}\u{062E}"),
    ('\u{FD58}', "\u{062C}\u{0645}\u{062D}"),
    ('\u{FD59}', "\u{062C}\u{0645}\u{062D}"),
    ('\u{FD5A}', "\u{062D}\u{0645}\u{064A}"),
    ('\u{FD5B}', "\u{062D}\u{0645}\u{0649}"),
    ('\u{FD5C}', "\u{0633}\u{062D}\u{062C}"),
    ('\u{FD5D}', "\u{0633}\u{062C}\u{062D}"),
    ('\u{FD5E}', "\u{0633}\u{062C}\u{0649}"),
    ('\u{FD5F}', "\u{0633}\u{0645}\u{062D}"),
    ('\u{FD60}', "\u{0633}\u{0645}\u{062D}"),
    ('\u{FD61}', "\u{0633}\u{0645}\u{062C}"),
    ('\u{FD62}', "\u{0633}\u{0645}\u{0645}"),
    ('\u{FD63}', "\u{0633}\u{0645}\u{0645}"),
    ('\u{FD64}', "\u{0635}\u{062D}\u{062D}"),
    ('\u{FD65}', "\u{0635}\u{062D}\u{062D}"),
    ('\u{FD66}', "\u{0635}\u{0645}\u{0645}"),
    ('\u{FD67}', "\u{0634}\u{062D}\u{0645}"),
    ('\u{FD68}', "\u{0634}\u{062D}\u{0645}"),
    ('\u{FD69}', "\u{0634}\u{062C}\u{064A}"),
    ('\u{FD6A}', "\u{0634}\u{0645}\u{062E}"),
    ('\u{FD6B}', "\u{0634}\u{0645}\u{062E}"),
    ('\u{FD6C}', "\u{0634}\u{0645}\u{0645}"),
    ('\u{FD6D}', "\u{0634}\u{0645}\u{0645}"),
    ('\u{FD6E}', "\u{0636}\u{062D}\u{0649}"),
    ('\u{FD6F}', "\u{0636}\u{062E}\u{0645}"),
    ('\u{FD70}', "\u{0636}\u{062E}\u{0645}"),
    ('\u{FD71}', "\u{0637}\u{0645}\u{062D}"),
    ('\u{FD72}', "\u{0637}\u{0645}\u{062D}"),
    ('\u{FD73}', "\u{0637}\u{0645}\u{0645}"),
    ('\u{FD74}', "\u{0637}\u{0645}\u{064A}"),
    ('\u{FD75}', "\u{0639}\u{062C}\u{0645}"),
    ('\u{FD76}', "\u{0639}\u{0645}\u{0645}"),
    ('\u{FD77}', "\u{0639}\u{0645}\u{0645}"),
    ('\u{FD78}', "\u{0639}\u{0645}\u{0649}"),
    ('\u{FD79}', "\u{063A}\u{0645}\u{0645}"),
    ('\u{FD7A}', "\u{063A}\u{0645}\u{064A}"),
    ('\u{FD7B}', "\u{063A}\u{0645}\u{0649}"),
    ('\u{FD7C}', "\u{0641}\u{062E}\u{0645}"),
    ('\u{FD7D}', "\u{0641}\u{062E}\u{0645}"),
    ('\u{FD7E}', "\u{0642}\u{0645}\u{062D}"),
    ('\u{FD7F}', "\u{0642}\u{0645}\u{0645}"),
    ('\u{FD80}', "\u{0644}\u{062D}\u{0645}"),
    ('\u{FD81}', "\u{0644}\u{062D}\u{064A}"),
    ('\u{FD82}', "\u{0644}\u{062D}\u{0649}"),
    ('\u{FD83}', "\u{0644}\u{062C}\u{062C}"),
    ('\u{FD84}', "\u{0644}\u{062C}\u{062C}"),
    ('\u{FD85}', "\u{0644}\u{062E}\u{0645}"),
    ('\u{FD86}', "\u{0644}\u{062E}\u{0645}"),
    ('\u{FD87}', "\u{0644}\u{0645}\u{062D}"),
    ('\u{FD88}', "\u{0644}\u{0645}\u{062D}"),
    ('\u{FD89}', "\u{0645}\u{062D}\u{062C}"),
    ('\u{FD8A}', "\u{0645}\u{062D}\u{0645}"),
    ('\u{FD8B}', "\u{0645}\u{062D}\u{064A}"),
    ('\u{FD8C}', "\u{0645}\u{062C}\u{062D}"),
    ('\u{FD8D}', "\u{0645}\u{062C}\u{0645}"),
    ('\u{FD8E}', "\u{0645}\u{062E}\u{062C}"),
    ('\u{FD8F}', "\u{0645}\u{062E}\u{0645}"),
    ('\u{FD92}', "\u{0645}\u{062C}\u{062E}"),
    ('\u{FD93}', "\u{0647}\u{0645}\u{062C}"),
    ('\u{FD94}', "\u{0647}\u{0645}\u{0645}"),
    ('\u{FD95}', "\u{0646}\u{062D}\u{0645}"),
    ('\u{FD96}', "\u{0646}\u{062D}\u{0649}"),
    ('\u{FD97}', "\u{0646}\u{062C}\u{0645}"),
    ('\u{FD98}', "\u{0646}\u{062C}\u{0645}"),
    ('\u{FD99}', "\u{0646}\u{062C}\u{0649}"),
    ('\u{FD9A}', "\u{0646}\u{0645}\u{064A}"),
    ('\u{FD9B}', "\u{0646}\u{0645}\u{0649}"),
    ('\u{FD9C}', "\u{064A}\u{0645}\u{0645}"),
    ('\u{FD9D}', "\u{064A}\u{0645}\u{0645}"),
    ('\u{FD9E}', "\u{0628}\u{062E}\u{064A}"),
    ('\u{FD9F}', "\u{062A}\u{062C}\u{064A}"),
    ('\u{FDA0}', "\u{062A}\u{062C}\u{0649}"),
    ('\u{FDA1}', "\u{062A}\u{062E}\u{064A}"),
    ('\u{FDA2}', "\u{062A}\u{062E}\u{0649}"),
    ('\u{FDA3}', "\u{062A}\u{0645}\u{064A}"),
    ('\u{FDA4}', "\u{062A}\u{0645}\u{0649}"),
    ('\u{FDA5}', "\u{062C}\u{0645}\u{064A}"),
    ('\u{FDA6}', "\u{062C}\u{062D}\u{0649}"),
    ('\u{FDA7}', "\u{062C}\u{0645}\u{0649}"),
    ('\u{FDA8}', "\u{0633}\u{062E}\u{0649}"),
    ('\u{FDA9}', "\u{0635}\u{062D}\u{064A}"),
    ('\u{FDAA}', "\u{0634}\u{062D}\u{064A}"),
    ('\u{FDAB}', "\u{0636}\u{062D}\u{064A}"),
    ('\u{FDAC}', "\u{0644}\u{062C}\u{064A}"),
    ('\u{FDAD}', "\u{0644}\u{0645}\u{064A}"),
    ('\u{FDAE}', "\u{064A}\u{062D}\u{064A}"),
    ('\u{FDAF}', "\u{064A}\u{062C}\u{064A}"),
    ('\u{FDB0}', "\u{064A}\u{0645}\u{064A}"),
    ('\u{FDB1}', "\u{0645}\u{0645}\u{064A}"),
    ('\u{FDB2}', "\u{0642}\u{0645}\u{064A}"),
    ('\u{FDB3}', "\u{0646}\u{062D}\u{064A}"),
    ('\u{FDB4}', "\u{0642}\u{0645}\u{062D}"),
    ('\u{FDB5}', "\u{0644}\u{062D}\u{0645}"),
    ('\u{FDB6}', "\u{0639}\u{0645}\u{064A}"),
    ('\u{FDB7}', "\u{0643}\u{0645}\u{064A}"),
    ('\u{FDB8}', "\u{0646}\u{062C}\u{062D}"),
    ('\u{FDB9}', "\u{0645}\u{062E}\u{064A}"),
    ('\u{FDBA}', "\u{0644}\u{062C}\u{0645}"),
    ('\u{FDBB}', "\u{0643}\u{0645}\u{0645}"),
    ('\u{FDBC}', "\u{0644}\u{062C}\u{0645}"),
    ('\u{FDBD}', "\u{0646}\u{062C}\u{062D}"),
    ('\u{FDBE}', "\u{062C}\u{062D}\u{064A}"),
    ('\u{FDBF}', "\u{062D}\u{062C}\u{064A}"),
    ('\u{FDC0}', "\u{0645}\u{062C}\u{064A}"),
    ('\u{FDC1}', "\u{0641}\u{0645}\u{064A}"),
    ('\u{FDC2}', "\u{0628}\u{062D}\u{064A}"),
    ('\u{FDC3}', "\u{0643}\u{0645}\u{0645}"),
    ('\u{FDC4}', "\u{0639}\u{062C}\u{0645}"),
    ('\u{FDC5}', "\u{0635}\u{0645}\u{0645}"),
    ('\u{FDC6}', "\u{0633}\u{062E}\u{064A}"),
    ('\u{FDC7}', "\u{0646}\u{062C}\u{064A}"),
    ('\u{FDF0}', "\u{0635}\u{0644}\u{06D2}"),
    ('\u{FDF1}', "\u{0642}\u{0644}\u{06D2}"),
    ('\u{FDF2}', "\u{0627}\u{0644}\u{0644}\u{0647}"),
    ('\u{FDF3}', "\u{0627}\u{0643}\u{0628}\u{0631}"),
    ('\u{FDF4}', "\u{0645}\u{062D}\u{0645}\u{062F}"),
    ('\u{FDF5}', "\u{0635}\u{0644}\u{0639}\u{0645}"),
    ('\u{FDF6}', "\u{0631}\u{0633}\u{0648}\u{0644}"),
    ('\u{FDF7}', "\u{0639}\u{0644}\u{064A}\u{0647}"),
    ('\u{FDF8}', "\u{0648}\u{0633}\u{0644}\u{0645}"),
    ('\u{FDF9}', "\u{0635}\u{0644}\u{0649}"),
    ('\u{FDFA}', "\u{0635}\u{0644}\u{0649}\u{0020}\u{0627}\u{0644}\u{0644}\u{0647}\u{0020}\u{0639}\u{0644}\u{064A}\u{0647}\u{0020}\u{0648}\u{0633}\u{0644}\u{0645}"),
    ('\u{FDFB}', "\u{062C}\u{0644}\u{0020}\u{062C}\u{0644}\u{0627}\u{0644}\u{0647}"),
    ('\u{FDFC}', "\u{0631}\u{06CC}\u{0627}\u{0644}"),
    ('\u{FE70}', "\u{064B}"),
    ('\u{FE71}', "\u{0640}\u{064B}"),
    ('\u{FE72}', "\u{064C}"),
    ('\u{FE74}', "\u{064D}"),
    ('\u{FE76}', "\u{064E}"),
    ('\u{FE77}', "\u{0640}\u{064E}"),
    ('\u{FE78}', "\u{064F}"),
    ('\u{FE79}', "\u{0640}\u{064F}"),
    ('\u{FE7A}', "\u{0650}"),
    ('\u{FE7B}', "\u{0640}\u{0650}"),
    ('\u{FE7C}', "\u{0651}"),
    ('\u{FE7D}', "\u{0640}\u{0651}"),
    ('\u{FE7E}', "\u{0652}"),
    ('\u{FE7F}', "\u{0640}\u{0652}"),
    ('\u{FE80}', "\u{0621}"),
    ('\u{FE81}', "\u{0622}"),
    ('\u{FE82}', "\u{0622}"),
    ('\u{FE83}', "\u{0623}"),
    ('\u{FE84}', "\u{0623}"),
    ('\u{FE85}', "\u{0624}"),
    ('\u{FE86}', "\u{0624}"),
    ('\u{FE87}', "\u{0625}"),
    ('\u{FE88}', "\u{0625}"),
    ('\u{FE89}', "\u{0626}"),
    ('\u{FE8A}', "\u{0626}"),
    ('\u{FE8B}', "\u{0626}"),
    ('\u{FE8C}', "\u{0626}"),
    ('\u{FE8D}', "\u{0627}"),
    ('\u{FE8E}', "\u{0627}"),
    ('\u{FE8F}', "\u{0628}"),
    ('\u{FE90}', "\u{0628}"),
    ('\u{FE91}', "\u{0628}"),
    ('\u{FE92}', "\u{0628}"),
    ('\u{FE93}', "\u{0629}"),
    ('\u{FE94}', "\u{0629}"),
    ('\u{FE95}', "\u{062A}"),
    ('\u{FE96}', "\u{062A}"),
    ('\u{FE97}', "\u{062A}"),
    ('\u{FE98}', "\u{062A}"),
    ('\u{FE99}', "\u{062B}"),
    ('\u{FE9A}', "\u{062B}"),
    ('\u{FE9B}', "\u{062B}"),
    ('\u{FE9C}', "\u{062B}"),
    ('\u{FE9D}', "\u{062C}"),
    ('\u{FE9E}', "\u{062C}"),
    ('\u{FE9F}', "\u{062C}"),
    ('\u{FEA0}', "\u{062C}"),
    ('\u{FEA1}', "\u{062D}"),
    ('\u{FEA2}', "\u{062D}"),
    ('\u{FEA3}', "\u{062D}"),
    ('\u{FEA4}', "\u{062D}"),
    ('\u{FEA5}', "\u{062E}"),
    ('\u{FEA6}', "\u{062E}"),
    ('\u{FEA7}', "\u{062E}"),
    ('\u{FEA8}', "\u{062E}"),
    ('\u{FEA9}', "\u{062F}"),
    ('\u{FEAA}', "\u{062F}"),
    ('\u{FEAB}', "\u{0630}"),
    ('\u{FEAC}', "\u{0630}"),
    ('\u{FEAD}', "\u{0631}"),
    ('\u{FEAE}', "\u{0631}"),
    ('\u{FEAF}', "\u{0632}"),
    ('\u{FEB0}', "\u{0632}"),
    ('\u{FEB1}', "\u{0633}"),
    ('\u{FEB2}', "\u{0633}"),
    ('\u{FEB3}', "\u{0633}"),
    ('\u{FEB4}', "\u{0633}"),
    ('\u{FEB5}', "\u{0634}"),
    ('\u{FEB6}', "\u{0634}"),
    ('\u{FEB7}', "\u{0634}"),
    ('\u{FEB8}', "\u{0634}"),
    ('\u{FEB9}', "\u{0635}"),
    ('\u{FEBA}', "\u{0635}"),
    ('\u{FEBB}', "\u{0635}"),
    ('\u{FEBC}', "\u{0635}"),
    ('\u{FEBD}', "\u{0636}"),
    ('\u{FEBE}', "\u{0636}"),
    ('\u{FEBF}', "\u{0636}"),
    ('\u{FEC0}', "\u{0636}"),
    ('\u{FEC1}', "\u{0637}"),
    ('\u{FEC2}', "\u{0637}"),
    ('\u{FEC3}', "\u{0637}"),
    ('\u{FEC4}', "\u{0637}"),
    ('\u{FEC5}', "\u{0638}"),
    ('\u{FEC6}', "\u{0638}"),
    ('\u{FEC7}', "\u{0638}"),
    ('\u{FEC8}', "\u{0638}"),
    ('\u{FEC9}', "\u{0639}"),
    ('\u{FECA}', "\u{0639}"),
    ('\u{FECB}', "\u{0639}"),
    ('\u{FECC}', "\u{0639}"),
    ('\u{FECD}', "\u{063A}"),
    ('\u{FECE}', "\u{063A}"),
    ('\u{FECF}', "\u{063A}"),
    ('\u{FED0}', "\u{063A}"),
    ('\u{FED1}', "\u{0641}"),
    ('\u{FED2}', "\u{0641}"),
    ('\u{FED3}', "\u{0641}"),
    ('\u{FED4}', "\u{0641}"),
    ('\u{FED5}', "\u{0642}"),
    ('\u{FED6}', "\u{0642}"),
    ('\u{FED7}', "\u{0642}"),
    ('\u{FED8}', "\u{0642}"),
    ('\u{FED9}', "\u{0643}"),
    ('\u{FEDA}', "\u{0643}"),
    ('\u{FEDB}', "\u{0643}"),
    ('\u{FEDC}', "\u{0643}"),
    ('\u{FEDD}', "\u{0644}"),
    ('\u{FEDE}', "\u{0644}"),
    ('\u{FEDF}', "\u{0644}"),
    ('\u{FEE0}', "\u{0644}"),
    ('\u{FEE1}', "\u{0645}"),
    ('\u{FEE2}', "\u{0645}"),
    ('\u{FEE3}', "\u{0645}"),
    ('\u{FEE4}', "\u{0645}"),
    ('\u{FEE5}', "\u{0646}"),
    ('\u{FEE6}', "\u{0646}"),
    ('\u{FEE7}', "\u{0646}"),
    ('\u{FEE8}', "\u{0646}"),
    ('\u{FEE9}', "\u{0647}"),
    ('\u{FEEA}', "\u{0647}"),
    ('\u{FEEB}', "\u{0647}"),
    ('\u{FEEC}', "\u{0647}"),
    ('\u{FEED}', "\u{0648}"),
    ('\u{FEEE}', "\u{0648}"),
    ('\u{FEEF}', "\u{0649}"),
    ('\u{FEF0}', "\u{0649}"),
    ('\u{FEF1}', "\u{064A}"),
    ('\u{FEF2}', "\u{064A}"),
    ('\u{FEF3}', "\u{064A}"),
    ('\u{FEF4}', "\u{064A}"),
    ('\u{FEF5}', "\u{0644}\u{0622}"),
    ('\u{FEF6}', "\u{0644}\u{0622}"),
    ('\u{FEF7}', "\u{0644}\u{0623}"),
    ('\u{FEF8}', "\u{0644}\u{0623}"),
    ('\u{FEF9}', "\u{0644}\u{0625}"),
    ('\u{FEFA}', "\u{0644}\u{0625}"),
    ('\u{FEFB}', "\u{0644}\u{0627}"),
    ('\u{FEFC}', "\u{0644}\u{0627}"),
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn key_form_unifies_kef_and_ye() {
        assert_eq!(key_form("كتابي"), key_form("کتابی"));
        assert_eq!(key_form("كتابى"), "کتابی");
        assert_eq!(key_form("کتابی"), "کتابی");
    }

    #[test]
    fn key_form_drops_harakat_tatweel_zwnj() {
        assert_eq!(key_form("كِتـابخانه\u{200C}سی"), "کتابخانهسی");
        assert_eq!(key_form("دَوْلَتْ"), "دولت");
        assert_eq!(key_form("اللّٰه"), "الله");
        assert_eq!(key_form("بـ\u{200D}ـو"), "بو");
    }

    #[test]
    fn precomposed_hamza_letters_kept() {
        assert_eq!(key_form("مسئله"), "مسئله");
        assert_eq!(key_form("مؤلف"), "مؤلف");
        assert_eq!(key_form("أمر إسلام"), "أمر إسلام");
    }

    #[test]
    fn decomposed_hamza_and_madda_share_the_precomposed_key() {
        // Canonical pairs: alef with madda, hamza above and below; waw and
        // ye with hamza above; heh goal and yeh barree with hamza above.
        assert_eq!(key_form("\u{0627}\u{0653}"), key_form("\u{0622}"));
        assert_eq!(key_form("\u{0627}\u{0654}مر"), key_form("أمر"));
        assert_eq!(key_form("\u{0627}\u{0655}سلام"), key_form("إسلام"));
        assert_eq!(key_form("م\u{0648}\u{0654}لف"), key_form("مؤلف"));
        assert_eq!(key_form("مس\u{064A}\u{0654}له"), key_form("مسئله"));
        assert_eq!(key_form("مس\u{06CC}\u{0654}له"), key_form("مسئله"));
        assert_eq!(key_form("\u{06C1}\u{0654}"), "\u{06C2}");
        assert_eq!(key_form("\u{06D2}\u{0654}"), "\u{06D3}");
        // Izafet hamza: heh or ae with hamza above, and the precomposed
        // letter, all give `ۀ`.
        assert_eq!(key_form("خانه\u{0654}"), "خان\u{06C0}");
        assert_eq!(key_form("خان\u{06D5}\u{0654}"), "خان\u{06C0}");
        assert_eq!(key_form("خان\u{06C0}"), "خان\u{06C0}");
        // Harakat between the letter and the hamza do not block it.
        assert_eq!(key_form("\u{0627}\u{064E}\u{0654}"), "\u{0623}");
        // A hamza mark on a letter without a precomposed form is dropped.
        assert_eq!(key_form("ر\u{0654}"), "ر");
        assert_eq!(key_form("\u{0654}"), "");
    }

    #[test]
    fn hamza_composes_across_removed_joiners_and_tatweel() {
        assert_eq!(key_form("خانه\u{200C}\u{0654}"), "خان\u{06C0}");
        assert_eq!(key_form("خانه\u{200D}\u{0654}"), "خان\u{06C0}");
        assert_eq!(key_form("خانه\u{0640}\u{0654}"), "خان\u{06C0}");
        assert_eq!(key_form("\u{0627}\u{0640}\u{0653}"), "\u{0622}");
    }

    #[test]
    fn eval_normalize_reads_ascii_digits_as_arabic_indic() {
        assert_eq!(
            eval_normalize("سنه 1293 تاریخنده"),
            eval_normalize("سنه ١٢٩٣ تاریخنده")
        );
        assert_eq!(eval_normalize("۱۲۹۳ 0"), "١٢٩٣ ٠");
        // Lookup keys keep ASCII digits; only measurement folds them.
        assert_eq!(key_form("1293"), "1293");
    }

    #[test]
    fn eval_normalize_reads_ascii_punctuation_as_arabic() {
        assert_eq!(eval_normalize("بو, شو; نه?"), eval_normalize("بو، شو؛ نه؟"));
        assert_eq!(eval_normalize("نه?"), "نه؟");
        // Lookup keys keep ASCII punctuation; only measurement folds it.
        assert_eq!(key_form("نه?"), "نه?");
    }

    #[test]
    fn persian_digits_become_arabic_digits() {
        assert_eq!(key_form("۱۲۹۳"), "١٢٩٣");
        assert_eq!(key_form("۰۴۵۶۷۸۹"), "٠٤٥٦٧٨٩");
        assert_eq!(key_form("١٢٩٣"), "١٢٩٣");
    }

    #[test]
    fn presentation_forms_fold_per_block() {
        // Presentation Forms-A (U+FB50-U+FDFF).
        assert_eq!(fold_presentation_forms("\u{FB8E}"), "\u{06A9}"); // keheh isolated
        assert_eq!(fold_presentation_forms("\u{FB94}"), "\u{06AF}"); // ﮔ gaf initial
        assert_eq!(fold_presentation_forms("\u{FB58}"), "\u{067E}"); // peh initial
        assert_eq!(fold_presentation_forms("\u{FBD3}"), "\u{06AD}"); // ng isolated
        assert_eq!(fold_presentation_forms("\u{FBDE}"), "\u{06CB}"); // ve isolated
        // Presentation Forms-B (U+FE70-U+FEFF).
        assert_eq!(fold_presentation_forms("\u{FEDB}"), "\u{0643}"); // ﻛ kaf initial
        assert_eq!(fold_presentation_forms("\u{FE91}"), "\u{0628}"); // ﺑ beh initial
        assert_eq!(fold_presentation_forms("\u{FEEA}"), "\u{0647}"); // heh final
        assert_eq!(
            fold_presentation_forms("\u{FEDB}\u{FE98}\u{FE8E}\u{FE91}"),
            "\u{0643}\u{062A}\u{0627}\u{0628}"
        );
        assert_eq!(fold_presentation_forms("abc کتاب"), "abc کتاب");
    }

    #[test]
    fn lam_alef_ligature_expands_to_two_letters() {
        assert_eq!(fold_presentation_forms("\u{FEFB}"), "لا");
        assert_eq!(fold_presentation_forms("\u{FEFC}"), "لا");
        assert_eq!(fold_presentation_forms("\u{FEF5}"), "\u{0644}\u{0622}");
    }

    #[test]
    fn multi_letter_ligatures_expand_to_all_letters() {
        assert_eq!(
            fold_presentation_forms("\u{FDF2}"),
            "\u{0627}\u{0644}\u{0644}\u{0647}"
        );
        // A ligature of several words keeps the spaces between them.
        assert_eq!(fold_presentation_forms("\u{FDFA}").split(' ').count(), 4);
        assert_eq!(
            fold_presentation_forms("\u{FDFB}"),
            "\u{062C}\u{0644} \u{062C}\u{0644}\u{0627}\u{0644}\u{0647}"
        );
    }

    #[test]
    fn isolated_haraka_form_keeps_only_the_mark() {
        assert_eq!(fold_presentation_forms("\u{FE70}"), "\u{064B}");
        assert_eq!(fold_presentation_forms("\u{FC5E}"), "\u{064C}\u{0651}");
    }

    #[test]
    fn code_points_without_decomposition_stay() {
        assert_eq!(fold_presentation_forms("\u{FEFF}"), "\u{FEFF}");
        assert_eq!(fold_presentation_forms("\u{FD3E}"), "\u{FD3E}");
        assert_eq!(fold_presentation_forms("\u{FDFD}"), "\u{FDFD}");
    }

    /// The table equals the shared vector the Kotlin folding table is tested
    /// against (`TextNormalizerTest.presentationFormsFoldToBaseLetters`), so
    /// the app and the measurement tools fold the same way.
    #[test]
    fn table_matches_shared_tsv() {
        let path = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../test/resources/ota/presentation_forms.tsv"
        );
        let tsv = std::fs::read_to_string(path).expect("shared presentation-form vector");
        let hex = |h: &str| char::from_u32(u32::from_str_radix(h, 16).unwrap()).unwrap();
        let rows: Vec<(char, String)> = tsv
            .lines()
            .filter(|row| !row.trim().is_empty())
            .map(|row| {
                let (form, letters) = row.split_once('\t').unwrap();
                (hex(form), letters.split(' ').map(hex).collect())
            })
            .collect();
        assert_eq!(rows.len(), PRESENTATION_FORMS.len());
        for ((form, letters), (table_form, table_letters)) in rows.iter().zip(PRESENTATION_FORMS) {
            assert_eq!(form, table_form);
            assert_eq!(letters, table_letters);
        }
    }

    #[test]
    fn fold_is_idempotent() {
        let samples = [
            "\u{FEDB}\u{FE98}\u{FE8E}\u{FE91}",
            "\u{FEFB}\u{FDF2}\u{FDFA}\u{FE70}",
            "كِتـابخانه‌سی ۱۲۹۳ 1293",
            "\u{0627}\u{0654}\u{0648}\u{0654}خانه\u{0654} \u{0654}",
        ];
        for s in samples {
            let once = fold_presentation_forms(s);
            assert_eq!(fold_presentation_forms(&once), once);
            let key = key_form(s);
            assert_eq!(key_form(&key), key);
            let eval = eval_normalize(s);
            assert_eq!(eval_normalize(&eval), eval);
        }
        for cp in (0xFB50..=0xFDFF).chain(0xFE70..=0xFEFF) {
            let Some(c) = char::from_u32(cp) else {
                continue;
            };
            let once = fold_presentation_forms(&c.to_string());
            assert_eq!(fold_presentation_forms(&once), once, "U+{cp:04X}");
        }
    }

    #[test]
    fn eval_normalize_keys_each_word_and_collapses_space() {
        assert_eq!(eval_normalize("  كِتاب\n\tبيوك  ۱۲ "), "کتاب بیوک ١٢");
        assert_eq!(eval_normalize("\u{064E} كتاب"), "کتاب");
        assert_eq!(eval_normalize(""), "");
    }

    #[test]
    fn latin_circumflex_folds_both_cases() {
        assert_eq!(fold_latin_circumflex("kâtib îmân Ûmûr"), "katib iman Umur");
        assert_eq!(fold_latin_circumflex("ÂÎÛ âîû"), "AIU aiu");
        assert_eq!(fold_latin_circumflex("şeyhülislâm ğ ö"), "şeyhülislam ğ ö");
    }
}
