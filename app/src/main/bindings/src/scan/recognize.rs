//! Printed text recognition of a processed page with word boxes.
//!
//! Detection and recognition run once through the book OCR engine (the same
//! cached models the reader uses). Word boxes come from the recognizer's
//! per-character firing positions along each line; a line whose firings do
//! not match its text gets boxes spread over the line in proportion to the
//! number of letters.

use std::path::Path;
use std::sync::Arc;

use image::DynamicImage;
use translator::OrientedRect;
use translator::PpocrScript;
use translator::doc_align::{DocumentPoint, DocumentQuad};
use translator::ocr::RecognizedTextLine;

use super::pdf_writer::decode_processed;
use super::recognized::{
    RecognizedLine, RecognizedPage, RecognizedWord, TextDirection, WordLevel, rtl_reorder,
};
use super::{CancelToken, ScanError};
use crate::book_ocr::{LatinV5Models, load_engines, recognize_lines};
use crate::uniffi_catalog::{CatalogError, CatalogHandle};

/// Identifier stored with every page this recognizer reads.
pub const PRINTED_RECOGNIZER_ID: &str = "printed-ppocr";

/// Recognises the printed text of a processed page.
///
/// With `latin_v5`, Latin lines are read with the Latin v5 recognizer and,
/// when no language is given, lines of other scripts with the catalog engine
/// or not at all when no recognizer reads their script
/// (`book_ocr::recognize_lines`); without it the catalog recognizer for
/// `language_code` is used, or each line is routed by script when no language
/// is given. Printed words carry the
/// confidence of their line and the level `Ok`: the recognizer reports no
/// per-word confidence.
#[uniffi::export]
pub fn recognize_printed_page(
    catalog: Arc<CatalogHandle>,
    processed_path: String,
    language_code: Option<String>,
    latin_v5: Option<LatinV5Models>,
    cancel: Arc<CancelToken>,
) -> Result<RecognizedPage, ScanError> {
    cancel.check()?;
    let decoded = decode_processed(Path::new(&processed_path))?;
    let (width, height) = (decoded.width(), decoded.height());
    // A gray or bilevel page stays one channel, so no full-page RGB copy is
    // held through model load and detection, which read gray input directly.
    // The crop stage still makes a short-lived RGB copy of the page for
    // classification and recognition.
    let image = match decoded {
        DynamicImage::ImageLuma8(_) | DynamicImage::ImageRgb8(_) => decoded,
        other => DynamicImage::ImageRgb8(other.into_rgb8()),
    };
    cancel.check()?;
    let version = if latin_v5.is_some() {
        "ppocr-latin-v5"
    } else {
        "ppocr-catalog"
    };
    // The models load first, so a pack that cannot load is told apart from
    // an engine that fails while it reads the page; the read reuses them.
    load_engines(&catalog, latin_v5.as_ref()).map_err(load_error)?;
    cancel.check()?;
    let (lines, scripts) = recognize_lines(&catalog, &image, language_code, latin_v5, &|| {
        cancel.is_cancelled()
    })
    .map_err(run_error)?;
    drop(image);
    cancel.check()?;
    Ok(RecognizedPage {
        recognizer_id: PRINTED_RECOGNIZER_ID.to_string(),
        recognizer_version: version.to_string(),
        width,
        height,
        lines: lines
            .iter()
            .zip(scripts)
            .filter(|(line, _)| !line.text.trim().is_empty())
            .map(|(line, script)| printed_line(line, script))
            .collect(),
    })
}

/// An error while the OCR models load, without its message, which can name
/// model files. Every load failure is the pack's: a file is missing or cannot
/// be read as a model, so fetching the pack again can fix it.
pub(super) fn load_error(err: CatalogError) -> ScanError {
    match err {
        CatalogError::Cancelled => ScanError::Cancelled,
        CatalogError::MissingAsset { .. } => ScanError::Model {
            reason: "OCR model missing".to_string(),
        },
        CatalogError::Other { .. } => ScanError::Model {
            reason: "OCR model not loaded".to_string(),
        },
    }
}

/// An error of loaded OCR models while they read a page, without its
/// message. A missing asset is still the pack's ([`ScanError::Model`]); any
/// other failure (memory, inference) is the engine's ([`ScanError::Engine`]),
/// which a new download of the pack does not fix.
pub(super) fn run_error(err: CatalogError) -> ScanError {
    match err {
        CatalogError::Other { .. } => ScanError::Engine {
            reason: "OCR failed".to_string(),
        },
        other => load_error(other),
    }
}

fn printed_line(line: &RecognizedTextLine, script: PpocrScript) -> RecognizedLine {
    let rtl = script.is_rtl();
    let words = line_words(line, rtl)
        .into_iter()
        .map(|(text, quad)| RecognizedWord {
            text,
            quad,
            confidence: line.confidence,
            level: WordLevel::Ok,
        })
        .collect();
    RecognizedLine {
        words,
        direction: if rtl {
            TextDirection::Rtl
        } else {
            TextDirection::Ltr
        },
        script: script.as_slug().to_string(),
        line_confidence: line.confidence,
        quad: quad_of(&line.oriented_box),
    }
}

/// Splits a line into words in logical order, each with its box.
///
/// The firings are in visual order along the line, 1:1 with the visually
/// ordered characters (for right-to-left lines, the logical text put back in
/// visual order by [`rtl_reorder`], which keeps digit and Latin runs forward),
/// and `at` is the firing position as a fraction of the line width. A word
/// spans `[at(first) − d/2, at(last) + d/2]`, where `d` is the median gap
/// between neighbouring firings of the line, each side shortened to half the
/// gap to the neighbouring firing when that gap is smaller than `d`. When the firings are missing or
/// do not match the text, each character gets an equal share of the line.
pub(crate) fn line_words(line: &RecognizedTextLine, rtl: bool) -> Vec<(String, DocumentQuad)> {
    let visual: Vec<char> = if rtl {
        rtl_reorder(&line.text).chars().collect()
    } else {
        line.text.chars().collect()
    };
    let firings_match = !line.visual_firings.is_empty()
        && line.visual_firings.len() == visual.len()
        && line
            .visual_firings
            .iter()
            .zip(&visual)
            .all(|(f, &c)| char::from_u32(f.ch) == Some(c));
    let spans: Vec<(f32, f32)> = if firings_match {
        let at: Vec<f32> = line.visual_firings.iter().map(|f| f.at).collect();
        let d = median_gap(&at, visual.len());
        // Half a median gap on each side, but never past the midpoint to a
        // neighbouring firing: narrow letters next to a space would otherwise
        // stretch the word over the space.
        (0..at.len())
            .map(|i| {
                let before = i
                    .checked_sub(1)
                    .map_or(d, |p| (at[i] - at[p]).clamp(0.0, d));
                let after = at.get(i + 1).map_or(d, |&n| (n - at[i]).clamp(0.0, d));
                (at[i] - before * 0.5, at[i] + after * 0.5)
            })
            .collect()
    } else {
        let n = visual.len().max(1) as f32;
        (0..visual.len())
            .map(|i| (i as f32 / n, (i + 1) as f32 / n))
            .collect()
    };

    let mut words = Vec::new();
    let mut start: Option<usize> = None;
    for i in 0..=visual.len() {
        let is_space = visual.get(i).is_none_or(|c| c.is_whitespace());
        match (start, is_space) {
            (None, false) => start = Some(i),
            (Some(s), true) => {
                let x0 = spans[s].0.clamp(0.0, 1.0) * line.oriented_box.width;
                let x1 = spans[i - 1].1.clamp(0.0, 1.0) * line.oriented_box.width;
                let glyphs = &visual[s..i];
                let text: String = if rtl {
                    rtl_reorder(&glyphs.iter().collect::<String>())
                } else {
                    glyphs.iter().collect()
                };
                words.push((text, quad_of(&line.oriented_box.subspan(x0, x1))));
                start = None;
            }
            _ => {}
        }
    }
    if rtl {
        // Visual order runs right to left in reading order.
        words.reverse();
    }
    words
}

/// Median of the positive gaps between neighbouring firings; a line with a
/// single character gets the share of one character of the line.
fn median_gap(at: &[f32], chars: usize) -> f32 {
    let mut gaps: Vec<f32> = at
        .windows(2)
        .map(|w| w[1] - w[0])
        .filter(|g| *g > 0.0)
        .collect();
    if gaps.is_empty() {
        return 1.0 / chars.max(1) as f32;
    }
    gaps.sort_by(f32::total_cmp);
    let mid = gaps.len() / 2;
    if gaps.len() % 2 == 0 {
        (gaps[mid - 1] + gaps[mid]) * 0.5
    } else {
        gaps[mid]
    }
}

fn quad_of(rect: &OrientedRect) -> DocumentQuad {
    DocumentQuad::from_corners(rect.corners().map(|(x, y)| DocumentPoint { x, y }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use translator::Rect;
    use translator::ocr::CharFiring;

    fn line(text: &str, left: u32, width: u32, firings: Vec<CharFiring>) -> RecognizedTextLine {
        let rect = Rect {
            left,
            top: 50,
            right: left + width,
            bottom: 80,
        };
        RecognizedTextLine {
            rect,
            oriented_box: OrientedRect::axis_aligned(rect),
            text: text.to_string(),
            confidence: 0.8,
            source_code: None,
            firings: Vec::new(),
            visual_firings: firings,
        }
    }

    /// Firings at the centre of each of `n` equal cells.
    fn even_firings(visual: &str) -> Vec<CharFiring> {
        let n = visual.chars().count() as f32;
        visual
            .chars()
            .enumerate()
            .map(|(i, c)| CharFiring {
                ch: c as u32,
                at: (i as f32 + 0.5) / n,
            })
            .collect()
    }

    fn x_span(quad: &DocumentQuad) -> (f32, f32) {
        (quad.top_left.x, quad.top_right.x)
    }

    fn assert_span(quad: &DocumentQuad, x0: f32, x1: f32) {
        let (a, b) = x_span(quad);
        assert!(
            (a - x0).abs() < 0.01 && (b - x1).abs() < 0.01,
            "span {a}..{b}, expected {x0}..{x1}"
        );
        assert!((quad.top_left.y - 50.0).abs() < 0.01);
        assert!((quad.bottom_left.y - 80.0).abs() < 0.01);
    }

    #[test]
    fn words_from_firings_split_on_spaces() {
        let text = "Bugün sabah";
        let words = line_words(&line(text, 100, 220, even_firings(text)), false);
        let texts: Vec<&str> = words.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(texts, ["Bugün", "sabah"]);
        // Eleven cells of 20 px: "Bugün" covers cells 0–4, "sabah" 6–10.
        assert_span(&words[0].1, 100.0, 200.0);
        assert_span(&words[1].1, 220.0, 320.0);
    }

    #[test]
    fn word_span_uses_the_median_firing_gap() {
        // Uneven firings: the median gap (0.1) sets the half-cell margin
        // around the first and last firing of each word.
        let firings = [
            ('a', 0.10),
            ('b', 0.20),
            (' ', 0.30),
            ('c', 0.60),
            ('d', 0.70),
        ]
        .map(|(c, at)| CharFiring { ch: c as u32, at })
        .to_vec();
        let words = line_words(&line("ab cd", 0, 1000, firings), false);
        assert_eq!(words.len(), 2);
        assert_span(&words[0].1, 50.0, 250.0);
        assert_span(&words[1].1, 550.0, 750.0);
    }

    #[test]
    fn word_edges_stop_halfway_to_a_close_space() {
        // Median gap 0.1; the space fires 0.04 before "c" and 0.04 after "b",
        // so both words stop 0.02 short of it instead of 0.05.
        let firings = [
            ('a', 0.10),
            ('b', 0.20),
            (' ', 0.24),
            ('c', 0.28),
            ('d', 0.38),
            ('e', 0.48),
        ]
        .map(|(c, at)| CharFiring { ch: c as u32, at })
        .to_vec();
        let words = line_words(&line("ab cde", 0, 1000, firings), false);
        assert_span(&words[0].1, 50.0, 220.0);
        assert_span(&words[1].1, 260.0, 530.0);
    }

    #[test]
    fn empty_firings_spread_by_letters() {
        let words = line_words(&line("ab cd", 0, 500, Vec::new()), false);
        let texts: Vec<&str> = words.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(texts, ["ab", "cd"]);
        assert_span(&words[0].1, 0.0, 200.0);
        assert_span(&words[1].1, 300.0, 500.0);
    }

    #[test]
    fn multi_chunk_line_spreads_by_letters() {
        // Firings that do not line up with the text (a stitched multi-chunk
        // line whose text was normalised) fall back to the letter spread.
        let mut firings = even_firings("ab  cd");
        firings.truncate(5);
        let words = line_words(&line("ab cd", 0, 500, firings), false);
        assert_span(&words[0].1, 0.0, 200.0);
        assert_span(&words[1].1, 300.0, 500.0);
    }

    #[test]
    fn rtl_words_keep_logical_text_and_visual_boxes() {
        let logical = "كتاب جديد";
        let visual: String = logical.chars().rev().collect();
        let words = line_words(&line(logical, 0, 900, even_firings(&visual)), true);
        let texts: Vec<&str> = words.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(texts, ["كتاب", "جديد"]);
        // The first word in reading order sits at the right end of the line.
        assert_span(&words[0].1, 500.0, 900.0);
        assert_span(&words[1].1, 0.0, 400.0);
    }

    #[test]
    fn rtl_line_with_a_year_matches_firings_and_keeps_digit_order() {
        // The recognizer fires left to right over "1290 ةنس" and returns
        // the logical text with the digit run kept forward; the firings are
        // uneven so a match is told apart from the letter-count spread.
        let visual = "1290 ةنس";
        let logical = rtl_reorder(visual);
        assert_eq!(logical, "سنة1290 ");
        let at = [0.05, 0.1, 0.15, 0.2, 0.5, 0.7, 0.8, 0.9];
        let firings = visual
            .chars()
            .zip(at)
            .map(|(c, at)| CharFiring { ch: c as u32, at })
            .collect();
        let words = line_words(&line(&logical, 0, 800, firings), true);
        let texts: Vec<&str> = words.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(texts, ["سنة", "1290"]);
        // Median gap 0.1: the year spans 0.0–0.25 of the line, the word
        // 0.65–0.95. The letter-count spread would give 0–400 and 500–800.
        assert_span(&words[1].1, 0.0, 200.0);
        assert_span(&words[0].1, 520.0, 760.0);
    }

    #[test]
    fn tilted_line_words_follow_the_line_angle() {
        let mut l = line("ab cd", 0, 500, Vec::new());
        l.oriented_box.angle_radians = 2f32.to_radians();
        let words = line_words(&l, false);
        let q = &words[1].1;
        let angle = (q.top_right.y - q.top_left.y).atan2(q.top_right.x - q.top_left.x);
        assert!((angle - 2f32.to_radians()).abs() < 1e-4);
        let width = (q.top_right.x - q.top_left.x).hypot(q.top_right.y - q.top_left.y);
        assert!((width - 200.0).abs() < 0.01, "{width}");
    }

    #[test]
    fn printed_line_carries_line_confidence_and_script() {
        let text = "Bugün sabah";
        let printed = printed_line(&line(text, 0, 220, even_firings(text)), PpocrScript::Latin);
        assert_eq!(printed.direction, TextDirection::Ltr);
        assert_eq!(printed.script, "latin");
        assert_eq!(printed.words.len(), 2);
        assert!(
            printed
                .words
                .iter()
                .all(|w| w.level == WordLevel::Ok && w.confidence == 0.8)
        );
        let arabic = printed_line(&line("كتاب", 0, 100, Vec::new()), PpocrScript::Arabic);
        assert_eq!(arabic.direction, TextDirection::Rtl);
    }

    #[test]
    fn engine_errors_never_carry_their_message() {
        let missing = || CatalogError::MissingAsset {
            reason: "OCR model file missing: /data/user/0/x/rec.mnn".into(),
        };
        let other = || CatalogError::Other {
            reason: "MNN alloc failed for /data/user/0/x/rec.mnn".into(),
        };
        for err in [
            load_error(missing()),
            load_error(other()),
            run_error(missing()),
            run_error(other()),
        ] {
            assert!(!err.to_string().contains("/data"), "{err}");
        }
        assert!(matches!(
            load_error(CatalogError::Cancelled),
            ScanError::Cancelled
        ));
        assert!(matches!(
            run_error(CatalogError::Cancelled),
            ScanError::Cancelled
        ));
    }

    /// A pack problem (a model file missing or not loadable) is a model
    /// error, which a new download can fix; a failure of an engine that
    /// loaded (memory, inference) is an engine error, which it cannot.
    #[test]
    fn load_failures_are_model_errors_and_run_failures_are_engine_errors() {
        let other = || CatalogError::Other {
            reason: "failed".into(),
        };
        let missing = || CatalogError::MissingAsset {
            reason: "missing".into(),
        };
        assert!(matches!(load_error(other()), ScanError::Model { .. }));
        assert!(matches!(load_error(missing()), ScanError::Model { .. }));
        assert!(matches!(run_error(other()), ScanError::Engine { .. }));
        assert!(matches!(run_error(missing()), ScanError::Model { .. }));
    }

    /// Model files present but not loadable, as a truncated download leaves
    /// them: printed and handwriting recognition both end with a model error,
    /// whose reason names no path.
    #[test]
    fn damaged_model_files_are_a_model_error() {
        use crate::book_translate::test_support::catalog_handle;

        let dir = std::env::temp_dir().join(format!("scan-damaged-{}", std::process::id()));
        std::fs::create_dir_all(&dir).expect("dir");
        let file = |name: &str| {
            let path = dir.join(name);
            std::fs::write(&path, b"not a model").expect("write");
            path.to_string_lossy().into_owned()
        };
        let models = LatinV5Models {
            detector_path: file("det.mnn"),
            recognizer_path: file("rec.mnn"),
            keys_path: file("keys.txt"),
        };
        let page = dir.join("page.png");
        image::GrayImage::from_pixel(64, 48, image::Luma([255]))
            .save(&page)
            .expect("page");
        let page = page.to_string_lossy().into_owned();
        let catalog = catalog_handle(&dir.join("packs").to_string_lossy());

        let printed = recognize_printed_page(
            catalog,
            page.clone(),
            Some("tr".into()),
            Some(models.clone()),
            CancelToken::new(),
        )
        .expect_err("damaged printed models");
        let handwriting = super::super::handwriting::recognize_handwriting_page(
            models,
            page,
            super::super::handwriting::default_handwriting_options(),
            None,
            Vec::new(),
            CancelToken::new(),
        )
        .expect_err("damaged handwriting models");
        let _ = std::fs::remove_dir_all(&dir);

        for err in [printed, handwriting] {
            match err {
                ScanError::Model { reason } => {
                    assert!(!reason.contains("scan-damaged"), "{reason}")
                }
                other => panic!("{other:?}"),
            }
        }
    }

    /// A catalog without the OCR packs cannot load the catalog engine: the
    /// printed page ends with a model error before any page is read.
    #[test]
    fn catalog_engine_that_cannot_load_is_a_model_error() {
        use crate::book_translate::test_support::{catalog_handle, empty_base_dir};

        let dir = std::env::temp_dir().join(format!("scan-nocatalog-{}", std::process::id()));
        std::fs::create_dir_all(&dir).expect("dir");
        let page = dir.join("page.png");
        image::GrayImage::from_pixel(64, 48, image::Luma([255]))
            .save(&page)
            .expect("page");
        let err = recognize_printed_page(
            catalog_handle(&empty_base_dir()),
            page.to_string_lossy().into_owned(),
            Some("tr".into()),
            None,
            CancelToken::new(),
        )
        .expect_err("no OCR pack");
        let _ = std::fs::remove_dir_all(&dir);
        assert!(matches!(err, ScanError::Model { .. }), "{err:?}");
    }

    /// A copy of the installed OCR files (`OKUMAHANE_OCR_MODELS`, laid out as
    /// the catalog installs them under `ppocr/`) in a fresh directory, with
    /// `damage` applied to it, and the page `OKUMAHANE_TURKISH_PAGE`.
    fn damaged_copy(tag: &str, damage: impl Fn(&Path)) -> (std::path::PathBuf, String) {
        let env = |key: &str| std::env::var(key).unwrap_or_else(|_| panic!("{key}"));
        let source = std::path::PathBuf::from(env("OKUMAHANE_OCR_MODELS"));
        let dir = std::env::temp_dir().join(format!("scan-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        for sub in ["ppocr/PP-OCRv5", "ppocr/PP-OCRv6"] {
            std::fs::create_dir_all(dir.join(sub)).expect("dir");
            for entry in std::fs::read_dir(source.join(sub)).expect("models") {
                let path = entry.expect("entry").path();
                std::fs::copy(&path, dir.join(sub).join(path.file_name().expect("name")))
                    .expect("copy");
            }
        }
        damage(&dir);
        (dir, env("OKUMAHANE_TURKISH_PAGE"))
    }

    /// Overwrites a model file with bytes that are not a model, at its own size.
    fn same_size_garbage(path: &Path) {
        let len = std::fs::metadata(path).expect("model").len() as usize;
        let bytes: Vec<u8> = (0..len).map(|i| (i * 31 % 251) as u8).collect();
        std::fs::write(path, bytes).expect("damage");
    }

    fn latin_v5_in(dir: &Path) -> LatinV5Models {
        let path = |rel: &str| dir.join(rel).to_string_lossy().into_owned();
        LatinV5Models {
            detector_path: path("ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn"),
            recognizer_path: path("ppocr/PP-OCRv5/latin_PP-OCRv5_mobile_rec_infer_int8.mnn"),
            keys_path: path("ppocr/PP-OCRv5/latin_PP-OCRv5_keys.txt"),
        }
    }

    /// Printed and handwriting reads of a page with text, both with the
    /// Latin v5 files of `dir`.
    fn read_latin_v5(dir: &Path, page: &str) -> [Result<RecognizedPage, ScanError>; 3] {
        use crate::book_translate::test_support::catalog_handle;
        let models = latin_v5_in(dir);
        let catalog = catalog_handle(&dir.to_string_lossy());
        let printed = |language: Option<String>| {
            recognize_printed_page(
                catalog.clone(),
                page.to_string(),
                language,
                Some(models.clone()),
                CancelToken::new(),
            )
        };
        let handwriting = super::super::handwriting::recognize_handwriting_page(
            models.clone(),
            page.to_string(),
            super::super::handwriting::default_handwriting_options(),
            None,
            Vec::new(),
            CancelToken::new(),
        );
        [printed(Some("tr".into())), printed(None), handwriting]
    }

    fn assert_model_errors(results: impl IntoIterator<Item = Result<RecognizedPage, ScanError>>) {
        for result in results {
            match result {
                Err(ScanError::Model { reason }) => {
                    assert!(!reason.contains("scan-"), "{reason}")
                }
                other => panic!("expected a model error, got {other:?}"),
            }
        }
    }

    /// The detector loads but the Latin v5 recognizer is damaged at its
    /// catalog size, as a size check lets it through: the recognizer is
    /// loaded with the models, so every read ends with a model error, which
    /// offers a new download, and not with an engine error.
    #[test]
    #[ignore = "needs local OCR models and a page image"]
    fn damaged_recognizer_beside_a_good_detector_is_a_model_error() {
        let (dir, page) = damaged_copy("badrec", |dir| {
            same_size_garbage(&dir.join("ppocr/PP-OCRv5/latin_PP-OCRv5_mobile_rec_infer_int8.mnn"))
        });
        let results = read_latin_v5(&dir, &page);
        let _ = std::fs::remove_dir_all(&dir);
        assert_model_errors(results);
    }

    /// The detector and recognizer load but the keys file is not text: the
    /// read ends with a model error.
    #[test]
    #[ignore = "needs local OCR models and a page image"]
    fn damaged_keys_beside_good_models_is_a_model_error() {
        let (dir, page) = damaged_copy("badkeys", |dir| {
            std::fs::write(
                dir.join("ppocr/PP-OCRv5/latin_PP-OCRv5_keys.txt"),
                [0xff, 0xfe, 0x00, 0xc3, 0x28],
            )
            .expect("damage")
        });
        let results = read_latin_v5(&dir, &page);
        let _ = std::fs::remove_dir_all(&dir);
        assert_model_errors(results);
    }

    /// The catalog engine (no Latin v5 files) with a good detector and a
    /// damaged Latin recognizer: with and without a language the read ends
    /// with a model error.
    #[test]
    #[ignore = "needs local OCR models and a page image"]
    fn damaged_catalog_recognizer_is_a_model_error() {
        use crate::book_translate::test_support::catalog_handle;
        let (dir, page) = damaged_copy("badcatrec", |dir| {
            same_size_garbage(&dir.join("ppocr/PP-OCRv6/PP-OCRv6_tiny_rec_int8.mnn"))
        });
        let catalog = catalog_handle(&dir.to_string_lossy());
        let read = |language: Option<String>| {
            recognize_printed_page(
                catalog.clone(),
                page.clone(),
                language,
                None,
                CancelToken::new(),
            )
        };
        let results = [read(Some("tr".into())), read(None)];
        let _ = std::fs::remove_dir_all(&dir);
        assert_model_errors(results);
    }

    /// The same files undamaged read the page without an error: the warm-up
    /// of the recognizers does not turn good models into errors.
    #[test]
    #[ignore = "needs local OCR models and a page image"]
    fn undamaged_models_read_the_page() {
        use crate::book_translate::test_support::catalog_handle;
        let (dir, page) = damaged_copy("goodmodels", |_| {});
        let mut results: Vec<_> = read_latin_v5(&dir, &page).into_iter().collect();
        let engine =
            crate::book_ocr::latin_v5_engine(latin_v5_in(&dir), std::num::NonZeroUsize::MIN)
                .expect("engine");
        let started = std::time::Instant::now();
        for _ in 0..20 {
            crate::book_ocr::warm_recognizers(&engine, &[PpocrScript::Latin]).expect("warm");
        }
        eprintln!(
            "warm-up of a loaded recognizer: {:?} per page",
            started.elapsed() / 20
        );
        let catalog = catalog_handle(&dir.to_string_lossy());
        for language in [Some("tr".to_string()), None] {
            results.push(recognize_printed_page(
                catalog.clone(),
                page.clone(),
                language,
                None,
                CancelToken::new(),
            ));
        }
        let _ = std::fs::remove_dir_all(&dir);
        let counts: Vec<usize> = results
            .into_iter()
            .map(|result| result.expect("read").lines.len())
            .collect();
        eprintln!("lines per read: {counts:?}");
        // The catalog engine reads the page's lines with the warmed recognizer.
        assert!(counts[3] > 0 && counts[4] > 0, "{counts:?}");
    }

    /// Reads a real Arabic-script page and a real Turkish page with the Latin v5
    /// recognizer and no language, with a catalog whose only recognizer is
    /// Latin (`OKUMAHANE_CATALOG_PACKS`, the installed pack directory):
    /// the Arabic-script page gives almost no Latin letters and the Turkish
    /// page keeps its words. `OKUMAHANE_ARABIC_PAGE` and
    /// `OKUMAHANE_TURKISH_PAGE` are the processed page images.
    #[test]
    #[ignore = "needs local OCR models and page images"]
    fn latin_v5_without_language_leaves_arabic_script_unread() {
        use crate::book_translate::test_support::catalog_handle;

        let env = |key: &str| std::env::var(key).unwrap_or_else(|_| panic!("{key}"));
        let base = std::path::PathBuf::from(env("OKUMAHANE_OCR_MODELS"));
        let path_of = |rel: &str| base.join(rel).to_string_lossy().into_owned();
        let models = LatinV5Models {
            detector_path: path_of("ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn"),
            recognizer_path: path_of("ppocr/PP-OCRv5/latin_PP-OCRv5_mobile_rec_infer_int8.mnn"),
            keys_path: path_of("ppocr/PP-OCRv5/latin_PP-OCRv5_keys.txt"),
        };
        let catalog = catalog_handle(&env("OKUMAHANE_CATALOG_PACKS"));
        let read_as = |page: String, language: Option<String>| {
            let started = std::time::Instant::now();
            let read = recognize_printed_page(
                catalog.clone(),
                page,
                language,
                Some(models.clone()),
                CancelToken::new(),
            )
            .expect("recognize");
            let text: Vec<String> = read
                .lines
                .iter()
                .map(|l| {
                    l.words
                        .iter()
                        .map(|w| w.text.as_str())
                        .collect::<Vec<_>>()
                        .join(" ")
                })
                .collect();
            (text, started.elapsed())
        };
        let read = |page: String| read_as(page, None);
        let ascii_letters = |lines: &[String]| -> usize {
            lines
                .iter()
                .map(|l| l.chars().filter(char::is_ascii_alphabetic).count())
                .sum()
        };

        let (arabic, arabic_time) = read(env("OKUMAHANE_ARABIC_PAGE"));
        eprintln!(
            "arabic-script page in {arabic_time:?}: {} lines, {} Latin letters: {arabic:?}",
            arabic.len(),
            ascii_letters(&arabic)
        );
        let (turkish, turkish_time) = read(env("OKUMAHANE_TURKISH_PAGE"));
        eprintln!(
            "turkish page in {turkish_time:?}: {} lines, {} Latin letters",
            turkish.len(),
            ascii_letters(&turkish)
        );

        // The same Turkish page read as Turkish (every line with Latin v5) is the reference.
        let (reference, _) = read_as(env("OKUMAHANE_TURKISH_PAGE"), Some("tr".into()));
        eprintln!(
            "turkish page as Turkish: {} lines, {} Latin letters: {reference:?}",
            reference.len(),
            ascii_letters(&reference)
        );
        eprintln!("turkish page without language: {turkish:?}");

        assert!(
            ascii_letters(&arabic) < 40,
            "Latin letters read on an Arabic-script page: {arabic:?}"
        );
        assert!(
            ascii_letters(&turkish) * 10 >= ascii_letters(&reference) * 9,
            "Turkish page lost text without a language: {turkish:?} vs {reference:?}"
        );
    }

    /// Renders a Turkish line from a synthetic PDF as a 300 dpi processed
    /// page, recognises it with the Latin v5 models under
    /// `OKUMAHANE_OCR_MODELS` and checks each word box against the position
    /// MuPDF reports for that word in the source PDF.
    #[test]
    #[ignore = "needs local OCR models"]
    fn printed_recognizer_reads_rendered_page() {
        use crate::book_translate::test_support::{catalog_handle, empty_base_dir};
        use crate::test_pdf::{TestPage, write_test_pdf};
        use mupdf::text_page::TextPageFlags;
        use mupdf::{Colorspace, Document, Matrix};

        let base = std::path::PathBuf::from(
            std::env::var("OKUMAHANE_OCR_MODELS").expect("OKUMAHANE_OCR_MODELS"),
        );
        let path_of = |rel: &str| base.join(rel).to_string_lossy().into_owned();
        let models = LatinV5Models {
            detector_path: path_of("ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn"),
            recognizer_path: path_of("ppocr/PP-OCRv5/latin_PP-OCRv5_mobile_rec_infer_int8.mnn"),
            keys_path: path_of("ppocr/PP-OCRv5/latin_PP-OCRv5_keys.txt"),
        };

        let mut page = TestPage::a4();
        page.texts
            .push((72.0, 700.0, 28.0, "Kışın sabah çarşıya gittik"));
        page.texts.push((72.0, 600.0, 28.0, "Bugün hava güzel"));
        let pdf = write_test_pdf(&[page]);
        let doc = Document::open(pdf.to_str().unwrap()).expect("open test pdf");
        // Just under 300 dpi so the A4 page stays within the processed-page
        // size limit (3508 px on the long side).
        let scale = 3500.0 / 842.0;
        let loaded = doc.load_page(0).expect("load page");
        // Word boxes of the source text in processed-page pixels.
        let mut truth: Vec<(String, [f32; 4])> = Vec::new();
        let text_page = loaded
            .to_text_page(TextPageFlags::ACCURATE_BBOXES)
            .expect("text page");
        for block in text_page.blocks() {
            for l in block.lines() {
                let mut current: Option<(String, [f32; 4])> = None;
                let mut chars: Vec<_> = l.chars().map(|c| (c.char(), c.quad())).collect();
                chars.push((Some(' '), chars[0].1.clone()));
                for (c, q) in chars {
                    let c = c.unwrap_or(' ');
                    if c.is_whitespace() {
                        truth.extend(current.take());
                        continue;
                    }
                    let (t, b) = current.get_or_insert_with(|| {
                        (String::new(), [f32::MAX, f32::MAX, f32::MIN, f32::MIN])
                    });
                    t.push(c);
                    for p in [q.ul, q.ur, q.ll, q.lr] {
                        b[0] = b[0].min(p.x * scale);
                        b[1] = b[1].min(p.y * scale);
                        b[2] = b[2].max(p.x * scale);
                        b[3] = b[3].max(p.y * scale);
                    }
                }
            }
        }
        let pixmap = loaded
            .to_pixmap(
                &Matrix::new_scale(scale, scale),
                &Colorspace::device_gray(),
                false,
                false,
            )
            .expect("render page");
        std::fs::remove_file(&pdf).ok();
        let (w, h) = (pixmap.width(), pixmap.height());
        let stride = pixmap.stride() as usize;
        let samples = pixmap.samples();
        let gray = image::GrayImage::from_fn(w, h, |x, y| {
            image::Luma([samples[y as usize * stride + x as usize]])
        });
        let processed =
            std::env::temp_dir().join(format!("okumahane-recognize-{}.png", std::process::id()));
        gray.save(&processed).expect("write processed page");

        let catalog = catalog_handle(&empty_base_dir());
        let started = std::time::Instant::now();
        let page = recognize_printed_page(
            catalog.clone(),
            processed.to_string_lossy().into_owned(),
            Some("tr".into()),
            Some(models.clone()),
            CancelToken::new(),
        )
        .expect("recognize");
        let elapsed = started.elapsed();

        // The line export reads the same lines from the same pixels.
        let rgba: Vec<u8> = gray
            .pixels()
            .flat_map(|p| [p[0], p[0], p[0], 255])
            .collect();
        let lines = crate::book_ocr::ocr_page_lines(
            catalog,
            rgba.as_ptr() as u64,
            w,
            h,
            Some("tr".into()),
            Some(models),
        )
        .expect("ocr lines");
        std::fs::remove_file(&processed).ok();
        assert_eq!(page.recognizer_id, PRINTED_RECOGNIZER_ID);
        assert_eq!((page.width, page.height), (w, h));
        let joined_words: Vec<String> = page
            .lines
            .iter()
            .map(|l| {
                l.words
                    .iter()
                    .map(|w| w.text.as_str())
                    .collect::<Vec<_>>()
                    .join(" ")
            })
            .collect();
        let line_texts: Vec<String> = lines.iter().map(|l| l.text.trim().to_string()).collect();
        eprintln!("printed recognizer {w}x{h} in {elapsed:?}: {joined_words:?}");
        let normalise = |s: &str| s.split_whitespace().collect::<Vec<_>>().join(" ");
        assert_eq!(
            joined_words
                .iter()
                .map(|s| normalise(s))
                .collect::<Vec<_>>(),
            line_texts.iter().map(|s| normalise(s)).collect::<Vec<_>>()
        );

        let mut matched = 0;
        for word in page.lines.iter().flat_map(|l| &l.words) {
            let Some((_, want)) = truth.iter().find(|(t, _)| *t == word.text) else {
                eprintln!("no source word for {:?}", word.text);
                continue;
            };
            let mut got = [f32::MAX, f32::MAX, f32::MIN, f32::MIN];
            for p in word.quad.corners() {
                got[0] = got[0].min(p.x);
                got[1] = got[1].min(p.y);
                got[2] = got[2].max(p.x);
                got[3] = got[3].max(p.y);
            }
            let iw = (got[2].min(want[2]) - got[0].max(want[0])).max(0.0);
            let ih = (got[3].min(want[3]) - got[1].max(want[1])).max(0.0);
            let area = |r: [f32; 4]| (r[2] - r[0]) * (r[3] - r[1]);
            let iou = iw * ih / (area(got) + area(*want) - iw * ih);
            eprintln!("{:?}: IoU {iou:.3} got {got:?} want {want:?}", word.text);
            assert!(iou >= 0.8, "{:?}: IoU {iou:.3}", word.text);
            matched += 1;
        }
        assert!(matched >= 5, "only {matched} words matched the source");
    }
}
