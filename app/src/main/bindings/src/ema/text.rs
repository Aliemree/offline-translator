//! EMA Lightning's text front end and chunker, as `ema_lightning.frontend.Frontend.alphabet` and
//! `ema_lightning.chunker.chunk` of release 1.3.0 compute them. The app's Turkish speech normaliser
//! has already spelled numbers and abbreviations out, so normalizer-tr is not needed.

use unicode_normalization::UnicodeNormalization;

/// The model's alphabet (`ema.pt` "vocab"), from id 2 on: id 0 is padding, id 1 an unknown letter.
pub(crate) const VOCAB: &str = " !\"%&'(),-./:;?abcdefghijklmnopqrstuvwxyzçöüğış";
const TURKISH: &str = "çğıöşüÇĞİÖŞÜ";
const LETTERS_PER_SECOND: f64 = 18.0;
const MAX_SECONDS: f64 = 10.0;
const MAX_LETTERS: usize = 250;
/// Silence after a piece cut at a sentence end, and at a clause mark or a space.
pub(crate) const SENTENCE_PAUSE: f32 = 0.25;
pub(crate) const CLAUSE_PAUSE: f32 = 0.12;

/// Written text to the model's alphabet: typography folded, lowercased the Turkish way, accents
/// of non-Turkish letters dropped, anything else outside the alphabet a space, spaces collapsed.
pub(crate) fn alphabet(raw: &str) -> String {
    let mut typo = String::with_capacity(raw.len());
    for c in raw.nfc() {
        match c {
            '’' | '‘' | 'ʼ' | '´' | '`' => typo.push('\''),
            '“' | '”' | '„' | '«' | '»' => typo.push('"'),
            '–' | '—' | '−' => typo.push('-'),
            '…' => typo.push_str("..."),
            'İ' => typo.push('i'),
            'I' => typo.push('ı'),
            other => typo.push(other),
        }
    }
    let lowered = typo.to_lowercase();
    let mut out = String::with_capacity(lowered.len());
    for c in lowered.chars() {
        let folded: String = if TURKISH.contains(c) {
            c.to_string()
        } else {
            c.to_string()
                .nfkd()
                .filter(|d| !unicode_normalization::char::is_combining_mark(*d))
                .collect()
        };
        if !folded.is_empty() && folded.chars().all(|d| VOCAB.contains(d)) {
            out.push_str(&folded);
        } else {
            out.push(' ');
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Model text to ids; a letter outside the alphabet reads as unknown (id 1).
pub(crate) fn encode(text: &str) -> Vec<i32> {
    text.chars()
        .map(|c| {
            VOCAB
                .chars()
                .position(|v| v == c)
                .map_or(1, |p| p as i32 + 2)
        })
        .collect()
}

/// The word of every letter and the first letter of that word: a word starts at a letter that
/// is not a space and follows a space; the spaces after a word belong to it.
pub(crate) fn words(text: &str) -> (Vec<i32>, Vec<i32>) {
    let chars: Vec<char> = text.chars().collect();
    let mut starts: Vec<usize> = (0..chars.len())
        .filter(|&i| chars[i] != ' ' && (i == 0 || chars[i - 1] == ' '))
        .collect();
    if starts.is_empty() {
        starts.push(0);
    }
    let mut bounds = vec![0];
    bounds.extend_from_slice(&starts[1..]);
    bounds.push(chars.len());
    let (mut cw, mut ws) = (
        Vec::with_capacity(chars.len()),
        Vec::with_capacity(chars.len()),
    );
    for (w, pair) in bounds.windows(2).enumerate() {
        for _ in pair[0]..pair[1] {
            cw.push(w as i32);
            ws.push(pair[0] as i32);
        }
    }
    (cw, ws)
}

/// End of the last match of a cut rule in `chars[..=limit]`, where a space must follow it.
fn last_cut(chars: &[char], limit: usize, rule: usize) -> Option<usize> {
    let mut best = None;
    let end = chars.len().min(limit + 1);
    let mut i = 0;
    while i < end {
        let matched_end = match rule {
            // [.!?]+["')]* followed by a space
            0 if matches!(chars[i], '.' | '!' | '?') => {
                let mut j = i;
                while j < end && matches!(chars[j], '.' | '!' | '?') {
                    j += 1;
                }
                while j < end && matches!(chars[j], '"' | '\'' | ')') {
                    j += 1;
                }
                (j < end && chars[j] == ' ').then_some(j)
            }
            // [,;:] followed by a space
            1 if matches!(chars[i], ',' | ';' | ':') => {
                (i + 1 < end && chars[i + 1] == ' ').then_some(i + 1)
            }
            // any non-space followed by a space
            2 if chars[i] != ' ' => (i + 1 < end && chars[i + 1] == ' ').then_some(i + 1),
            _ => None,
        };
        if let Some(j) = matched_end {
            best = Some(j);
            if rule == 0 {
                i = j;
                continue;
            }
        }
        i += 1;
    }
    best
}

/// Ends a piece on a sentence end, as the model was trained.
fn finish(piece: &str) -> String {
    let core = piece.trim_end_matches(['"', '\'', ')']);
    if core.ends_with(['.', '!', '?']) {
        return piece.to_string();
    }
    format!("{}.", piece.trim_end_matches([',', ';', ':', '-', ' ']))
}

/// Model text to pieces of at most about ten seconds, each with the silence after it in seconds;
/// the last piece has none.
pub(crate) fn chunk(text: &str, speed: f32) -> Vec<(String, f32)> {
    let limit = (MAX_LETTERS as f64).min(LETTERS_PER_SECOND * MAX_SECONDS * speed as f64) as usize;
    let mut pieces = Vec::new();
    let mut rest: Vec<char> = text.trim().chars().collect();
    while !rest.is_empty() {
        let (mut cut, mut pause) = (rest.len(), 0.0);
        if rest.len() > limit {
            cut = limit;
            for (rule, gap) in [(0, SENTENCE_PAUSE), (1, CLAUSE_PAUSE), (2, CLAUSE_PAUSE)] {
                if let Some(end) = last_cut(&rest, limit, rule) {
                    cut = end;
                    pause = gap;
                    break;
                }
            }
        }
        let piece: String = rest[..cut].iter().collect::<String>().trim().to_string();
        rest = rest[cut..]
            .iter()
            .collect::<String>()
            .trim()
            .chars()
            .collect();
        if piece.chars().any(char::is_alphabetic) {
            pieces.push((finish(&piece), pause));
        }
    }
    if let Some(last) = pieces.last_mut() {
        last.1 = 0.0;
    }
    pieces
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn alphabet_folds_like_the_package() {
        assert_eq!(
            alphabet("Işığı “Camekân” – İstanbul’da…"),
            "ışığı \"camekan\" - istanbul'da..."
        );
        assert_eq!(alphabet("Saat 15:30, €5"), "saat : ,");
        assert_eq!(alphabet("Çöğüşı ÇÖĞÜŞ"), "çöğüşı çöğüş");
    }

    #[test]
    fn encodes_unknown_letters_as_one() {
        assert_eq!(encode(" a"), vec![2, 17]);
        assert_eq!(encode("ş"), vec![48]);
        assert_eq!(encode("é"), vec![1]);
    }

    #[test]
    fn spaces_belong_to_the_word_before_them() {
        let (cw, ws) = words("ab cd e");
        assert_eq!(cw, vec![0, 0, 0, 1, 1, 1, 2]);
        assert_eq!(ws, vec![0, 0, 0, 3, 3, 3, 6]);
    }

    #[test]
    fn short_text_is_one_piece_ending_on_a_sentence_end() {
        assert_eq!(chunk("evet", 1.0), vec![("evet.".to_string(), 0.0)]);
        assert_eq!(
            chunk("merhaba, dünya.", 1.0),
            vec![("merhaba, dünya.".to_string(), 0.0)]
        );
    }

    #[test]
    fn long_text_is_cut_at_the_last_clause_mark_in_the_window() {
        let clause = "bu uzun bir yan cümle ve okunması biraz zaman alıyor";
        let text = [clause; 6].join(", ");
        let three = [clause; 3].join(", ");
        assert_eq!(
            chunk(&text, 1.0),
            vec![
                (format!("{three}."), CLAUSE_PAUSE),
                (format!("{three}."), 0.0)
            ]
        );
    }

    #[test]
    fn sentence_ends_are_preferred_over_clause_marks() {
        let sentence = "bu cümle burada biter ve yeni bir cümle başlar hemen ardından";
        let text = format!("{sentence}. {sentence}, {sentence}, {sentence}");
        let pieces = chunk(&text, 1.0);
        assert_eq!(pieces[0], (format!("{sentence}."), SENTENCE_PAUSE));
    }
}
