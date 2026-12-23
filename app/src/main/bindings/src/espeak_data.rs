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

/// File name eSpeak-ng opens for its English fallback inside `espeak-ng-data`.
const ENGLISH_DICTIONARY_NAME: &str = "en_dict";

/// The catalog's `tts-espeak-dict-en` file (168204 bytes, SHA-256
/// `1053f74a34af38abb6fbd64b7838dacbc655a687c48ce1bb663d364a127b05de`), byte-identical
/// to the dictionary compiled from the eSpeak-ng sources that piper-rs links. eSpeak-ng
/// data is GPL-3.0-or-later, as is this application.
const ENGLISH_DICTIONARY: &[u8] = include_bytes!("espeak/en_dict");

/// Makes sure `espeak_data_dir` (an `espeak-ng-data` directory) holds an English
/// dictionary. An existing `en_dict`, for example from an installed English voice, is
/// left as it is. The file is written under a temporary name and renamed, so a
/// concurrent reader sees either no dictionary or the complete one.
pub(crate) fn ensure_english_dictionary(espeak_data_dir: &Path) -> io::Result<()> {
    let target = espeak_data_dir.join(ENGLISH_DICTIONARY_NAME);
    if target.is_file() {
        return Ok(());
    }
    let staging = espeak_data_dir.join(format!(
        ".{ENGLISH_DICTIONARY_NAME}.{}.tmp",
        std::process::id()
    ));
    std::fs::write(&staging, ENGLISH_DICTIONARY)?;
    std::fs::rename(&staging, &target).inspect_err(|_| {
        let _ = std::fs::remove_file(&staging);
    })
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
        assert_eq!(&ENGLISH_DICTIONARY[..4], &1024u32.to_le_bytes());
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
        std::fs::write(dir.join("en_dict"), b"installed").unwrap();
        ensure_english_dictionary(&dir).unwrap();
        assert_eq!(std::fs::read(dir.join("en_dict")).unwrap(), b"installed");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn missing_directory_is_an_error() {
        let dir = scratch_dir("absent").join("espeak-ng-data");
        assert!(ensure_english_dictionary(&dir).is_err());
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
