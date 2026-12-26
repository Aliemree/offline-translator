//! Turkish word list for handwriting recognition: an `fst` set of folded word
//! forms, read from an optional pack the user downloads.
//!
//! Every key in the set is folded with [`list_key`]: the recognizer's own
//! word fold ([`fold_word`]: edge punctuation removed, `I` → `ı`, `İ` → `i`,
//! then lower case) followed by the circumflex fold `â` → `a`, `î` → `i`,
//! `û` → `u`. A lookup folds its word the same way, so a word matches its
//! list form in any letter case and with or without a circumflex (`kâğıt`,
//! `kağıt`), which older hands write and the dictionary mostly omits.
//!
//! The list only gives evidence: a found word raises a word's confidence and
//! a missing one lowers it (see `word_level`). It never changes the text.

use std::sync::Arc;

use fst::{Set, SetBuilder};

use super::ScanError;
use super::handwriting::fold_word;

/// Letters the recognizer often reads as their Turkish pair, in both
/// directions. Keys are folded, so only lower case letters appear.
const TOGGLE_PAIRS: [(char, char); 6] = [
    ('ı', 'i'),
    ('s', 'ş'),
    ('c', 'ç'),
    ('g', 'ğ'),
    ('o', 'ö'),
    ('u', 'ü'),
];

/// Most variants [`WordList::present_toggles`] looks up for one word. A word
/// with twelve swappable letters has 4095 variants; longer words are cut at
/// this bound, fewest swaps first, so the closest forms are always checked.
const MAX_TOGGLE_LOOKUPS: usize = 4096;

/// A read-only Turkish word list held in memory.
#[derive(uniffi::Object)]
pub struct WordList {
    set: Set<Vec<u8>>,
}

#[uniffi::export]
impl WordList {
    /// Reads the list at `path` into memory. A file that is not a complete
    /// `fst` set (wrong format, cut short, checksum mismatch) is rejected
    /// with `InvalidInput`, so a damaged download never answers lookups.
    #[uniffi::constructor]
    pub fn open(path: String) -> Result<Arc<Self>, ScanError> {
        let bytes = std::fs::read(&path).map_err(ScanError::io)?;
        let set = Set::new(bytes).map_err(|_| ScanError::invalid("not a word list"))?;
        set.as_fst()
            .verify()
            .map_err(|_| ScanError::invalid("word list checksum"))?;
        Ok(Arc::new(Self { set }))
    }

    /// True when the folded `word` is in the list. A word without any letter
    /// or digit after folding is never in it.
    pub fn contains(&self, word: String) -> bool {
        self.contains_folded(&fold_word(&word))
    }

    /// Forms of the folded `word` with one or more letters swapped for their
    /// Turkish pair (ı↔i, s↔ş, c↔ç, g↔ğ, o↔ö, u↔ü) that the list holds, at
    /// most `max`. Forms with fewer swaps come first, and among equal counts
    /// the earlier swapped positions first. The word itself is not returned.
    /// A circumflex the word carries (`kâgıt`) stays on its vowel in every
    /// returned form (`kâğıt`), so a pick changes only the swapped letters.
    pub fn present_toggles(&self, word: String, max: u32) -> Vec<String> {
        let folded = fold_word(&word);
        let key = fold_circumflex(&folded);
        let marks = circumflex_marks(&folded);
        let limit = max as usize;
        let mut found = Vec::new();
        if limit == 0 {
            return found;
        }
        for variant in toggle_variants(&key, MAX_TOGGLE_LOOKUPS) {
            if self.set.contains(variant.as_bytes()) {
                found.push(restore_circumflex(&variant, &marks));
                if found.len() >= limit {
                    break;
                }
            }
        }
        found
    }

    /// Number of word forms in the list.
    pub fn len(&self) -> u64 {
        self.set.len() as u64
    }

    /// True when the list holds no word form.
    pub fn is_empty(&self) -> bool {
        self.set.is_empty()
    }
}

impl WordList {
    /// Lookup of a key that is already folded with [`fold_word`]; the
    /// circumflex fold of [`list_key`] is applied here.
    pub(crate) fn contains_folded(&self, key: &str) -> bool {
        let key = fold_circumflex(key);
        !key.is_empty() && self.set.contains(key.as_bytes())
    }
}

/// The key a word has in the list: [`fold_word`], then `â` → `a`, `î` → `i`,
/// `û` → `u` (a decomposed circumflex, U+0302, is dropped).
pub(crate) fn list_key(word: &str) -> String {
    fold_circumflex(&fold_word(word))
}

/// `key` with the Turkish circumflex vowels replaced by their plain letter.
pub(crate) fn fold_circumflex(key: &str) -> String {
    key.chars()
        .filter_map(|c| match c {
            'â' => Some('a'),
            'î' => Some('i'),
            'û' => Some('u'),
            '\u{0302}' => None,
            other => Some(other),
        })
        .collect()
}

/// For each letter of `fold_circumflex(folded)`, whether `folded` writes it
/// with a circumflex, precomposed (`â`) or as a following U+0302.
fn circumflex_marks(folded: &str) -> Vec<bool> {
    let mut marks: Vec<bool> = Vec::with_capacity(folded.len());
    for c in folded.chars() {
        match c {
            'â' | 'î' | 'û' => marks.push(true),
            '\u{0302}' => {
                if let Some(last) = marks.last_mut() {
                    *last = true;
                }
            }
            _ => marks.push(false),
        }
    }
    marks
}

/// `key` with the circumflex put back on each plain `a`, `i` or `u` that
/// `marks` flags; a letter swapped to another one (`u` → `ü`) stays as it is.
fn restore_circumflex(key: &str, marks: &[bool]) -> String {
    key.chars()
        .enumerate()
        .map(|(i, c)| match (marks.get(i).copied().unwrap_or(false), c) {
            (true, 'a') => 'â',
            (true, 'i') => 'î',
            (true, 'u') => 'û',
            (_, other) => other,
        })
        .collect()
}

/// Builds the bytes of a word list from `words`: each word folded with
/// [`list_key`], empty keys dropped, keys sorted by their UTF-8 bytes and
/// kept once. The word list pack and the tests build their lists here, so a
/// list key and a lookup key always come from the same fold.
pub fn build_word_list<I, S>(words: I) -> Result<Vec<u8>, ScanError>
where
    I: IntoIterator<Item = S>,
    S: AsRef<str>,
{
    let mut keys: Vec<String> = words
        .into_iter()
        .map(|w| list_key(w.as_ref()))
        .filter(|k| !k.is_empty())
        .collect();
    keys.sort_unstable();
    keys.dedup();
    let mut builder = SetBuilder::memory();
    for key in &keys {
        builder
            .insert(key)
            .map_err(|_| ScanError::invalid("word list build"))?;
    }
    builder
        .into_inner()
        .map_err(|_| ScanError::invalid("word list build"))
}

/// The pair of `c` in [`TOGGLE_PAIRS`], if it has one.
fn toggle_of(c: char) -> Option<char> {
    TOGGLE_PAIRS.iter().find_map(|&(a, b)| {
        if c == a {
            Some(b)
        } else if c == b {
            Some(a)
        } else {
            None
        }
    })
}

/// Variants of `key` with 1, 2, … swapped letters, at most `limit`, in the
/// order [`WordList::present_toggles`] documents.
fn toggle_variants(key: &str, limit: usize) -> Vec<String> {
    let chars: Vec<char> = key.chars().collect();
    let positions: Vec<usize> = (0..chars.len())
        .filter(|&i| toggle_of(chars[i]).is_some())
        .collect();
    let n = positions.len();
    let mut out = Vec::new();
    for count in 1..=n {
        let mut chosen: Vec<usize> = (0..count).collect();
        loop {
            let mut variant = chars.clone();
            for &i in &chosen {
                let p = positions[i];
                variant[p] = toggle_of(chars[p]).unwrap_or(chars[p]);
            }
            out.push(variant.into_iter().collect());
            if out.len() >= limit {
                return out;
            }
            if !next_combination(&mut chosen, n) {
                break;
            }
        }
    }
    out
}

/// Advances `chosen`, a sorted pick of indices below `n`, to the next pick in
/// lexicographic order; false after the last.
fn next_combination(chosen: &mut [usize], n: usize) -> bool {
    let k = chosen.len();
    let mut i = k;
    while i > 0 && chosen[i - 1] == n - k + i - 1 {
        i -= 1;
    }
    if i == 0 {
        return false;
    }
    chosen[i - 1] += 1;
    for j in i..k {
        chosen[j] = chosen[j - 1] + 1;
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    fn list_of(words: &[&str]) -> Arc<WordList> {
        static NEXT: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let n = NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!("wordlist-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join(format!("{n}.fst"));
        std::fs::write(&path, build_word_list(words.iter()).unwrap()).unwrap();
        let list = WordList::open(path.to_string_lossy().into_owned()).unwrap();
        std::fs::remove_file(&path).ok();
        list
    }

    #[test]
    fn word_list_lookup_folds_turkish_case() {
        let list = list_of(&["İstanbul", "kitaplar"]);
        assert!(list.contains("İSTANBUL".to_string()));
        assert!(list.contains("istanbul".to_string()));
        assert!(list.contains("İstanbul,".to_string()));
        assert!(!list.contains("ıstanbul".to_string()));
        assert!(!list.contains("ISTANBUL".to_string()));
        assert!(list.contains("KİTAPLAR".to_string()));
        assert!(!list.contains("".to_string()));
        assert!(!list.contains("…".to_string()));
        assert_eq!(list.len(), 2);
        assert!(!list.is_empty());
    }

    #[test]
    fn present_toggles_only_returns_listed_forms() {
        let list = list_of(&["çarş", "çarşı", "kars", "cars"]);
        assert_eq!(list.present_toggles("cars".to_string(), 8), vec!["çarş"]);
        assert_eq!(list.present_toggles("carsi".to_string(), 8), vec!["çarşı"]);
        // A capital I folds to ı: "CARSI" is "carsı", one swap closer to "çarşı".
        assert_eq!(list.present_toggles("CARSI".to_string(), 8), vec!["çarşı"]);
        assert_eq!(
            list.present_toggles("kars".to_string(), 8),
            Vec::<String>::new()
        );
        assert_eq!(
            list.present_toggles("cars".to_string(), 0),
            Vec::<String>::new()
        );
        assert_eq!(
            list.present_toggles("xyz".to_string(), 8),
            Vec::<String>::new()
        );
    }

    #[test]
    fn present_toggles_keep_the_circumflex_of_the_word() {
        let list = list_of(&["kağıt", "hala"]);
        assert_eq!(list.present_toggles("kâgıt".to_string(), 8), vec!["kâğıt"]);
        assert_eq!(
            list.present_toggles("ka\u{0302}gıt".to_string(), 8),
            vec!["kâğıt"]
        );
        assert_eq!(list.present_toggles("kagıt".to_string(), 8), vec!["kağıt"]);
        assert_eq!(
            list.present_toggles("hâlâ".to_string(), 8),
            Vec::<String>::new()
        );
    }

    #[test]
    fn present_toggles_orders_fewer_swaps_first_and_caps_at_max() {
        let list = list_of(&["çarş", "carş", "çars"]);
        assert_eq!(
            list.present_toggles("cars".to_string(), 8),
            vec!["çars", "carş", "çarş"]
        );
        assert_eq!(
            list.present_toggles("cars".to_string(), 2),
            vec!["çars", "carş"]
        );
    }

    #[test]
    fn toggle_variants_match_the_kotlin_order() {
        assert_eq!(toggle_variants("su", 10), vec!["şu", "sü", "şü"]);
        assert_eq!(toggle_variants("abc", 10), vec!["abç"]);
        assert!(toggle_variants("xyz", 10).is_empty());
        let many = toggle_variants("sssssssssssssss", MAX_TOGGLE_LOOKUPS);
        assert_eq!(many.len(), MAX_TOGGLE_LOOKUPS);
        assert_eq!(many[0], "şssssssssssssss");
    }

    #[test]
    fn open_rejects_non_fst() {
        let dir = std::env::temp_dir().join(format!("wordlist-bad-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let text = dir.join("text.fst");
        std::fs::write(&text, b"evlerimizden\ngittik\n").unwrap();
        assert!(matches!(
            WordList::open(text.to_string_lossy().into_owned()),
            Err(ScanError::InvalidInput { .. })
        ));
        let mut cut = build_word_list(["evlerimizden", "gittik", "kitaplar"]).unwrap();
        let last = cut.len() - 1;
        cut[last - 5] ^= 0x55;
        let damaged = dir.join("damaged.fst");
        std::fs::write(&damaged, &cut).unwrap();
        assert!(matches!(
            WordList::open(damaged.to_string_lossy().into_owned()),
            Err(ScanError::InvalidInput { .. })
        ));
        assert!(matches!(
            WordList::open(dir.join("missing.fst").to_string_lossy().into_owned()),
            Err(ScanError::Io { .. })
        ));
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn circumflex_spellings_match_plain_list_forms() {
        let list = list_of(&["kağıt", "hala", "evladım", "kâbusu"]);
        assert!(list.contains("kâğıt".to_string()));
        assert!(list.contains("KÂĞIT".to_string()));
        assert!(list.contains("ka\u{0302}ğıt".to_string()));
        assert!(list.contains("hâlâ".to_string()));
        assert!(list.contains("evlâdım".to_string()));
        assert!(list.contains("kabusu".to_string()));
        assert!(list.contains("kâbusu".to_string()));
        // The suggestion keeps the writer's circumflex and only swaps g → ğ.
        assert_eq!(list.present_toggles("kâgıt".to_string(), 4), vec!["kâğıt"]);
    }

    #[test]
    fn build_folds_sorts_and_dedups() {
        let bytes = build_word_list(["Irmak", "ırmak", "İnci", "", "...", "ağaç"]).unwrap();
        let set = Set::new(bytes).unwrap();
        let keys: Vec<String> = set.stream().into_strs().unwrap();
        assert_eq!(keys, vec!["ağaç", "inci", "ırmak"]);
    }
}
