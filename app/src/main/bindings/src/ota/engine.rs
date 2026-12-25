//! The transliteration engine as one object for the app: an open lexicon
//! pack, the user's own entries and the placeholder text of unreadable words.

use super::lexicon::{Lexicon, OtaError};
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

    /// Data version of the open pack.
    pub fn lexicon_version(&self) -> String {
        self.lexicon.version().to_string()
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
