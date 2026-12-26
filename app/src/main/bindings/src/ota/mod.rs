//! Ottoman Turkish support: script normalization for lookup keys and
//! evaluation, rule-based language and quotation detection, and printed
//! Naskh page recognition on the strip path and with the Kraken line
//! recognizer, the lexicon pack format, the
//! character n-gram language model for undecided text, Latin
//! transliteration of sentences and their word-level modern Turkish draft.

pub mod deskew;
pub mod detect;
pub mod engine;
pub mod kraken;
pub mod langid;
pub mod lexicon;
pub mod normalize;
pub mod ocr;
pub mod simplify;
pub mod translit;
