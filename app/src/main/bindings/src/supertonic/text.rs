//! The text front end of the official `py/helper.py`: `UnicodeProcessor._preprocess_text` for
//! Turkish, the `unicode_indexer` lookup and `chunk_text`, plus a cut at clause marks for a single
//! sentence longer than a chunk, which the helper would pass to the model whole.

use unicode_normalization::UnicodeNormalization;

/// Longest chunk, in characters (`max_len` of the helper for every language but Korean and
/// Japanese).
pub(crate) const MAX_CHARS: usize = 300;
/// Silence between chunks cut at a sentence end: the helper's `silence_duration`.
pub(crate) const SENTENCE_PAUSE: f32 = 0.3;
/// Silence between chunks cut at a clause mark: the app's clause pause.
pub(crate) const CLAUSE_PAUSE: f32 = 0.2;

const LANG: &str = "tr";

/// Abbreviations the helper does not end a sentence after.
const ABBREVIATIONS: [&str; 19] = [
    "Mr.", "Mrs.", "Ms.", "Dr.", "Prof.", "Sr.", "Jr.", "Ph.D.", "etc.", "e.g.", "i.e.", "vs.",
    "Inc.", "Ltd.", "Co.", "Corp.", "St.", "Ave.", "Blvd.",
];

/// A chunk of text the model reads in one go and the silence after it, in seconds.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Piece {
    pub text: String,
    pub pause: f32,
}

fn is_emoji(c: char) -> bool {
    matches!(c as u32,
        0x1F600..=0x1F64F
        | 0x1F300..=0x1F5FF
        | 0x1F680..=0x1F6FF
        | 0x1F700..=0x1F77F
        | 0x1F780..=0x1F7FF
        | 0x1F800..=0x1F8FF
        | 0x1F900..=0x1F9FF
        | 0x1FA00..=0x1FA6F
        | 0x1FA70..=0x1FAFF
        | 0x2600..=0x26FF
        | 0x2700..=0x27BF
        | 0x1F1E6..=0x1F1FF)
}

/// `_preprocess_text(text, "tr")`: NFKD, symbol replacements, punctuation spacing, single spaces,
/// a final period when the text ends without punctuation, and the language tags.
pub(crate) fn preprocess(text: &str) -> String {
    let mut s = String::with_capacity(text.len() + 10);
    for c in text.nfkd() {
        match c {
            c if is_emoji(c) => {}
            '\u{2013}' | '\u{2011}' | '\u{2014}' => s.push('-'),
            '_' | '[' | ']' | '|' | '/' | '#' | '\u{2192}' | '\u{2190}' => s.push(' '),
            '\u{201c}' | '\u{201d}' => s.push('"'),
            '\u{2018}' | '\u{2019}' | '\u{00b4}' | '`' => s.push('\''),
            '\u{2665}' | '\u{2606}' | '\u{2661}' | '\u{00a9}' | '\\' => {}
            c => s.push(c),
        }
    }
    let s = s
        .replace('@', " at ")
        .replace("e.g.,", "for example, ")
        .replace("i.e.,", "that is, ");
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        if matches!(c, ',' | '.' | '!' | '?' | ';' | ':' | '\'') && out.ends_with(' ') {
            out.pop();
        }
        if (c == '"' || c == '\'') && out.ends_with(c) {
            continue;
        }
        out.push(c);
    }
    let mut text = out.split_whitespace().collect::<Vec<_>>().join(" ");
    let closed = text.chars().last().is_some_and(|c| {
        matches!(
            c,
            '.' | '!'
                | '?'
                | ';'
                | ':'
                | ','
                | '\''
                | '"'
                | ')'
                | ']'
                | '}'
                | '\u{2026}'
                | '\u{3002}'
                | '\u{300d}'
                | '\u{300f}'
                | '\u{3011}'
                | '\u{3009}'
                | '\u{300b}'
                | '\u{203a}'
                | '\u{00bb}'
        )
    });
    if !closed {
        text.push('.');
    }
    format!("<{LANG}>{text}</{LANG}>")
}

/// The model's token ids of `text` (preprocessed here): each character's entry in the pack's
/// `unicode_indexer`. A character the model has no token for is left out.
pub(crate) fn ids(indexer: &[i64], text: &str) -> Vec<i32> {
    preprocess(text)
        .chars()
        .filter_map(|c| indexer.get(c as usize).copied())
        .filter_map(|id| i32::try_from(id).ok().filter(|id| *id >= 0))
        .collect()
}

/// Whether the sentence mark at byte `end` (exclusive) of `text` ends a sentence: not after one of
/// [`ABBREVIATIONS`] or a single capital letter such as an initial.
fn ends_sentence(text: &str, end: usize) -> bool {
    let head = &text[..end];
    if ABBREVIATIONS.iter().any(|a| head.ends_with(a)) {
        return false;
    }
    let mut back = head.chars().rev();
    let (Some('.'), Some(letter)) = (back.next(), back.next()) else {
        return true;
    };
    let initial = letter.is_ascii_uppercase() && back.next().is_none_or(|c| !c.is_alphanumeric());
    !initial
}

/// `text` cut after every mark in `marks` that whitespace follows and `keep` allows, each part
/// trimmed and non-empty.
fn cut(text: &str, marks: &[char], keep: impl Fn(&str, usize) -> bool) -> Vec<String> {
    let mut parts = Vec::new();
    let mut start = 0;
    let mut it = text.char_indices().peekable();
    while let Some((i, c)) = it.next() {
        let end = i + c.len_utf8();
        if marks.contains(&c)
            && it.peek().is_some_and(|(_, n)| n.is_whitespace())
            && keep(text, end)
        {
            parts.push(text[start..end].trim().to_string());
            start = end;
        }
    }
    parts.push(text[start..].trim().to_string());
    parts.retain(|p| !p.is_empty());
    parts
}

/// `parts` joined with spaces into groups of at most [`MAX_CHARS`] characters; a part longer than
/// that stays a group of its own.
fn group(parts: Vec<String>) -> Vec<String> {
    let mut groups = Vec::new();
    let mut current = String::new();
    for part in parts {
        let len = current.chars().count() + part.chars().count() + 1;
        if !current.is_empty() && len > MAX_CHARS {
            groups.push(std::mem::take(&mut current));
        }
        if !current.is_empty() {
            current.push(' ');
        }
        current.push_str(&part);
    }
    if !current.is_empty() {
        groups.push(current);
    }
    groups
}

/// The chunks `text` is read in, as the helper's `chunk_text` makes them: paragraphs, then
/// sentences grouped up to [`MAX_CHARS`] characters with [`SENTENCE_PAUSE`] between them. A group
/// still longer than that is cut at commas, semicolons and colons, with [`CLAUSE_PAUSE`]
/// between the parts. The last chunk has no pause; the app adds the pause after a sentence. Text
/// without a letter or digit has no chunks.
pub(crate) fn pieces(text: &str) -> Vec<Piece> {
    if !text.chars().any(char::is_alphanumeric) {
        return Vec::new();
    }
    let mut out: Vec<Piece> = Vec::new();
    for paragraph in text.split("\n\n").map(str::trim).filter(|p| !p.is_empty()) {
        for sentences in group(cut(paragraph, &['.', '!', '?'], ends_sentence)) {
            let clauses = if sentences.chars().count() > MAX_CHARS {
                group(cut(&sentences, &[',', ';', ':'], |_, _| true))
            } else {
                vec![sentences]
            };
            let last = clauses.len() - 1;
            for (k, clause) in clauses.into_iter().enumerate() {
                let pause = if k < last {
                    CLAUSE_PAUSE
                } else {
                    SENTENCE_PAUSE
                };
                out.push(Piece {
                    text: clause,
                    pause,
                });
            }
        }
    }
    out.retain(|p| p.text.chars().any(char::is_alphanumeric));
    if let Some(last) = out.last_mut() {
        last.pause = 0.0;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preprocess_follows_the_helper() {
        assert_eq!(preprocess("Merhaba"), "<tr>Merhaba.</tr>");
        assert_eq!(
            preprocess("  “Evet” , dedi   — yarın ? "),
            "<tr>\"Evet\", dedi - yarın?</tr>"
        );
        assert_eq!(preprocess("a/b #c"), "<tr>a b c.</tr>");
        assert_eq!(preprocess("Haydi''"), "<tr>Haydi'</tr>");
        // NFKD: the model reads Turkish letters as a base letter and a combining mark.
        assert_eq!(preprocess("ş"), "<tr>s\u{327}.</tr>");
        assert_eq!(preprocess("İ ı"), "<tr>I\u{307} ı.</tr>");
    }

    #[test]
    fn ids_look_up_every_character_and_skip_unknown_ones() {
        let mut indexer = vec![-1i64; 0x400];
        for (i, c) in "<tr/>a.".chars().enumerate() {
            indexer[c as usize] = i as i64 + 1;
        }
        // "<tr>a.</tr>" with 'b' unknown.
        assert_eq!(ids(&indexer, "ab"), vec![1, 2, 3, 5, 6, 7, 1, 4, 2, 3, 5]);
    }

    #[test]
    fn a_short_text_is_one_piece_without_pause() {
        let p = pieces("Bu kitabı ne zaman okuyacaksın, yarın mı?");
        assert_eq!(
            p,
            vec![Piece {
                text: "Bu kitabı ne zaman okuyacaksın, yarın mı?".into(),
                pause: 0.0
            }]
        );
        assert!(pieces(" ... ").is_empty());
    }

    #[test]
    fn sentences_group_up_to_the_limit_and_initials_do_not_cut() {
        let s = "A. Bey geldi. ".repeat(30);
        let p = pieces(&s);
        assert!(p.len() > 1);
        assert!(p.iter().all(|x| x.text.chars().count() <= MAX_CHARS));
        assert!(p.iter().all(|x| x.text.starts_with("A. Bey")));
        assert!(p[..p.len() - 1].iter().all(|x| x.pause == SENTENCE_PAUSE));
        assert_eq!(p.last().unwrap().pause, 0.0);
    }

    #[test]
    fn a_long_sentence_is_cut_at_clause_marks() {
        let s = format!("{}son.", "uzun bir cümle parçası, ".repeat(20));
        let p = pieces(&s);
        assert!(p.len() > 1);
        assert!(p.iter().all(|x| x.text.chars().count() <= MAX_CHARS));
        assert!(p[..p.len() - 1].iter().all(|x| x.pause == CLAUSE_PAUSE));
        assert!(p[0].text.ends_with(','));
        // A number such as "3,5" has no space after its comma and is never cut.
        assert_eq!(
            cut("3,5 milyon, kişi", &[','], |_, _| true),
            vec!["3,5 milyon,", "kişi"]
        );
    }
}
