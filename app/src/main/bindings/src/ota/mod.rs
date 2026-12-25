//! Ottoman Turkish support: script normalization for lookup keys and
//! evaluation, rule-based language and quotation detection, and printed
//! Naskh page recognition on the strip path, the lexicon pack format, and
//! Latin transliteration of sentences.

pub mod detect;
pub mod engine;
pub mod lexicon;
pub mod normalize;
pub mod ocr;
pub mod translit;
