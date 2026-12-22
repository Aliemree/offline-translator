//! Order-preserving batch translation for book text.
//!
//! `translate_mixed_texts` deduplicates its inputs and drops blank ones, so
//! its result cannot be zipped with the request. This module maps the result
//! back onto the request: the output has exactly one entry per input, in
//! input order, so callers can pair sentence `i` with translation `i`.

use std::collections::HashMap;
use std::sync::Arc;

use translator::{LanguageCode, MixedTextTranslationResult};

use crate::uniffi_catalog::{CatalogError, CatalogHandle};

/// Translates `texts` from `from_code` to `to_code` with the source language
/// forced, so short or ambiguous sentences are never re-routed by language
/// detection. The result has the same length and order as `texts`; blank
/// inputs come back unchanged.
#[uniffi::export]
pub fn translate_texts_ordered(
    catalog: Arc<CatalogHandle>,
    from_code: String,
    to_code: String,
    texts: Vec<String>,
) -> Result<Vec<String>, CatalogError> {
    if from_code == to_code {
        return Ok(texts);
    }
    let from = LanguageCode::from(from_code.as_str());
    let to = LanguageCode::from(to_code.as_str());
    if !catalog.snapshot().can_translate(&from, &to) {
        return Err(CatalogError::MissingAsset {
            reason: format!("translation pack not installed for {from_code}->{to_code}"),
        });
    }
    if texts.is_empty() {
        return Ok(Vec::new());
    }
    let result = catalog
        .session
        .translate_mixed_texts(&texts, Some(&from_code), &to_code, &[from])
        .map_err(CatalogError::from)?;
    order_by_input(&texts, result)
}

/// Returns one translation per input, matched by exact source text. Blank
/// inputs are returned as-is because the engine never translates them. Any
/// other input without a translation is an error rather than a silent gap,
/// since a missing entry would shift every later sentence onto the wrong
/// translation; the error names the engine's `nothing_reason` for diagnosis.
fn order_by_input(
    inputs: &[String],
    result: MixedTextTranslationResult,
) -> Result<Vec<String>, CatalogError> {
    let nothing_reason = result
        .nothing_reason
        .as_ref()
        .map_or("none", |reason| reason.as_str());
    let by_source: HashMap<String, String> = result
        .translations
        .into_iter()
        .map(|t| (t.source_text, t.translated_text))
        .collect();
    inputs
        .iter()
        .enumerate()
        .map(|(i, input)| {
            if input.trim().is_empty() {
                return Ok(input.clone());
            }
            by_source
                .get(input)
                .cloned()
                .ok_or_else(|| CatalogError::Other {
                    reason: format!(
                        "translation dropped input {i} (nothing reason: {nothing_reason})"
                    ),
                })
        })
        .collect()
}

#[cfg(test)]
pub(crate) mod test_support {
    use std::path::PathBuf;
    use std::sync::Arc;

    use translator::cpu::{CoreId, CoreSpeed, CpuTopology};
    use translator::{FsPackInstallChecker, TranslatorSession};

    use crate::uniffi_catalog::CatalogHandle;

    fn host_cpu() -> CpuTopology {
        CpuTopology::from_cores((0..4).map(|i| {
            (
                CoreId(i),
                CoreSpeed {
                    capacity: None,
                    max_frequency: None,
                },
            )
        }))
        .expect("host cpu topology")
    }

    /// Bundled catalog shipped with the app; `OKUMAHANE_CATALOG` overrides it
    /// when the crate is built outside the repository tree.
    fn catalog_path() -> PathBuf {
        std::env::var_os("OKUMAHANE_CATALOG")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../assets/index_v7.json")
            })
    }

    /// Opens the bundled catalog with `base_dir` as the pack directory.
    pub(crate) fn catalog_handle(base_dir: &str) -> Arc<CatalogHandle> {
        let json = std::fs::read_to_string(catalog_path()).expect("read bundled catalog");
        let session = TranslatorSession::open(
            &json,
            None,
            base_dir.to_string(),
            &FsPackInstallChecker::new(base_dir),
            host_cpu(),
        )
        .expect("open translator session");
        Arc::new(CatalogHandle {
            session: Arc::new(session),
        })
    }

    /// Pack directory with nothing installed.
    pub(crate) fn empty_base_dir() -> String {
        let dir = std::env::temp_dir().join("bindings-test-empty-packs");
        std::fs::create_dir_all(&dir).expect("create empty pack dir");
        dir.to_string_lossy().into_owned()
    }
}

#[cfg(test)]
mod tests {
    use super::test_support::{catalog_handle, empty_base_dir};
    use super::*;
    use translator::routing::{NothingReason, TextTranslation};

    fn strings(items: &[&str]) -> Vec<String> {
        items.iter().map(|s| s.to_string()).collect()
    }

    fn result(pairs: &[(&str, &str)]) -> MixedTextTranslationResult {
        MixedTextTranslationResult {
            translations: pairs
                .iter()
                .map(|(source, translated)| TextTranslation {
                    source_text: source.to_string(),
                    translated_text: translated.to_string(),
                })
                .collect(),
            nothing_reason: None,
        }
    }

    #[test]
    fn order_by_input_keeps_duplicates_and_order() {
        let inputs = strings(&["Yes.", "No.", "Yes."]);
        let out = order_by_input(&inputs, result(&[("No.", "Hayır."), ("Yes.", "Evet.")]))
            .expect("ordered");
        assert_eq!(out, strings(&["Evet.", "Hayır.", "Evet."]));
    }

    #[test]
    fn blank_inputs_pass_through() {
        let inputs = strings(&["", "  ", "A."]);
        let out = order_by_input(&inputs, result(&[("A.", "a")])).expect("ordered");
        assert_eq!(out, strings(&["", "  ", "a"]));
    }

    #[test]
    fn passthrough_items_map_to_themselves() {
        let inputs = strings(&["12.", "A."]);
        let out = order_by_input(&inputs, result(&[("12.", "12."), ("A.", "a")])).expect("ordered");
        assert_eq!(out, strings(&["12.", "a"]));
    }

    #[test]
    fn missing_translation_is_error() {
        let inputs = strings(&["A.", "B."]);
        let err = order_by_input(&inputs, result(&[("A.", "a")])).expect_err("dropped input");
        match err {
            CatalogError::Other { reason } => {
                assert_eq!(reason, "translation dropped input 1 (nothing reason: none)")
            }
            other => panic!("unexpected error {other:?}"),
        }
    }

    #[test]
    fn missing_translation_error_names_nothing_reason() {
        let inputs = strings(&["A."]);
        let mut empty = result(&[]);
        empty.nothing_reason = Some(NothingReason::NoTranslatableText);
        let err = order_by_input(&inputs, empty).expect_err("dropped input");
        match err {
            CatalogError::Other { reason } => assert_eq!(
                reason,
                "translation dropped input 0 (nothing reason: NO_TRANSLATABLE_TEXT)"
            ),
            other => panic!("unexpected error {other:?}"),
        }
    }

    #[test]
    fn empty_input_gives_empty_output() {
        let out = order_by_input(&[], result(&[])).expect("ordered");
        assert!(out.is_empty());
    }

    #[test]
    fn same_language_returns_input_copy() {
        let catalog = catalog_handle(&empty_base_dir());
        let texts = strings(&["Bir.", "", "Bir."]);
        let out = translate_texts_ordered(catalog, "tr".into(), "tr".into(), texts.clone())
            .expect("same language");
        assert_eq!(out, texts);
    }

    #[test]
    fn missing_pair_is_missing_asset() {
        let catalog = catalog_handle(&empty_base_dir());
        let err = translate_texts_ordered(catalog, "en".into(), "tr".into(), strings(&["Yes."]))
            .expect_err("no pack installed");
        match err {
            CatalogError::MissingAsset { reason } => {
                assert_eq!(reason, "translation pack not installed for en->tr")
            }
            other => panic!("unexpected error {other:?}"),
        }
    }

    /// Needs the en->tr pack under `OKUMAHANE_MODELS_DIR`.
    #[test]
    #[ignore = "needs local translation models"]
    fn ordered_translation_with_local_models() {
        let base = std::env::var("OKUMAHANE_MODELS_DIR").expect("OKUMAHANE_MODELS_DIR");
        let catalog = catalog_handle(&base);
        let inputs = strings(&["Yes.", "The river was calm.", "Yes."]);
        let started = std::time::Instant::now();
        let out =
            translate_texts_ordered(catalog, "en".into(), "tr".into(), inputs).expect("translate");
        eprintln!("ordered translation {:?}: {out:?}", started.elapsed());
        assert_eq!(out.len(), 3);
        assert!(out.iter().all(|t| !t.trim().is_empty()));
        assert_eq!(out[0], out[2]);
    }
}
