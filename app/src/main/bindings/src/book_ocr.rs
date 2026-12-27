//! OCR text lines for a rendered book page.
//!
//! The page arrives as a locked Android bitmap address, so only the pointer
//! crosses the FFI boundary. Lines are returned in detector order with image
//! pixel coordinates; reading order and point conversion belong to the caller.

use std::num::NonZeroUsize;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, PoisonError};

use image::{DynamicImage, Rgb, RgbImage, RgbaImage};
use translator::ocr::{DetectedTextBox, RecognizedTextLine};
use translator::ocr_runtime::{recognizer_script_for_language, route_ppocr_predictions};
use translator::{LanguageCode, PpocrScript};
use translator_ocr::engine::OcrEngine;
use translator_ocr::ppocr::{
    PpocrEngine, PpocrProfile, PpocrRecognizerSpec, PpocrScriptClass, PpocrScriptPrediction,
};

use crate::uniffi_catalog::{CatalogError, CatalogHandle};

/// One recognised text line in image pixels (top-left origin).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OcrLine {
    pub text: String,
    pub x0: f32,
    pub y0: f32,
    pub x1: f32,
    pub y1: f32,
    pub confidence: f32,
}

/// Explicit model files for the PP-OCRv5 Latin recognizer, which reads
/// Turkish letters more reliably than the catalog's default recognizer.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LatinV5Models {
    pub detector_path: String,
    pub recognizer_path: String,
    pub keys_path: String,
}

/// Engine built from explicit Latin v5 files, reused while the same files are
/// requested so each page does not reload the models. Both caches tolerate a
/// poisoned lock: the cached value is either a complete engine or `None`, so a
/// panic elsewhere never leaves it half-written.
static LATIN_V5_ENGINE: Mutex<Option<(LatinV5Models, Arc<PpocrEngine>)>> = Mutex::new(None);

/// Catalog-driven engine; it keeps the last loaded engine warm and reloads
/// only when the installed OCR packs change.
static CATALOG_ENGINE: Mutex<Option<OcrEngine>> = Mutex::new(None);

/// Largest image area, in pixels, the text detector is run on.
///
/// The detector's working memory grows with the area it reads (about 110
/// bytes per pixel: a 1927 × 2601 newspaper page took 550 MB), and the engine
/// keeps that memory while it stays loaded. A larger page is detected on a
/// copy scaled down to this area and its boxes are scaled back, so
/// recognition still reads every line from the full-resolution page.
/// Measured on the Mac host with the app's models: word F1 on seven digital
/// pages rendered at 200 dpi 0.9753 at full size, 0.9756 at this bound; the
/// Kraken path's CER on the 30 S3 pages 0.0556 at full size, 0.0544 here,
/// with the peak resident memory of that run 757 MB → 443 MB. A book page
/// drawn for the Ottoman recognizer at 150 dpi (6 × 9 in, 1.2 MP) is
/// detected at its own size.
pub(crate) const DETECTOR_MAX_PIXELS: u64 = 1225 * 1225;

/// The size the detector reads a `width` × `height` image at: the image's own
/// size when its area is at most `max_pixels`, otherwise the same aspect
/// scaled down so the area is at most `max_pixels`.
pub(crate) fn detector_size(width: u32, height: u32, max_pixels: u64) -> (u32, u32) {
    let area = u64::from(width) * u64::from(height);
    if area <= max_pixels {
        return (width, height);
    }
    let scale = (max_pixels as f64 / area as f64).sqrt();
    // Flooring keeps the area at or below the bound; a side never drops to 0.
    let w = ((f64::from(width) * scale).floor() as u32).max(1);
    let h = ((f64::from(height) * scale).floor() as u32).max(1);
    (w, h)
}

/// Detects the text boxes of `image` with `engine`, in `image`'s pixel
/// coordinates, running the detector on at most [`DETECTOR_MAX_PIXELS`].
pub(crate) fn detect_page_boxes(
    engine: &PpocrEngine,
    image: &DynamicImage,
) -> Result<Vec<DetectedTextBox>, translator::api::TranslatorError> {
    detect_boxes_within(engine, image, DETECTOR_MAX_PIXELS)
}

/// [`detect_page_boxes`] with the detector reading at most `max_pixels`.
pub(crate) fn detect_boxes_within(
    engine: &PpocrEngine,
    image: &DynamicImage,
    max_pixels: u64,
) -> Result<Vec<DetectedTextBox>, translator::api::TranslatorError> {
    let (width, height) = (image.width(), image.height());
    let (det_w, det_h) = detector_size(width, height, max_pixels);
    if (det_w, det_h) == (width, height) {
        return engine.detect_only_image(image, PpocrProfile::Still);
    }
    let small = image.resize_exact(det_w, det_h, image::imageops::FilterType::Triangle);
    let boxes = engine.detect_only_image(&small, PpocrProfile::Still)?;
    drop(small);
    let (sx, sy) = (width as f32 / det_w as f32, height as f32 / det_h as f32);
    Ok(boxes
        .iter()
        .map(|b| to_full_size(b.scaled_xy(sx, sy), width, height))
        .collect())
}

/// Strips the script classifier reads in one batch.
///
/// The classifier reads every strip it is given in one batch, and the batch's
/// working memory grows with the strip count (measured on the Mac host: the
/// 165 strips of a newspaper spread took 137 MB). Each strip is labelled on
/// its own, so batches of this size give the same labels.
pub(crate) const CLASSIFIER_BATCH: usize = 16;

/// The script prediction of each of `boxes` (1:1), read in batches of
/// [`CLASSIFIER_BATCH`] strips.
pub(crate) fn classify_page_boxes(
    engine: &PpocrEngine,
    image: &DynamicImage,
    boxes: &[DetectedTextBox],
) -> Result<Vec<Option<PpocrScriptPrediction>>, translator::api::TranslatorError> {
    let mut predictions = Vec::with_capacity(boxes.len());
    for batch in boxes.chunks(CLASSIFIER_BATCH) {
        predictions.extend(engine.classify_text_boxes_image(image, batch, None)?);
    }
    Ok(predictions)
}

/// Keeps a scaled box's pixel rectangle inside the `width` × `height` image
/// and at least one pixel wide and high.
fn to_full_size(mut b: DetectedTextBox, width: u32, height: u32) -> DetectedTextBox {
    let right = b.rect.right.clamp(1, width.max(1));
    let bottom = b.rect.bottom.clamp(1, height.max(1));
    b.rect.left = b.rect.left.min(right - 1);
    b.rect.top = b.rect.top.min(bottom - 1);
    b.rect.right = right;
    b.rect.bottom = bottom;
    b
}

/// Runs detection and recognition on one page bitmap.
///
/// `pixels_addr` must point to `width * height * 4` readable bytes of a
/// locked `ARGB_8888` bitmap (RGBA byte order in memory) that stays locked
/// for the duration of the call. With `latin_v5` and a language, every line is
/// read with the Latin v5 recognizer; without a language, Latin lines are and
/// lines of other scripts go to the catalog engine (see `recognize_lines`).
/// Without `latin_v5`, the catalog engine reads lines with the recognizer for
/// `language_code`, or routes each line by script when no language is given.
/// Blank lines are dropped.
#[uniffi::export]
pub fn ocr_page_lines(
    catalog: Arc<CatalogHandle>,
    pixels_addr: u64,
    width: u32,
    height: u32,
    language_code: Option<String>,
    latin_v5: Option<LatinV5Models>,
) -> Result<Vec<OcrLine>, CatalogError> {
    if pixels_addr == 0 {
        return Err(CatalogError::Other {
            reason: "page bitmap address is null".to_string(),
        });
    }
    let len = (width as usize) * (height as usize) * 4;
    // SAFETY: the caller guarantees `len` readable bytes at `pixels_addr` for
    // the duration of this call (a locked bitmap of these dimensions).
    let bytes = unsafe { std::slice::from_raw_parts(pixels_addr as *const u8, len) }.to_vec();
    let image = rgba_image(bytes, width, height)?;
    let (lines, _) = recognize_lines(&catalog, &image, language_code, latin_v5, &|| false)?;
    Ok(to_ocr_lines(lines))
}

/// Loads the engines [`recognize_lines`] reads a page with, so a model that
/// cannot load is reported apart from a failure while a page is read. The
/// engines stay cached, so the read that follows reuses them. With
/// `latin_v5` only the Latin v5 engine is needed: the catalog engine that
/// routes other scripts beside it is optional there.
pub(crate) fn load_engines(
    catalog: &CatalogHandle,
    latin_v5: Option<&LatinV5Models>,
) -> Result<(), CatalogError> {
    let threads = catalog.session().cpu_topology().performance_cores();
    match latin_v5 {
        Some(models) => latin_v5_engine(models.clone(), threads).map(drop),
        None => catalog_engine(catalog, threads).map(drop),
    }
}

/// Detects and recognises the text lines of one page image in a single pass,
/// with the recognizer script used for each line (1:1 with the lines).
///
/// With `latin_v5` and a language, every line is read with the Latin v5
/// recognizer. With `latin_v5` and no language, the catalog engine's script
/// classifier routes each line: Latin lines are read with Latin v5, lines of
/// another installed script with the catalog engine, and lines of a script
/// with no installed recognizer are left unread (`latin_v5_line_routes`).
/// Without `latin_v5`, the catalog engine reads lines with the recognizer for
/// `language_code`, or routes each line by script when no language is given.
/// Dropped boxes come back as lines with empty text.
///
/// `cancelled` is polled between detection, script routing and recognition;
/// when it returns true the call ends with `CatalogError::Cancelled`. The
/// engine stages themselves run to completion.
pub(crate) fn recognize_lines(
    catalog: &CatalogHandle,
    image: &DynamicImage,
    language_code: Option<String>,
    latin_v5: Option<LatinV5Models>,
    cancelled: &dyn Fn() -> bool,
) -> Result<(Vec<RecognizedTextLine>, Vec<PpocrScript>), CatalogError> {
    let (mut lines, scripts) =
        recognize_engine_lines(catalog, image, language_code, latin_v5, cancelled)?;
    for (line, script) in lines.iter_mut().zip(&scripts) {
        if *script == PpocrScript::Arabic {
            line.text = restore_eastern_digit_runs(&line.text);
        }
    }
    Ok((lines, scripts))
}

/// Detection and recognition as the engine returns them, before the
/// Arabic-script digit order is restored.
fn recognize_engine_lines(
    catalog: &CatalogHandle,
    image: &DynamicImage,
    language_code: Option<String>,
    latin_v5: Option<LatinV5Models>,
    cancelled: &dyn Fn() -> bool,
) -> Result<(Vec<RecognizedTextLine>, Vec<PpocrScript>), CatalogError> {
    let check = || {
        if cancelled() {
            Err(CatalogError::Cancelled)
        } else {
            Ok(())
        }
    };
    // An Ottoman engine still loaded from an earlier page leaves memory first,
    // so the two engines' working memory is never resident together.
    #[cfg(feature = "ota")]
    crate::ota::ocr::release_loaded_engines();
    let threads = catalog.session().cpu_topology().performance_cores();
    match latin_v5 {
        Some(models) => {
            let latin = latin_v5_engine(models, threads)?;
            let boxes = detect_page_boxes(&latin, image)?;
            check()?;
            // A given language is a Latin one: the Latin v5 files are passed only for the
            // quality pack's languages. Without one the page may hold other scripts, which the
            // catalog engine classifies and reads; the Latin v5 recognizer reads Latin lines only.
            let (routes, other) = match language_code {
                Some(_) => (vec![Some(PpocrScript::Latin); boxes.len()], None),
                None => {
                    let other = catalog_engine(catalog, threads).ok();
                    let routes = match &other {
                        Some(engine) => latin_v5_page_routes(engine, image, &boxes),
                        None => vec![Some(PpocrScript::Latin); boxes.len()],
                    };
                    (routes, other)
                }
            };
            check()?;
            recognize_routed(&latin, other.as_deref(), image, &boxes, &routes, &check)
        }
        None => {
            let snapshot = catalog.snapshot();
            let engine = catalog_engine(catalog, threads)?;
            let boxes = detect_page_boxes(&engine, image)?;
            check()?;
            let scripts = match language_code {
                Some(code) => {
                    let script =
                        recognizer_script_for_language(&snapshot, &LanguageCode::from(code))?;
                    vec![script; boxes.len()]
                }
                None => {
                    let predictions = classify_page_boxes(&engine, image, &boxes)?;
                    match route_ppocr_predictions(&engine, &predictions, &boxes) {
                        Ok(scripts) => scripts,
                        // The script classifier can leave every strip of a clean printed page
                        // unlabelled; the page is then read with the one recognizer that can be
                        // chosen without a label instead of failing as unreadable.
                        Err(err) => {
                            let installed: Vec<PpocrScript> = engine.installed_scripts().collect();
                            match unclassified_page_script(&installed) {
                                Some(script) => vec![script; boxes.len()],
                                None => return Err(err.into()),
                            }
                        }
                    }
                }
            };
            check()?;
            warm_recognizers(&engine, &scripts)?;
            let lines = engine.recognize_text_in_boxes_image(
                image,
                &boxes,
                &scripts,
                PpocrProfile::Still,
                None,
            )?;
            Ok((lines, scripts))
        }
    }
}

/// The catalog's OCR engine, loaded once and kept warm until the installed
/// OCR packs change.
fn catalog_engine(
    catalog: &CatalogHandle,
    threads: NonZeroUsize,
) -> Result<Arc<PpocrEngine>, CatalogError> {
    let snapshot = catalog.snapshot();
    Ok(CATALOG_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .get_or_insert_with(|| OcrEngine::new(threads))
        .engine(&snapshot)?)
}

/// The recognizer script of each detected strip of a page read with the
/// Latin v5 recognizer and no known language, `None` for a strip left unread.
///
/// The catalog engine's script classifier labels the strips and its router
/// picks an installed recognizer for each. When the classifier is missing or
/// fails, every strip is Latin, as before classification existed.
fn latin_v5_page_routes(
    catalog_engine: &PpocrEngine,
    image: &DynamicImage,
    boxes: &[DetectedTextBox],
) -> Vec<Option<PpocrScript>> {
    let all_latin = || vec![Some(PpocrScript::Latin); boxes.len()];
    let Ok(predictions) = classify_page_boxes(catalog_engine, image, boxes) else {
        return all_latin();
    };
    let classes: Vec<Option<PpocrScriptClass>> =
        predictions.iter().map(|p| p.map(|p| p.class)).collect();
    // A router error means no strip got an installed recognizer's label; the
    // classes still tell which strips are not Latin.
    let routed = route_ppocr_predictions(catalog_engine, &predictions, boxes)
        .unwrap_or_else(|_| vec![PpocrScript::Latin; boxes.len()]);
    latin_v5_line_routes(&classes, &routed)
}

/// Keeps the Latin recognizer away from text it cannot read.
///
/// The script classifier labels some Turkish lines as Cyrillic (measured on a
/// printed Turkish page: two of seven lines at 85–89 %), so a Cyrillic label
/// is not trusted on a page read with the Latin v5 recognizer: such a strip
/// is read as Latin. Any other foreign label is: a strip with one but routed
/// to Latin (no recognizer for its script is installed) is left unread. On a
/// page where at least half of the classified strips carry a trusted foreign
/// label, an unclassified strip routed to Latin is left unread too: reading it
/// as Latin gives letters that are not on the page. Every other strip keeps
/// its route.
pub(crate) fn latin_v5_line_routes(
    classes: &[Option<PpocrScriptClass>],
    routed: &[PpocrScript],
) -> Vec<Option<PpocrScript>> {
    let foreign_class =
        |c: PpocrScriptClass| !matches!(c, PpocrScriptClass::Latin | PpocrScriptClass::Cyrillic);
    let classified = classes.iter().filter(|c| c.is_some()).count();
    let foreign = classes
        .iter()
        .filter(|c| c.is_some_and(foreign_class))
        .count();
    let foreign_page = classified > 0 && foreign * 2 >= classified;
    classes
        .iter()
        .zip(routed)
        .map(|(class, &script)| {
            let script = match script {
                PpocrScript::Cyrillic | PpocrScript::Eslav => PpocrScript::Latin,
                other => other,
            };
            let unreadable = script == PpocrScript::Latin
                && match class {
                    Some(class) => foreign_class(*class),
                    None => foreign_page,
                };
            (!unreadable).then_some(script)
        })
        .collect()
}

/// Recognises each strip with the engine of its route: Latin strips with the
/// Latin v5 recognizer, other scripts with the catalog engine. A strip without
/// a route, or of another script when the catalog engine is not loaded, comes
/// back as an empty line, so the output stays 1:1 with `boxes`.
fn recognize_routed(
    latin: &PpocrEngine,
    other: Option<&PpocrEngine>,
    image: &DynamicImage,
    boxes: &[DetectedTextBox],
    routes: &[Option<PpocrScript>],
    check: &dyn Fn() -> Result<(), CatalogError>,
) -> Result<(Vec<RecognizedTextLine>, Vec<PpocrScript>), CatalogError> {
    let mut lines: Vec<RecognizedTextLine> = boxes.iter().map(empty_line).collect();
    let scripts: Vec<PpocrScript> = routes
        .iter()
        .map(|route| route.unwrap_or(PpocrScript::Latin))
        .collect();
    let latin_strips: Vec<usize> = (0..boxes.len())
        .filter(|&i| routes[i] == Some(PpocrScript::Latin))
        .collect();
    recognize_strips(latin, image, boxes, &scripts, &latin_strips, &mut lines)?;
    if let Some(other) = other {
        let other_strips: Vec<usize> = (0..boxes.len())
            .filter(|&i| routes[i].is_some_and(|s| s != PpocrScript::Latin))
            .collect();
        if !other_strips.is_empty() {
            check()?;
            recognize_strips(other, image, boxes, &scripts, &other_strips, &mut lines)?;
        }
    }
    Ok((lines, scripts))
}

/// Loads the recognizer of each script in `scripts` before a page is read
/// with them. The engine loads recognizers on first use, so without this a
/// recognizer or keys file that cannot load would fail in the middle of the
/// read and look like a failure of loaded models. A recognizer that cannot
/// load is reported as a missing asset: a new download of the pack fixes it.
/// A loaded recognizer stays loaded, so a later call reads one blank strip.
pub(crate) fn warm_recognizers(
    engine: &PpocrEngine,
    scripts: &[PpocrScript],
) -> Result<(), CatalogError> {
    let blank = DynamicImage::ImageRgb8(RgbImage::from_pixel(
        WARM_STRIP_WIDTH,
        WARM_STRIP_HEIGHT,
        Rgb([255, 255, 255]),
    ));
    let mut warmed: Vec<PpocrScript> = Vec::new();
    for &script in scripts {
        if warmed.contains(&script) {
            continue;
        }
        engine
            .recognize_strip_firings(&blank, script)
            .map_err(|err| CatalogError::MissingAsset {
                reason: format!(
                    "OCR recognizer for {} cannot load: {}",
                    script.as_slug(),
                    err.message
                ),
            })?;
        warmed.push(script);
    }
    Ok(())
}

/// Size of the blank strip [`warm_recognizers`] reads: the recognizer's
/// input height and a short line.
const WARM_STRIP_WIDTH: u32 = 96;
const WARM_STRIP_HEIGHT: u32 = 48;

/// Recognises the strips at `indices` with `engine` and stores each line at
/// its strip's place in `lines`.
fn recognize_strips(
    engine: &PpocrEngine,
    image: &DynamicImage,
    boxes: &[DetectedTextBox],
    scripts: &[PpocrScript],
    indices: &[usize],
    lines: &mut [RecognizedTextLine],
) -> Result<(), CatalogError> {
    if indices.is_empty() {
        return Ok(());
    }
    let picked: Vec<DetectedTextBox> = indices.iter().map(|&i| boxes[i].clone()).collect();
    let picked_scripts: Vec<PpocrScript> = indices.iter().map(|&i| scripts[i]).collect();
    warm_recognizers(engine, &picked_scripts)?;
    let read = engine.recognize_text_in_boxes_image(
        image,
        &picked,
        &picked_scripts,
        PpocrProfile::Still,
        None,
    )?;
    for (&i, line) in indices.iter().zip(read) {
        lines[i] = line;
    }
    Ok(())
}

/// translator-rs revision whose RTL rule `restore_eastern_digit_runs` undoes.
#[cfg(test)]
pub(crate) const UPSTREAM_DIGIT_RULE_REV: &str = "3f0c4d122c6cde8bf5dab99076d9264755166c6f";

/// The line of a strip left unread: the strip's box with no text.
fn empty_line(strip: &DetectedTextBox) -> RecognizedTextLine {
    RecognizedTextLine {
        rect: strip.rect,
        oriented_box: strip.oriented_box,
        text: String::new(),
        confidence: 0.0,
        source_code: None,
        firings: Vec::new(),
        visual_firings: Vec::new(),
    }
}

/// Puts Arabic-Indic (U+0660–U+0669) and Extended Arabic-Indic (Persian,
/// U+06F0–U+06F9) digit runs of an RTL recognizer line back in reading
/// order.
///
/// The engine turns a right-to-left line from visual into logical order by
/// keeping only ASCII letters and digits (and a few shared signs) forward
/// and reversing everything else, so each of these digits is reversed on its
/// own and a printed `١٣٢٦` arrives as `٦٢٣١`. Numbers are written left to
/// right in Arabic script, so every maximal run of these digits, with a
/// single separator (`. , : /`, U+066B, U+066C) between two of them kept
/// inside the run, is reversed back. A dash is not such a separator: in
/// right-to-left print a range such as `١٣٢٦-١٣٢٧` has its first number on
/// the right (Unicode bidi rule W4 joins a dash only between European
/// digits), so each number of a range is restored on its own. Applied once
/// to engine output only: applying it to correct text would reverse the
/// numbers.
///
/// Precondition: the engine's visual-to-logical rule of translator-ocr
/// revision `UPSTREAM_DIGIT_RULE_REV` (`ppocr::reverse_visual_to_logical`,
/// crate-private). If an upstream update keeps these digits forward itself,
/// this step reverses them again; the `ota::ocr` test
/// `upstream_digit_rule_revision_is_pinned` fails on any translator-rs
/// revision change in `Cargo.lock`, so the rule is re-checked first.
pub fn restore_eastern_digit_runs(text: &str) -> String {
    fn eastern(c: char) -> bool {
        ('\u{0660}'..='\u{0669}').contains(&c) || ('\u{06F0}'..='\u{06F9}').contains(&c)
    }
    fn separator(c: char) -> bool {
        matches!(c, '.' | ',' | ':' | '/' | '\u{066B}' | '\u{066C}')
    }
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < chars.len() {
        if !eastern(chars[i]) {
            out.push(chars[i]);
            i += 1;
            continue;
        }
        let mut j = i + 1;
        while j < chars.len()
            && (eastern(chars[j])
                || (separator(chars[j]) && chars.get(j + 1).is_some_and(|&c| eastern(c))))
        {
            j += 1;
        }
        out.extend(chars[i..j].iter().rev());
        i = j;
    }
    out
}

/// The recognizer for a page whose text strips the script classifier left
/// unlabelled: Latin when installed (the app's printed default), otherwise the
/// only installed recognizer. With several non-Latin recognizers there is no
/// safe choice and the page stays unread.
fn unclassified_page_script(installed: &[PpocrScript]) -> Option<PpocrScript> {
    if installed.contains(&PpocrScript::Latin) {
        Some(PpocrScript::Latin)
    } else if let [only] = installed {
        Some(*only)
    } else {
        None
    }
}

/// Drops both cached OCR engines so their models leave memory; the next
/// `ocr_page_lines` call loads them again. A call already running keeps its
/// own reference to the engine and finishes normally.
#[uniffi::export]
pub fn release_book_ocr_cache() {
    release_page_engines();
    #[cfg(feature = "ota")]
    crate::ota::ocr::release_engine();
}

/// Drops the cached engines of this module (the catalog engine and the Latin
/// v5 engine). The Ottoman engines call it before they load, so a page read
/// by an Ottoman engine never has this module's engines and their working
/// memory resident beside it. A call already running keeps its own reference.
pub(crate) fn release_page_engines() {
    *LATIN_V5_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner) = None;
    *CATALOG_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner) = None;
}

pub(crate) fn latin_v5_engine(
    models: LatinV5Models,
    threads: NonZeroUsize,
) -> Result<Arc<PpocrEngine>, CatalogError> {
    let mut cache = LATIN_V5_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner);
    if let Some((cached_models, engine)) = cache.as_ref()
        && *cached_models == models
    {
        return Ok(engine.clone());
    }
    for path in [
        &models.detector_path,
        &models.recognizer_path,
        &models.keys_path,
    ] {
        if !Path::new(path).is_file() {
            return Err(CatalogError::MissingAsset {
                reason: format!("OCR model file missing: {path}"),
            });
        }
    }
    let spec = PpocrRecognizerSpec {
        script: PpocrScript::Latin,
        model_path: PathBuf::from(&models.recognizer_path),
        keys_path: PathBuf::from(&models.keys_path),
    };
    let engine = Arc::new(PpocrEngine::load(
        Path::new(&models.detector_path),
        None,
        None,
        vec![spec],
        threads,
        None,
    )?);
    *cache = Some((models, engine.clone()));
    Ok(engine)
}

/// Wraps tightly packed RGBA bytes as an image, rejecting buffers whose
/// length does not match the stated dimensions.
fn rgba_image(bytes: Vec<u8>, width: u32, height: u32) -> Result<DynamicImage, CatalogError> {
    let expected = (width as usize) * (height as usize) * 4;
    if width == 0 || height == 0 || bytes.len() != expected {
        return Err(CatalogError::Other {
            reason: format!(
                "page bitmap {width}x{height} needs {expected} RGBA bytes, got {}",
                bytes.len()
            ),
        });
    }
    RgbaImage::from_raw(width, height, bytes)
        .map(DynamicImage::ImageRgba8)
        .ok_or_else(|| CatalogError::Other {
            reason: format!("page bitmap {width}x{height} could not be wrapped"),
        })
}

/// Keeps non-blank lines in their input order; the recognizer reports
/// dropped boxes as empty text so the output stays 1:1 with detection.
fn to_ocr_lines(lines: Vec<RecognizedTextLine>) -> Vec<OcrLine> {
    lines
        .into_iter()
        .filter(|line| !line.text.trim().is_empty())
        .map(|line| OcrLine {
            x0: line.rect.left as f32,
            y0: line.rect.top as f32,
            x1: line.rect.right as f32,
            y1: line.rect.bottom as f32,
            confidence: line.confidence,
            text: line.text,
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::book_translate::test_support::{catalog_handle, empty_base_dir};
    use translator::{OrientedRect, Rect};

    #[test]
    fn detector_reads_at_most_the_pixel_bound() {
        // Rendered page sizes the app sends: the Takvîm-i Vekâyi newspaper
        // page and spread, a scanned A4 page at the 2600 px edge, a square page.
        for (w, h) in [
            (1927, 2601),
            (2600, 1786),
            (1560, 2600),
            (2600, 2600),
            (2600, 1),
        ] {
            let (dw, dh) = detector_size(w, h, DETECTOR_MAX_PIXELS);
            assert!(
                u64::from(dw) * u64::from(dh) <= DETECTOR_MAX_PIXELS,
                "{w}x{h} -> {dw}x{dh}"
            );
            assert!(dw >= 1 && dh >= 1 && dw <= w && dh <= h);
            let (aspect, scaled) = (w as f32 / h as f32, dw as f32 / dh as f32);
            assert!(
                dh == 1 || (aspect - scaled).abs() / aspect < 0.01,
                "{w}x{h} -> {dw}x{dh}"
            );
        }
        // Scaling down keeps nearly all of the bound, not a coarse fraction of it.
        let (dw, dh) = detector_size(2600, 2600, DETECTOR_MAX_PIXELS);
        assert!(u64::from(dw) * u64::from(dh) > DETECTOR_MAX_PIXELS * 99 / 100);
    }

    #[test]
    fn detector_keeps_small_pages_at_their_own_size() {
        // A 6 x 9 in page drawn at 150 dpi for the Ottoman recognizer, and the bound itself.
        assert_eq!(detector_size(900, 1350, DETECTOR_MAX_PIXELS), (900, 1350));
        assert_eq!(detector_size(1225, 1225, DETECTOR_MAX_PIXELS), (1225, 1225));
        assert_eq!(detector_size(1226, 1225, DETECTOR_MAX_PIXELS), (1225, 1224));
    }

    #[test]
    fn scaled_box_stays_inside_the_page() {
        let rect = Rect {
            left: 1040,
            top: 1400,
            right: 1054,
            bottom: 1423,
        };
        let detected = DetectedTextBox {
            rect,
            oriented_box: OrientedRect::axis_aligned(rect),
            tight_box: OrientedRect::axis_aligned(rect),
            contour: Vec::new(),
            score: 0.9,
        };
        let (w, h) = (1927, 2601);
        let (dw, dh) = detector_size(w, h, DETECTOR_MAX_PIXELS);
        // The box touches the detector image's right and bottom edges.
        assert_eq!((dw, dh), (1054, 1423));
        let full = to_full_size(
            detected.scaled_xy(w as f32 / dw as f32, h as f32 / dh as f32),
            w,
            h,
        );
        assert!(full.rect.right <= w && full.rect.bottom <= h);
        assert!(full.rect.left < full.rect.right && full.rect.top < full.rect.bottom);
    }

    fn line(text: &str, left: u32, top: u32, confidence: f32) -> RecognizedTextLine {
        let rect = Rect {
            left,
            top,
            right: left + 100,
            bottom: top + 20,
        };
        RecognizedTextLine {
            rect,
            oriented_box: OrientedRect::axis_aligned(rect),
            text: text.to_string(),
            confidence,
            source_code: None,
            firings: Vec::new(),
            visual_firings: Vec::new(),
        }
    }

    #[test]
    fn release_drops_catalog_engine_even_after_poison() {
        let threads = NonZeroUsize::new(1).expect("one thread");
        *CATALOG_ENGINE
            .lock()
            .unwrap_or_else(PoisonError::into_inner) = Some(OcrEngine::new(threads));
        // A panic while holding the lock poisons it; release must still work.
        let poisoner = std::thread::spawn(|| {
            let _guard = CATALOG_ENGINE
                .lock()
                .unwrap_or_else(PoisonError::into_inner);
            panic!("poison the catalog engine lock");
        });
        assert!(poisoner.join().is_err());
        assert!(CATALOG_ENGINE.is_poisoned());

        release_book_ocr_cache();

        let emptied = CATALOG_ENGINE
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .is_none();
        CATALOG_ENGINE.clear_poison();
        assert!(emptied);
    }

    #[test]
    fn eastern_digit_runs_return_to_reading_order() {
        // Engine output for a line printed "سنه ١٣٢٦" and "سنه ۱۳۲۶".
        assert_eq!(restore_eastern_digit_runs("سنه ٦٢٣١"), "سنه ١٣٢٦");
        assert_eq!(restore_eastern_digit_runs("سنه ۶۲۳۱"), "سنه ۱۳۲۶");
        // Separators between digits stay inside the number.
        assert_eq!(restore_eastern_digit_runs("٥٫٦٢٣١"), "١٣٢٦٫٥");
        assert_eq!(restore_eastern_digit_runs("٣/٢١ ماده"), "١٢/٣ ماده");
        // A dash between two numbers is a range, not part of one number: the
        // first number stands on the right in print, so visual "١٣٢٧-١٣٢٦"
        // (engine output "٦٢٣١-٧٢٣١") reads "١٣٢٦-١٣٢٧".
        assert_eq!(restore_eastern_digit_runs("٦٢٣١-٧٢٣١"), "١٣٢٦-١٣٢٧");
        // Two numbers keep their own places; ASCII digits are already right.
        assert_eq!(restore_eastern_digit_runs("٤٣ و ٢١"), "٣٤ و ١٢");
        assert_eq!(restore_eastern_digit_runs("سنه 1326"), "سنه 1326");
        assert_eq!(restore_eastern_digit_runs("ماده ٣."), "ماده ٣.");
        assert_eq!(restore_eastern_digit_runs(""), "");
    }

    #[test]
    fn latin_v5_leaves_strips_of_a_script_without_recognizer_unread() {
        use PpocrScriptClass as C;
        // An Arabic page with only the Latin recognizer installed: the router
        // sends every strip to Latin, none may be read with it.
        let classes = [Some(C::Arabic), Some(C::Arabic), None, Some(C::Arabic)];
        let routed = [PpocrScript::Latin; 4];
        assert_eq!(latin_v5_line_routes(&classes, &routed), vec![None; 4]);
    }

    #[test]
    fn latin_v5_reads_latin_strips_and_routes_installed_scripts() {
        use PpocrScriptClass as C;
        let classes = [Some(C::Latin), Some(C::Arabic), None, Some(C::Latin)];
        let routed = [
            PpocrScript::Latin,
            PpocrScript::Arabic,
            PpocrScript::Latin,
            PpocrScript::Latin,
        ];
        assert_eq!(
            latin_v5_line_routes(&classes, &routed),
            vec![
                Some(PpocrScript::Latin),
                Some(PpocrScript::Arabic),
                Some(PpocrScript::Latin),
                Some(PpocrScript::Latin),
            ]
        );
    }

    #[test]
    fn latin_v5_drops_a_latin_misread_on_a_mostly_foreign_page() {
        use PpocrScriptClass as C;
        // Classes as measured on a printed Ottoman page with only the Latin
        // recognizer installed: the unclassified strips are not read as Latin.
        let classes = [
            None,
            Some(C::Arabic),
            Some(C::Arabic),
            None,
            Some(C::Latin),
            Some(C::Arabic),
        ];
        let routed = [PpocrScript::Latin; 6];
        assert_eq!(
            latin_v5_line_routes(&classes, &routed),
            vec![None, None, None, None, Some(PpocrScript::Latin), None]
        );
    }

    #[test]
    fn latin_v5_reads_turkish_lines_labelled_cyrillic() {
        use PpocrScriptClass as C;
        // Classes as measured on a printed Turkish page; with a Cyrillic
        // recognizer installed the router would send two lines to it.
        let classes = [
            None,
            Some(C::Cyrillic),
            Some(C::Cyrillic),
            None,
            Some(C::Latin),
        ];
        let routed = [
            PpocrScript::Latin,
            PpocrScript::Cyrillic,
            PpocrScript::Eslav,
            PpocrScript::Latin,
            PpocrScript::Latin,
        ];
        assert_eq!(
            latin_v5_line_routes(&classes, &routed),
            vec![Some(PpocrScript::Latin); 5]
        );
    }

    #[test]
    fn latin_v5_reads_an_unclassified_latin_page() {
        let classes = [None, None];
        let routed = [PpocrScript::Latin; 2];
        assert_eq!(
            latin_v5_line_routes(&classes, &routed),
            vec![Some(PpocrScript::Latin); 2]
        );
    }

    #[test]
    fn unclassified_page_reads_latin_when_installed() {
        let installed = [PpocrScript::Arabic, PpocrScript::Latin];
        assert_eq!(
            unclassified_page_script(&installed),
            Some(PpocrScript::Latin)
        );
    }

    #[test]
    fn unclassified_page_reads_the_only_installed_script() {
        assert_eq!(
            unclassified_page_script(&[PpocrScript::Arabic]),
            Some(PpocrScript::Arabic)
        );
    }

    #[test]
    fn unclassified_page_without_a_choice_stays_an_error() {
        assert_eq!(unclassified_page_script(&[]), None);
        assert_eq!(
            unclassified_page_script(&[PpocrScript::Arabic, PpocrScript::Korean]),
            None
        );
    }

    #[test]
    fn rgba_length_mismatch_is_error() {
        let err = rgba_image(vec![0; 2 * 2 * 4 - 1], 2, 2).expect_err("short buffer");
        assert!(matches!(err, CatalogError::Other { .. }), "{err:?}");
        let image = rgba_image(vec![255; 3 * 2 * 4], 3, 2).expect("exact buffer");
        assert_eq!((image.width(), image.height()), (3, 2));
    }

    #[test]
    fn to_ocr_lines_drops_blank_and_keeps_order() {
        let lines = to_ocr_lines(vec![
            line("Birinci", 10, 50, 0.9),
            line("  ", 10, 80, 0.4),
            line("Üçüncü", 5, 20, 0.75),
        ]);
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].text, "Birinci");
        assert_eq!(
            (lines[0].x0, lines[0].y0, lines[0].x1, lines[0].y1),
            (10.0, 50.0, 110.0, 70.0)
        );
        assert_eq!(lines[0].confidence, 0.9);
        assert_eq!(lines[1].text, "Üçüncü");
        assert_eq!(
            (lines[1].x0, lines[1].y0, lines[1].x1, lines[1].y1),
            (5.0, 20.0, 105.0, 40.0)
        );
        assert_eq!(lines[1].confidence, 0.75);
    }

    #[test]
    fn missing_v5_model_is_missing_asset() {
        let catalog = catalog_handle(&empty_base_dir());
        let pixels = [255u8; 4 * 4 * 4];
        let models = LatinV5Models {
            detector_path: "/nonexistent/det.mnn".into(),
            recognizer_path: "/nonexistent/rec.mnn".into(),
            keys_path: "/nonexistent/keys.txt".into(),
        };
        let err = ocr_page_lines(
            catalog,
            pixels.as_ptr() as u64,
            4,
            4,
            Some("tr".into()),
            Some(models),
        )
        .expect_err("missing models");
        assert!(matches!(err, CatalogError::MissingAsset { .. }), "{err:?}");
    }

    /// Renders a synthetic Turkish line and reads it back with the Latin v5
    /// recognizer found under `OKUMAHANE_OCR_MODELS`.
    #[cfg(feature = "pdf")]
    #[test]
    #[ignore = "needs local OCR models"]
    fn latin_v5_reads_rendered_turkish_line() {
        use crate::test_pdf::{TestPage, write_test_pdf};
        use mupdf::{Colorspace, Document, Matrix};

        let base = std::path::PathBuf::from(
            std::env::var("OKUMAHANE_OCR_MODELS").expect("OKUMAHANE_OCR_MODELS"),
        );
        let models = LatinV5Models {
            detector_path: base
                .join("ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn")
                .to_string_lossy()
                .into_owned(),
            recognizer_path: base
                .join("ppocr/PP-OCRv5/latin_PP-OCRv5_mobile_rec_infer_int8.mnn")
                .to_string_lossy()
                .into_owned(),
            keys_path: base
                .join("ppocr/PP-OCRv5/latin_PP-OCRv5_keys.txt")
                .to_string_lossy()
                .into_owned(),
        };

        let mut page = TestPage::a4();
        page.texts.push((72.0, 700.0, 36.0, "Kışın İstanbul"));
        let path = write_test_pdf(&[page]);
        let doc = Document::open(path.to_str().unwrap()).expect("open test pdf");
        let scale = 200.0 / 72.0;
        let pixmap = doc
            .load_page(0)
            .expect("load page")
            .to_pixmap(
                &Matrix::new_scale(scale, scale),
                &Colorspace::device_rgb(),
                false,
                false,
            )
            .expect("render page");
        std::fs::remove_file(&path).ok();
        // An opaque RGB render expanded to RGBA matches a white-filled
        // ARGB_8888 page bitmap; a transparent render would read as black.
        let (width, height) = (pixmap.width(), pixmap.height());
        assert_eq!(pixmap.n(), 3);
        let stride = pixmap.stride() as usize;
        let mut pixels = Vec::with_capacity(width as usize * height as usize * 4);
        for y in 0..height as usize {
            let row = &pixmap.samples()[y * stride..y * stride + width as usize * 3];
            for rgb in row.chunks_exact(3) {
                pixels.extend_from_slice(&[rgb[0], rgb[1], rgb[2], 255]);
            }
        }

        let catalog = catalog_handle(&empty_base_dir());
        let started = std::time::Instant::now();
        let lines = ocr_page_lines(
            catalog.clone(),
            pixels.as_ptr() as u64,
            width,
            height,
            Some("tr".into()),
            Some(models.clone()),
        )
        .expect("ocr");
        let first = started.elapsed();
        let started = std::time::Instant::now();
        let again = ocr_page_lines(
            catalog,
            pixels.as_ptr() as u64,
            width,
            height,
            Some("tr".into()),
            Some(models),
        )
        .expect("ocr cached engine");
        let cached = started.elapsed();
        let text: Vec<&str> = lines.iter().map(|l| l.text.as_str()).collect();
        eprintln!(
            "latin v5 OCR {width}x{height}: first {first:?}, cached {cached:?}, lines {:?}",
            lines
                .iter()
                .map(|l| (l.text.as_str(), l.x0, l.y0, l.x1, l.y1, l.confidence))
                .collect::<Vec<_>>()
        );
        assert_eq!(lines.len(), again.len());
        // The recognizer reliably reads the lowercase Turkish letters but
        // drops the dot of a capital `İ` on some renders, so the word is
        // checked without its first letter.
        let joined = text.join(" ");
        assert!(joined.contains("Kışın"), "{text:?}");
        assert!(joined.contains("stanbul"), "{text:?}");
    }
}
