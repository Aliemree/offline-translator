//! Antalia-2 Mini text front end: the model reads lowercase Turkish characters, not phonemes.
//!
//! The app's Turkish speech normaliser has already spelled out numbers, dates and
//! abbreviations, so what is left is the package's last pass (`antalia_mini.text.
//! clean_model_text` over `turkish_lower`): Turkish lowercasing, quote and dash variants
//! folded, every character outside the symbol table turned into a space, spaces collapsed.
//! The chunking is `antalia_mini.api.split_model_text`.

use unicode_normalization::UnicodeNormalization;

/// Symbol table of release 1.0.1 (`config.json` "symbols"): pad, BOS, EOS, punctuation,
/// letters. An id is the position in this list.
pub(crate) const SYMBOLS: &str = " .,?!'-:;abcçdefgğhıijklmnoöpqrsştuüvwxyzâîû";
/// Ids of the three special symbols before [`SYMBOLS`].
pub(crate) const BOS: i64 = 1;
pub(crate) const EOS: i64 = 2;
/// Id of the space.
pub(crate) const SPACE: i64 = 3;

/// Longest chunk the model is given, in characters (about 18 s of speech).
const MAX_CHUNK_CHARS: usize = 300;
/// The first chunk packs only this many characters, so playback starts after the first sentence.
const FIRST_CHUNK_CHARS: usize = 80;

/// Raw (already spelled-out) text to the exact character string the model reads.
pub(crate) fn model_text(raw: &str) -> String {
    let lowered: String = raw
        .nfc()
        .map(|c| match c {
            'I' => 'ı',
            'İ' => 'i',
            other => other,
        })
        .collect::<String>()
        .to_lowercase();
    let mut cleaned = String::with_capacity(lowered.len());
    for c in lowered.chars() {
        let folded = match c {
            '’' | '‘' | '`' | '´' => '\'',
            '–' | '—' => '-',
            '…' => '.',
            other => other,
        };
        cleaned.push(if SYMBOLS.contains(folded) {
            folded
        } else {
            ' '
        });
    }
    // Spaces before punctuation go, then runs of spaces collapse.
    let mut out = String::with_capacity(cleaned.len());
    for c in cleaned.chars() {
        if matches!(c, '.' | ',' | '?' | '!' | ':' | ';') {
            while out.ends_with(' ') {
                out.pop();
            }
        }
        if c == ' ' && (out.is_empty() || out.ends_with(' ')) {
            continue;
        }
        out.push(c);
    }
    out.trim_end().to_string()
}

/// Model text to ids with BOS and EOS; characters outside the table are dropped.
pub(crate) fn encode(text: &str) -> Vec<i64> {
    let mut ids = Vec::with_capacity(text.chars().count() + 2);
    ids.push(BOS);
    for c in text.chars() {
        if let Some(pos) = SYMBOLS.chars().position(|s| s == c) {
            ids.push(pos as i64 + 3);
        }
    }
    ids.push(EOS);
    ids
}

fn char_len(s: &str) -> usize {
    s.chars().count()
}

/// Greedily joins pieces into chunks of at most `max` characters; a longer piece is cut at
/// spaces, and a piece without spaces into `max`-character slices.
fn pack(pieces: &[String], max: usize, split_spaces: bool) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    for p in pieces {
        if char_len(p) > max {
            if !cur.is_empty() {
                out.push(std::mem::take(&mut cur));
            }
            if split_spaces && p.contains(' ') {
                let words: Vec<String> = p.split(' ').map(str::to_string).collect();
                out.extend(pack(&words, max, true));
            } else {
                let chars: Vec<char> = p.chars().collect();
                out.extend(chars.chunks(max).map(|c| c.iter().collect::<String>()));
            }
            continue;
        }
        if !cur.is_empty() && char_len(&cur) + 1 + char_len(p) > max {
            out.push(std::mem::replace(&mut cur, p.clone()));
        } else if cur.is_empty() {
            cur = p.clone();
        } else {
            cur.push(' ');
            cur.push_str(p);
        }
    }
    if !cur.is_empty() {
        out.push(cur);
    }
    out
}

/// Pieces of `text` cut after any of `marks` that whitespace follows, trimmed, empty ones dropped.
fn split_after(text: &str, marks: &[char]) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut chars = text.chars().peekable();
    while let Some(c) = chars.next() {
        cur.push(c);
        if marks.contains(&c) && chars.peek().is_some_and(|n| n.is_whitespace()) {
            while chars.peek().is_some_and(|n| n.is_whitespace()) {
                chars.next();
            }
            out.push(std::mem::take(&mut cur));
        }
    }
    out.push(cur);
    out.into_iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect()
}

/// Model text to the chunks synthesised one at a time: sentences packed up to
/// [`MAX_CHUNK_CHARS`], a longer sentence cut at clause marks and then at spaces, the first
/// chunk packed only up to [`FIRST_CHUNK_CHARS`] but always holding the first whole sentence.
/// Chunks without a letter are dropped.
pub(crate) fn split_model_text(text: &str) -> Vec<String> {
    let mut pieces = Vec::new();
    for s in split_after(text.trim(), &['.', '?', '!']) {
        if char_len(&s) > MAX_CHUNK_CHARS {
            pieces.extend(pack(
                &split_after(&s, &[',', ';', ':']),
                MAX_CHUNK_CHARS,
                true,
            ));
        } else {
            pieces.push(s);
        }
    }
    if pieces.is_empty() {
        return Vec::new();
    }
    let mut head = String::new();
    let mut used = 0;
    for p in &pieces {
        if !head.is_empty() && char_len(&head) + 1 + char_len(p) > FIRST_CHUNK_CHARS {
            break;
        }
        if !head.is_empty() {
            head.push(' ');
        }
        head.push_str(p);
        used += 1;
    }
    let mut chunks = vec![head];
    chunks.extend(pack(&pieces[used..], MAX_CHUNK_CHARS, true));
    chunks.retain(|c| c.chars().any(char::is_alphabetic));
    chunks
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lowers_turkish_and_cleans() {
        assert_eq!(
            model_text("Işığı  söndürdüğümüzde İstanbul’un ağaçları , düştü…"),
            "ışığı söndürdüğümüzde istanbul'un ağaçları, düştü."
        );
        assert_eq!(model_text("Saat 15:30 – “Evet” dedi"), "saat: - evet dedi");
        assert_eq!(model_text("Camekân"), "camekân");
    }

    #[test]
    fn decomposed_letters_are_composed_first() {
        assert_eq!(model_text("s\u{0327}ehir"), "şehir");
    }

    #[test]
    fn encodes_with_bos_and_eos() {
        assert_eq!(encode("a b."), vec![BOS, 12, SPACE, 13, 4, EOS]);
        assert_eq!(encode("€"), vec![BOS, EOS]);
    }

    #[test]
    fn short_sentences_share_the_first_chunk() {
        assert_eq!(
            split_model_text("evet. bu kitabı okudun mu? yarın gelirim."),
            vec!["evet. bu kitabı okudun mu? yarın gelirim."]
        );
    }

    #[test]
    fn long_sentence_is_cut_at_clauses_then_packed() {
        let clause = "bu uzun bir yan cümle ve okunması biraz zaman alıyor";
        let text = format!("{}.", [clause; 12].join(", "));
        let chunks = split_model_text(&text);
        assert!(chunks.len() > 1);
        assert!(chunks.iter().all(|c| c.chars().count() <= MAX_CHUNK_CHARS));
        assert_eq!(chunks.join(" "), text);
    }

    #[test]
    fn chunks_without_letters_are_dropped() {
        assert!(split_model_text(" . , ").is_empty());
    }
}
