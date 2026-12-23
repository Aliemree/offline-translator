//! eSpeak-ng's English dictionary, which every eSpeak-ng voice needs at run time.
//!
//! eSpeak-ng reads a character or letter that the voice's own dictionary does not name
//! (typographic quotes and dashes, symbols, letters of other alphabets such as `Ø`,
//! `Ł` or `Đ`) through its default English dictionary: `LookupLetter` and
//! `TranslateLetter` call `SetTranslator3("en")` and then `Lookup(translator3, ..)`
//! without checking whether `en_dict` loaded. When it did not, `translator3` is a fresh
//! allocation whose dictionary hash table was never written, and the lookup follows
//! whatever bytes the allocator left there, which crashes the process with SIGSEGV.
//! The catalog installs `en_dict` only with English voices, so a Turkish voice alone
//! hits this on ordinary book text. Writing `en_dict` before eSpeak-ng phonemizes keeps
//! every lookup on an initialised table.
//!
//! The same unchecked `SetTranslator3` call spells a Telugu letter with the Telugu
//! translator, the one alphabet eSpeak-ng assigns a language without switching whole
//! words to it. Without `te_dict` that crashes in the same way, so Telugu letters are
//! removed from text for which `te_dict` is not installed; eSpeak-ng could not read them.

use std::borrow::Cow;
use std::io;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, PoisonError};

/// File name eSpeak-ng opens for its English fallback inside `espeak-ng-data`.
const ENGLISH_DICTIONARY_NAME: &str = "en_dict";

/// The catalog's `tts-espeak-dict-en` file (168204 bytes, SHA-256
/// `1053f74a34af38abb6fbd64b7838dacbc655a687c48ce1bb663d364a127b05de`), byte-identical
/// to the dictionary compiled from the eSpeak-ng sources that piper-rs links. eSpeak-ng
/// data is GPL-3.0-or-later, as is this application.
const ENGLISH_DICTIONARY: &[u8] = include_bytes!("espeak/en_dict");

/// Serialises the check and the write, so concurrent first calls in this process neither race
/// on the staging file nor see a dictionary that another thread is still writing.
static WRITE_LOCK: Mutex<()> = Mutex::new(());

/// Distinguishes staging files of calls that cannot share the lock (other processes).
static STAGING_SEQUENCE: AtomicU64 = AtomicU64::new(0);

/// eSpeak-ng's dictionary hash table size, the first word of every `*_dict` file.
const HASH_TABLE_SIZE: u32 = 1024;

/// Makes sure `espeak_data_dir` (an `espeak-ng-data` directory) holds a usable English
/// dictionary. An existing `en_dict` that passes eSpeak-ng's own header checks, for example from
/// an installed English voice, is left as it is; a damaged one is replaced. The file is written
/// under a name unique to this call and renamed into place, so a reader sees either the old file
/// or the complete new one, and the result is checked again after the rename.
pub(crate) fn ensure_english_dictionary(espeak_data_dir: &Path) -> io::Result<()> {
    let _guard = WRITE_LOCK.lock().unwrap_or_else(PoisonError::into_inner);
    let target = espeak_data_dir.join(ENGLISH_DICTIONARY_NAME);
    if is_usable_dictionary(&target) {
        return Ok(());
    }
    let staging = espeak_data_dir.join(format!(
        ".{ENGLISH_DICTIONARY_NAME}.{}.{}.tmp",
        std::process::id(),
        STAGING_SEQUENCE.fetch_add(1, Ordering::Relaxed)
    ));
    let written = std::fs::write(&staging, ENGLISH_DICTIONARY)
        .and_then(|()| std::fs::rename(&staging, &target));
    if let Err(err) = written {
        let _ = std::fs::remove_file(&staging);
        return Err(err);
    }
    if is_usable_dictionary(&target) {
        Ok(())
    } else {
        Err(io::Error::other(format!(
            "{} is incomplete after writing",
            target.display()
        )))
    }
}

/// The checks eSpeak-ng's `LoadDictionary` makes before it builds the hash table: the file is
/// longer than the table plus two header words, starts with the table size, and its rules
/// offset lies inside the file.
fn is_usable_dictionary(path: &Path) -> bool {
    let Ok(bytes) = std::fs::read(path) else {
        return false;
    };
    let word = |index: usize| {
        bytes
            .get(index * 4..index * 4 + 4)
            .map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    };
    bytes.len() > HASH_TABLE_SIZE as usize + 8
        && word(0) == Some(HASH_TABLE_SIZE)
        && word(1).is_some_and(|rules| rules > 0 && (rules as usize) < bytes.len())
}

/// Telugu letters, spelled through the Telugu dictionary whatever the voice.
const TELUGU: std::ops::RangeInclusive<char> = '\u{0C00}'..='\u{0C7F}';

/// Returns `text` with the Telugu letters replaced by spaces when `espeak_data_dir`
/// has no `te_dict`; otherwise returns it borrowed and unchanged.
pub(crate) fn without_unreadable_letters<'a>(
    text: &'a str,
    espeak_data_dir: &Path,
) -> Cow<'a, str> {
    if !text.chars().any(|c| TELUGU.contains(&c)) || espeak_data_dir.join("te_dict").is_file() {
        return Cow::Borrowed(text);
    }
    Cow::Owned(
        text.chars()
            .map(|c| if TELUGU.contains(&c) { ' ' } else { c })
            .collect(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scratch_dir(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("espeak-data-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn bundled_dictionary_has_the_espeak_header() {
        // eSpeak-ng rejects a dictionary whose first word is not its hash table size (1024).
        assert_eq!(ENGLISH_DICTIONARY.len(), 168_204);
        assert_eq!(&ENGLISH_DICTIONARY[..4], &HASH_TABLE_SIZE.to_le_bytes());
    }

    #[test]
    fn missing_dictionary_is_written() {
        let dir = scratch_dir("missing");
        ensure_english_dictionary(&dir).unwrap();
        assert_eq!(
            std::fs::read(dir.join("en_dict")).unwrap(),
            ENGLISH_DICTIONARY
        );
        let leftovers: Vec<_> = std::fs::read_dir(&dir).unwrap().collect();
        assert_eq!(leftovers.len(), 1, "only en_dict remains");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn installed_dictionary_is_kept() {
        let dir = scratch_dir("installed");
        // A structurally valid dictionary that differs from the bundled one.
        let mut installed = HASH_TABLE_SIZE.to_le_bytes().to_vec();
        installed.extend_from_slice(&1040u32.to_le_bytes());
        installed.resize(1100, 0);
        std::fs::write(dir.join("en_dict"), &installed).unwrap();
        ensure_english_dictionary(&dir).unwrap();
        assert_eq!(std::fs::read(dir.join("en_dict")).unwrap(), installed);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn failed_write_leaves_no_staging_file() {
        let dir = scratch_dir("failed");
        // A non-empty directory where the file belongs makes the rename fail.
        std::fs::create_dir_all(dir.join("en_dict/occupied")).unwrap();
        assert!(ensure_english_dictionary(&dir).is_err());
        let names: Vec<_> = std::fs::read_dir(&dir)
            .unwrap()
            .map(|e| e.unwrap().file_name())
            .collect();
        assert_eq!(names, vec![std::ffi::OsString::from("en_dict")]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn missing_directory_is_an_error() {
        let dir = scratch_dir("absent").join("espeak-ng-data");
        assert!(ensure_english_dictionary(&dir).is_err());
    }

    #[test]
    fn concurrent_first_calls_all_succeed_with_the_complete_dictionary() {
        const THREADS: usize = 6;
        const ROUNDS: usize = 150;
        for round in 0..ROUNDS {
            let dir = scratch_dir(&format!("race-{round}"));
            let start = std::sync::Arc::new(std::sync::Barrier::new(THREADS));
            let workers: Vec<_> = (0..THREADS)
                .map(|_| {
                    let dir = dir.clone();
                    let start = start.clone();
                    std::thread::spawn(move || {
                        start.wait();
                        let result = ensure_english_dictionary(&dir);
                        // A caller that got Ok must see the whole file, never a partial one.
                        let seen = std::fs::read(dir.join("en_dict")).unwrap_or_default();
                        (
                            result.map_err(|err| err.to_string()),
                            seen == ENGLISH_DICTIONARY,
                        )
                    })
                })
                .collect();
            for worker in workers {
                let (result, complete) = worker.join().unwrap();
                assert_eq!(result, Ok(()), "round {round}");
                assert!(complete, "round {round}: en_dict incomplete after Ok");
            }
            let leftovers = std::fs::read_dir(&dir).unwrap().count();
            assert_eq!(leftovers, 1, "round {round}: staging files left behind");
            std::fs::remove_dir_all(&dir).unwrap();
        }
    }

    #[test]
    fn damaged_dictionary_is_replaced() {
        let dir = scratch_dir("damaged");
        std::fs::write(dir.join("en_dict"), &ENGLISH_DICTIONARY[..100]).unwrap();
        ensure_english_dictionary(&dir).unwrap();
        assert_eq!(
            std::fs::read(dir.join("en_dict")).unwrap(),
            ENGLISH_DICTIONARY
        );
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn telugu_letters_are_removed_only_without_the_telugu_dictionary() {
        let dir = scratch_dir("telugu");
        let text = "Ad \u{0C15}\u{0C3E} ve son.";
        assert_eq!(without_unreadable_letters(text, &dir), "Ad    ve son.");
        assert!(matches!(
            without_unreadable_letters("Türkçe metin.", &dir),
            Cow::Borrowed(_)
        ));
        std::fs::write(dir.join("te_dict"), b"x").unwrap();
        assert!(matches!(
            without_unreadable_letters(text, &dir),
            Cow::Borrowed(_)
        ));
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
