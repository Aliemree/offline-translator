//! Printed Ottoman (Naskh) page recognition on the strip path: detection,
//! line repair, one dewarped strip per line and the Arabic recognizer's
//! per-character firings. Words, their boxes and their confidence come from
//! the firings in visual order; text leaves in logical (reading) order.
//!
//! Everything runs on the device; the page file is read and nothing is sent
//! anywhere. Errors carry kinds only, never text or file names.

use std::num::NonZeroUsize;
use std::ops::Range;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

use image::{DynamicImage, GrayImage};
use translator::PpocrScript;
use translator::doc_align::{DocumentPoint, DocumentQuad};
use translator::ocr::DetectedTextBox;
use translator::{OrientedRect, Rect};
use translator_ocr::ppocr::{DewarpedStrip, PpocrEngine, PpocrRecognizerSpec, StripChar};

use crate::book_ocr::detect_page_boxes;
use crate::scan::handwriting::{HandwritingOptions, ink_mask, merge_and_split_lines};
use crate::scan::pdf_writer::decode_processed;
use crate::scan::{
    CancelToken, RecognizedLine, RecognizedPage, RecognizedWord, ScanError, TextDirection,
    WordLevel,
};

/// Version prefix stored with every page this path reads; the recognizer
/// file's name follows it, so a page read by another model is told apart.
pub const OTA_OCR_VERSION: &str = "ota-strip-1";

/// Share by which every detected box grows across the line before its strip
/// is cut, split over its two sides. Zero: on the measurement sets any growth
/// costs accuracy (Arabic v5 recognizer, CER at 0 / 0.05 / 0.10 / 0.15:
/// public-domain pages 0.171 / 0.199 / 0.236 / 0.257, synthetic lines
/// 0.179 / 0.190 / 0.203 / 0.221), because the strip takes in ink of the
/// neighbouring lines and its letters shrink. That CER is taken after
/// harakat are removed from both sides, so it says nothing about vowel marks
/// above or below the box; vocalized lines are not covered by it.
pub(crate) const VERTICAL_GROWTH: f32 = 0.0;
/// Lowest word confidence read as is.
pub const OK_THRESHOLD: f32 = 0.80;
/// Word confidence below which a word is unreadable.
pub const UNREADABLE_THRESHOLD: f32 = 0.45;
/// A gap between two neighbouring letters of a word longer than this many
/// median letter gaps of the line marks a possibly dropped letter.
pub const GAP_FACTOR: f32 = 2.5;
/// Word levels of the strip path: the scanner's word-level rule with the
/// thresholds above, no ruled-paper removal and no word list.
pub(crate) const LEVEL_OPTIONS: HandwritingOptions = HandwritingOptions {
    remove_rules: false,
    ok_threshold: OK_THRESHOLD,
    unreadable_threshold: UNREADABLE_THRESHOLD,
    gap_factor: GAP_FACTOR,
};
/// Smallest luma spread between a strip's 1st and 95th percentile for its
/// letter rows to be measured.
const MIN_INK_CONTRAST: u8 = 48;
/// Widest strip piece read in one pass, in strip pixels at the recognizer's
/// 48 px height: the recognizer reads long lines less reliably, so wider
/// strips are cut at blank columns, as the book OCR path does.
const MAX_CHUNK_WIDTH: u32 = 960;

/// Model files of the strip path: the PP-OCR detector and an Arabic-script
/// recognizer with its key list.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OtaOcrModels {
    pub detector: String,
    pub recognizer: String,
    pub keys: String,
}

/// Engine built from the last requested model files, kept while the same
/// files are asked for. The cached value is a complete engine or `None`, so
/// a poisoned lock is safe to reuse; a running call keeps its own reference.
/// The lock is never held while models load.
static OTA_ENGINE: Mutex<Option<(OtaOcrModels, Arc<PpocrEngine>)>> = Mutex::new(None);

/// Number of `release_engine` calls so far. An engine whose load began
/// before a release is used by its caller but not cached, so a release
/// during a load still leaves memory free afterwards.
static RELEASES: AtomicU64 = AtomicU64::new(0);

/// Held while an engine loads, so two calls for the same models load it
/// once: the second waits here and then takes the cached engine. This holds
/// unless `release_engine` runs during the load (the loaded engine is then
/// not cached and a waiter loads its own) or a call asks for other models
/// (it replaces the cache while older engines are still in use). A waiter
/// checks its cancel token once it holds the lock, not while it waits.
/// `release_engine` does not take it.
static LOADING: Mutex<()> = Mutex::new(());

/// [`release_engine`] when the strip path's or the Kraken path's engine is
/// cached; nothing otherwise, so a load in progress is not kept from caching.
pub(crate) fn release_loaded_engines() {
    let loaded = OTA_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .is_some();
    if loaded || super::kraken::engine_loaded() {
        release_engine();
    }
}

/// Drops the cached engines of the strip path and the Kraken path so their
/// models leave memory. It does not wait for a model load in progress.
pub(crate) fn release_engine() {
    RELEASES.fetch_add(1, Ordering::SeqCst);
    *OTA_ENGINE.lock().unwrap_or_else(PoisonError::into_inner) = None;
    super::kraken::release_engine();
}

/// One word of a strip: logical text, its span along the strip in strip
/// pixels (visual left to right), the lowest letter score and whether a
/// letter gap inside it is suspiciously wide.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct WordSpan {
    pub text: String,
    pub x0: f32,
    pub x1: f32,
    pub confidence: f32,
    pub gap_suspect: bool,
}

/// Level of a word from its confidence through the scanner's shared rule
/// ([`crate::scan::word_level`]) with [`LEVEL_OPTIONS`]: `Ok` from
/// `OK_THRESHOLD` up unless a letter gap is suspect, `Unreadable` below
/// `UNREADABLE_THRESHOLD`, `Check` between.
///
/// `Ok` is not a reliability claim: on public-domain pages only 68% of `Ok`
/// words were correct (calibration target 95%), so callers keep the review
/// styling on `Ok` words too.
pub(crate) fn word_level(confidence: f32, gap_suspect: bool) -> WordLevel {
    crate::scan::word_level(confidence, gap_suspect, None, LEVEL_OPTIONS)
}

/// Recognises the printed Ottoman text of one page image.
///
/// Lines come back in reading order ([`line_boxes`]: column by column,
/// right column first, then top to bottom, right to left within a row),
/// words in logical order with boxes in page pixels. No line is
/// dropped for low confidence; a line whose strip yields no letter keeps an
/// empty word list. `cancel` is checked between stages and between lines.
#[uniffi::export]
pub fn recognize_ottoman_page(
    models: OtaOcrModels,
    image_path: String,
    recognizer_id: String,
    cancel: Arc<CancelToken>,
) -> Result<RecognizedPage, ScanError> {
    recognize_ottoman_page_with_gaps(models, image_path, recognizer_id, &cancel)
        .map(|(page, _)| page)
}

/// `recognize_ottoman_page`, with each word's suspect-gap flag next to the
/// page: `gaps[l][w]` belongs to `page.lines[l].words[w]`. A flagged word is
/// `Check` whatever its confidence; the evaluation reads the flag to rescore
/// words at other thresholds.
pub fn recognize_ottoman_page_with_gaps(
    models: OtaOcrModels,
    image_path: String,
    recognizer_id: String,
    cancel: &CancelToken,
) -> Result<(RecognizedPage, Vec<Vec<bool>>), ScanError> {
    cancel.check()?;
    let engine = ota_engine(&models, cancel)?;
    let decoded = decode_processed(Path::new(&image_path))?;
    let (width, height) = (decoded.width(), decoded.height());
    let image = match decoded {
        DynamicImage::ImageLuma8(_) | DynamicImage::ImageRgb8(_) => decoded,
        other => DynamicImage::ImageRgb8(other.into_rgb8()),
    };
    cancel.check()?;
    let boxes = detect_page_boxes(&engine, &image).map_err(|_| engine_failed())?;
    cancel.check()?;
    let gray = image.to_luma8();
    let lines = line_boxes(&boxes, &gray);
    drop(gray);
    let strips = engine.dewarp_strips(&image, &lines, None);
    drop(image);
    let (lines, gaps) = recognize_strips(&lines, strips, cancel, |strip| {
        engine
            .recognize_strip_firings(strip, PpocrScript::Arabic)
            .map_err(|_| engine_failed())
    })?;
    Ok((
        RecognizedPage {
            recognizer_id,
            recognizer_version: recognizer_version(&models),
            width,
            height,
            lines,
        },
        gaps,
    ))
}

fn engine_failed() -> ScanError {
    ScanError::Model {
        reason: "OCR failed".to_string(),
    }
}

fn recognizer_version(models: &OtaOcrModels) -> String {
    let stem = Path::new(&models.recognizer)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("unknown");
    format!("{OTA_OCR_VERSION}:{stem}")
}

/// The cached engine when it was built from `models`.
fn cached_engine(models: &OtaOcrModels) -> Option<Arc<PpocrEngine>> {
    OTA_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .as_ref()
        .filter(|(cached, _)| cached == models)
        .map(|(_, engine)| engine.clone())
}

fn ota_engine(models: &OtaOcrModels, cancel: &CancelToken) -> Result<Arc<PpocrEngine>, ScanError> {
    if let Some(engine) = cached_engine(models) {
        return Ok(engine);
    }
    if [&models.detector, &models.recognizer, &models.keys]
        .iter()
        .any(|p| !Path::new(p).is_file())
    {
        return Err(ScanError::Model {
            reason: "OCR model missing".to_string(),
        });
    }
    let _loading = LOADING.lock().unwrap_or_else(PoisonError::into_inner);
    if let Some(engine) = cached_engine(models) {
        return Ok(engine);
    }
    cancel.check()?;
    // The Kraken engine leaves memory before this one loads, as the strip engine does before the
    // Kraken engine loads, so the two engines' models are never resident together; so do the
    // book OCR engines.
    super::kraken::release_engine();
    crate::book_ocr::release_page_engines();
    let releases = RELEASES.load(Ordering::SeqCst);
    let threads = translator::cpu::read_cpu_topology()
        .map(|t| t.performance_cores())
        .unwrap_or_else(|_| std::thread::available_parallelism().unwrap_or(NonZeroUsize::MIN));
    let engine = Arc::new(
        PpocrEngine::load(
            Path::new(&models.detector),
            None,
            None,
            vec![PpocrRecognizerSpec {
                script: PpocrScript::Arabic,
                model_path: PathBuf::from(&models.recognizer),
                keys_path: PathBuf::from(&models.keys),
            }],
            threads,
            None,
        )
        .map_err(|_| ScanError::Model {
            reason: "OCR model cannot be loaded".to_string(),
        })?,
    );
    store_engine(models, &engine, releases);
    Ok(engine)
}

/// Caches `engine` unless `release_engine` ran since `releases` was read.
fn store_engine(models: &OtaOcrModels, engine: &Arc<PpocrEngine>, releases: u64) {
    let mut cache = OTA_ENGINE.lock().unwrap_or_else(PoisonError::into_inner);
    if RELEASES.load(Ordering::SeqCst) == releases {
        *cache = Some((models.clone(), engine.clone()));
    }
}

/// Reads every strip with `recognize`, checking `cancel` before each line.
/// `boxes` and `strips` are 1:1; a box without a strip keeps an empty line.
/// Next to the lines come each word's suspect-gap flags, line by line.
#[allow(clippy::type_complexity)]
pub(crate) fn recognize_strips<F>(
    boxes: &[DetectedTextBox],
    strips: Vec<Option<DewarpedStrip>>,
    cancel: &CancelToken,
    mut recognize: F,
) -> Result<(Vec<RecognizedLine>, Vec<Vec<bool>>), ScanError>
where
    F: FnMut(&DynamicImage) -> Result<Vec<StripChar>, ScanError>,
{
    let mut lines = Vec::with_capacity(boxes.len());
    let mut gaps = Vec::with_capacity(boxes.len());
    for (b, strip) in boxes.iter().zip(strips) {
        cancel.check()?;
        let line_quad = quad_of(&b.oriented_box);
        let Some(strip) = strip else {
            lines.push(empty_line(line_quad));
            gaps.push(Vec::new());
            continue;
        };
        let (w, h) = (strip.image.width(), strip.image.height());
        let geometry = StripGeometry {
            width: w,
            height: h,
            band: ink_band(&strip.image).unwrap_or((band_inset(), 1.0 - band_inset())),
            src_map: strip.src_map,
            oriented: b.oriented_box,
        };
        let mut chars: Vec<StripChar> = Vec::new();
        for StripChunk {
            x0,
            x1,
            word_gap_before,
        } in strip_chunks(&strip.image, MAX_CHUNK_WIDTH)
        {
            let chunk = DynamicImage::ImageRgb8(
                image::imageops::crop_imm(&strip.image, x0, 0, x1 - x0, h).to_image(),
            );
            let read = recognize(&chunk)?;
            if word_gap_before && !chars.is_empty() && !read.is_empty() {
                chars.push(StripChar {
                    ch: ' ',
                    score: 1.0,
                    at: x0 as f32 / w as f32,
                });
            }
            let (offset, span) = (x0 as f32, (x1 - x0) as f32);
            chars.extend(read.into_iter().map(|c| StripChar {
                at: (offset + c.at * span) / w as f32,
                ..c
            }));
        }
        drop(strip.image);
        let spans = words_rtl(&chars, w as f32);
        let line_confidence = line_confidence(&chars);
        gaps.push(spans.iter().map(|s| s.gap_suspect).collect());
        let words = spans
            .into_iter()
            .map(|s| RecognizedWord {
                quad: geometry.quad(s.x0, s.x1),
                level: word_level(s.confidence, s.gap_suspect),
                confidence: s.confidence,
                text: s.text,
            })
            .collect();
        lines.push(RecognizedLine {
            words,
            direction: TextDirection::Rtl,
            script: "Arab".to_string(),
            line_confidence,
            quad: geometry.quad(0.0, w as f32),
        });
    }
    Ok((lines, gaps))
}

/// Mean score of a line's letter firings; whitespace firings, including the
/// spaces added between strip pieces, do not count. 0 without a letter.
pub(crate) fn line_confidence(chars: &[StripChar]) -> f32 {
    let (sum, n) = chars
        .iter()
        .filter(|c| !c.ch.is_whitespace())
        .fold((0.0f32, 0usize), |(s, n), c| (s + c.score, n + 1));
    if n == 0 { 0.0 } else { sum / n as f32 }
}

fn empty_line(quad: DocumentQuad) -> RecognizedLine {
    RecognizedLine {
        words: Vec::new(),
        direction: TextDirection::Rtl,
        script: "Arab".to_string(),
        line_confidence: 0.0,
        quad,
    }
}

/// How strip pixels map back to the page: through the contour dewarp's
/// per-pixel source map when there is one, otherwise along the oriented box
/// the strip was cut from.
pub(crate) struct StripGeometry {
    pub width: u32,
    pub height: u32,
    /// Top and bottom edge of the line's letters as fractions of the strip
    /// height.
    pub band: (f32, f32),
    pub src_map: Option<Vec<(f32, f32)>>,
    pub oriented: OrientedRect,
}

impl StripGeometry {
    /// Page quad of the strip columns `[x0, x1]`, corners in visual order
    /// (top-left, top-right, bottom-right, bottom-left). Vertically it covers
    /// the line's letter band, not the margin added for recognition, so a
    /// highlight or text layer box sits on the letters rather than on the gap
    /// to the next line.
    pub(crate) fn quad(&self, x0: f32, x1: f32) -> DocumentQuad {
        let w = self.width.max(1) as f32;
        match &self.src_map {
            Some(map) if map.len() == (self.width * self.height) as usize && self.height > 0 => {
                let at = |x: f32, y: u32| {
                    let col = (x.round().max(0.0) as u32).min(self.width - 1);
                    let (sx, sy) = map[(y * self.width + col) as usize];
                    DocumentPoint { x: sx, y: sy }
                };
                let (h, last) = (self.height as f32, self.height - 1);
                let top = ((self.band.0 * h).round() as u32).min(last);
                let bottom =
                    (((self.band.1 * h).round() as u32).saturating_sub(1)).clamp(top, last);
                DocumentQuad::from_corners([
                    at(x0, top),
                    at(x1, top),
                    at(x1, bottom),
                    at(x0, bottom),
                ])
            }
            _ => {
                let scale = self.oriented.width / w;
                let mut span = self.oriented.subspan(x0 * scale, x1 * scale);
                let (sin, cos) = span.angle_radians.sin_cos();
                let shift = ((self.band.0 + self.band.1) * 0.5 - 0.5) * span.height;
                span.cx -= sin * shift;
                span.cy += cos * shift;
                span.height *= self.band.1 - self.band.0;
                quad_of(&span)
            }
        }
    }
}

/// Share of the strip height on each side that is recognition margin; the
/// letter band of a strip without measurable ink lies between them.
fn band_inset() -> f32 {
    (1.0 - 1.0 / (1.0 + VERTICAL_GROWTH)) * 0.5
}

/// A blank column run at a chunk cut separates two words only when it is
/// longer than this many times the strip's median inner blank run: Naskh
/// leaves short blank runs inside words after non-joining letters, and
/// those runs set the median on a typical line.
const WORD_GAP_FACTOR: f32 = 2.0;

/// One piece of a strip read in a pass: columns `x0..x1`, and whether the
/// cut at `x0` falls in a gap between words (so a space joins the piece to
/// the one before it).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct StripChunk {
    pub x0: u32,
    pub x1: u32,
    pub word_gap_before: bool,
}

/// Pieces a strip is read in: the whole strip when it is at most `max_w`
/// wide, otherwise pieces of at most `max_w` cut inside the longest blank
/// column run in the right half of each piece (the rightmost on a tie);
/// without a blank column the piece is cut at `max_w`. A cut is a word gap
/// only inside a blank run longer than `WORD_GAP_FACTOR` times the median
/// length of the strip's blank runs between ink; a cut through ink or in a
/// shorter run joins the two pieces without a space.
pub(crate) fn strip_chunks(strip: &image::RgbImage, max_w: u32) -> Vec<StripChunk> {
    let (w, h) = strip.dimensions();
    if w <= max_w || max_w < 2 {
        return vec![StripChunk {
            x0: 0,
            x1: w,
            word_gap_before: false,
        }];
    }
    let blank: Vec<bool> = match ink_threshold(strip) {
        Some(threshold) => (0..w)
            .map(|x| (0..h).all(|y| luma(strip.get_pixel(x, y)) >= threshold))
            .collect(),
        None => vec![false; w as usize],
    };
    let word_gap = median_inner_run(&blank).map(|m| m as f32 * WORD_GAP_FACTOR);
    let mut chunks = Vec::new();
    let mut start = 0;
    let mut gap_before = false;
    while w - start > max_w {
        let (lo, hi) = (start + max_w / 2, start + max_w);
        let mut best: Option<(u32, u32)> = None; // (run length, cut column)
        let mut x = lo;
        while x < hi {
            if !blank[x as usize] {
                x += 1;
                continue;
            }
            let run_start = x;
            while x < hi && blank[x as usize] {
                x += 1;
            }
            let len = x - run_start;
            if best.is_none_or(|(l, _)| len >= l) {
                best = Some((len, run_start + len / 2));
            }
        }
        let cut = best.map_or(hi, |(_, c)| c.max(start + 1));
        chunks.push(StripChunk {
            x0: start,
            x1: cut,
            word_gap_before: gap_before,
        });
        gap_before = match (best, word_gap) {
            (Some((len, _)), Some(limit)) => len as f32 > limit,
            _ => false,
        };
        start = cut;
    }
    chunks.push(StripChunk {
        x0: start,
        x1: w,
        word_gap_before: gap_before,
    });
    chunks
}

/// Median length of the blank column runs that have ink on both sides.
fn median_inner_run(blank: &[bool]) -> Option<u32> {
    let mut runs = Vec::new();
    let mut run: Option<u32> = None;
    let mut seen_ink = false;
    for &b in blank {
        match (b, run) {
            (true, Some(n)) => run = Some(n + 1),
            (true, None) if seen_ink => run = Some(1),
            (true, None) => {}
            (false, r) => {
                if let Some(n) = r {
                    runs.push(n);
                }
                run = None;
                seen_ink = true;
            }
        }
    }
    if runs.is_empty() {
        return None;
    }
    runs.sort_unstable();
    Some(runs[runs.len() / 2])
}

fn luma(p: &image::Rgb<u8>) -> u8 {
    ((p[0] as u32 * 299 + p[1] as u32 * 587 + p[2] as u32 * 114) / 1000) as u8
}

/// Luma below which a strip pixel is ink: the midpoint between the strip's
/// 1st and 95th luma percentiles, or `None` when they differ by less than
/// `MIN_INK_CONTRAST`.
fn ink_threshold(strip: &image::RgbImage) -> Option<u8> {
    let (w, h) = strip.dimensions();
    if w == 0 || h == 0 {
        return None;
    }
    let mut histogram = [0u32; 256];
    for p in strip.pixels() {
        histogram[luma(p) as usize] += 1;
    }
    let total = w * h;
    let percentile = |share: u32| {
        let target = total * share / 100;
        let mut seen = 0;
        for (value, count) in histogram.iter().enumerate() {
            seen += count;
            if seen > target {
                return value as u8;
            }
        }
        255
    };
    let (dark, light) = (percentile(1), percentile(95));
    if light.saturating_sub(dark) < MIN_INK_CONTRAST {
        return None;
    }
    Some(((dark as u16 + light as u16) / 2) as u8)
}

/// Rows of a strip that hold letters, as `(top, bottom)` fractions of its
/// height: rows where at least 0.5% of the pixels (one at least) are darker
/// than the midpoint between the strip's 1st and 95th luma percentiles.
/// `None` when the strip has less than `MIN_INK_CONTRAST` between those
/// percentiles, so a blank or flat strip keeps the central band.
pub(crate) fn ink_band(strip: &image::RgbImage) -> Option<(f32, f32)> {
    let threshold = ink_threshold(strip)?;
    let (w, h) = strip.dimensions();
    let min_ink = (w / 200).max(1);
    let rows: Vec<u32> = (0..h)
        .filter(|&y| {
            (0..w)
                .filter(|&x| luma(strip.get_pixel(x, y)) < threshold)
                .count() as u32
                >= min_ink
        })
        .collect();
    let (first, last) = (*rows.first()?, *rows.last()?);
    Some((first as f32 / h as f32, (last + 1) as f32 / h as f32))
}

fn quad_of(rect: &OrientedRect) -> DocumentQuad {
    DocumentQuad::from_corners(rect.corners().map(|(x, y)| DocumentPoint { x, y }))
}

/// Characters that keep their left-to-right order inside an RTL line: Latin
/// letters and digits, Arabic-Indic and Extended Arabic-Indic (Persian)
/// digits.
fn is_forward(c: char) -> bool {
    is_latin_letter(c) || is_digit(c)
}

fn is_latin_letter(c: char) -> bool {
    c.is_alphabetic() && (c as u32) < 0x0250
}

fn is_digit(c: char) -> bool {
    c.is_ascii_digit() || is_eastern_digit(c)
}

fn is_european_digit_or_joiner(c: char) -> bool {
    c.is_ascii_digit() || is_joiner(c)
}

fn is_eastern_digit(c: char) -> bool {
    ('\u{0660}'..='\u{0669}').contains(&c) || ('\u{06F0}'..='\u{06F9}').contains(&c)
}

/// Whether the joiner at `j` keeps a forward run going. A dash next to an
/// Arabic-Indic or Persian digit ends the run: in right-to-left print a
/// range such as `١٣٢٦-١٣٢٧` has its first number on the right (Unicode
/// bidi rule W4 joins a dash only between European digits), so each number
/// is a unit of its own. `1326-1327` and `a-b` stay one run.
fn joins_run(chars: &[StripChar], j: usize, end: usize) -> bool {
    let c = chars[j].ch;
    if !is_joiner(c) || j + 1 >= end || !is_forward(chars[j + 1].ch) {
        return false;
    }
    c != '-' || !(is_eastern_digit(chars[j - 1].ch) || is_eastern_digit(chars[j + 1].ch))
}

/// Separators that stay inside a forward run when forward characters stand
/// on both sides of them: `1.326`, `12/3`, `١٣٢٦٫٥`, `Paris'de`.
fn is_joiner(c: char) -> bool {
    matches!(
        c,
        '.' | ',' | ':' | '/' | '\'' | '\u{2019}' | '-' | '\u{066B}' | '\u{066C}'
    )
}

/// Visual words of a strip: index ranges between whitespace firings.
fn visual_words(chars: &[StripChar]) -> Vec<Range<usize>> {
    let mut words = Vec::new();
    let mut start = None;
    for i in 0..=chars.len() {
        let space = chars.get(i).is_none_or(|c| c.ch.is_whitespace());
        match (start, space) {
            (None, false) => start = Some(i),
            (Some(s), true) => {
                words.push(s..i);
                start = None;
            }
            _ => {}
        }
    }
    words
}

/// Position and score of the space between visual word `left` and the next
/// visual word: the first whitespace firing after `left`, which ended it.
fn space_after(chars: &[StripChar], words: &[Range<usize>], left: usize) -> (f32, f32) {
    let space = &chars[words[left].end];
    (space.at, space.score)
}

/// Indices of one visual word's characters in logical order: the word's
/// units reversed, where a forward run (with joiners between forward
/// characters) is one unit and every other character is a unit of its own.
fn logical_letters(chars: &[StripChar], word: Range<usize>) -> Vec<usize> {
    let mut units: Vec<Range<usize>> = Vec::new();
    let mut i = word.start;
    while i < word.end {
        if is_forward(chars[i].ch) {
            let mut j = i + 1;
            while j < word.end && (is_forward(chars[j].ch) || joins_run(chars, j, word.end)) {
                j += 1;
            }
            units.push(i..j);
            i = j;
        } else {
            units.push(i..i + 1);
            i += 1;
        }
    }
    units.into_iter().rev().flatten().collect()
}

/// Logical order of the visual words. Words run right to left, except a
/// visual span that starts and ends with a word holding a Latin letter and
/// holds only such words and European numbers between them: that span is
/// one left-to-right phrase (`Paris 1326 London`). A number at the edge of
/// a Latin word is read with the Arabic text around it, so `sene 1326
/// Paris'de` keeps its order.
fn logical_word_order(chars: &[StripChar], words: &[Range<usize>]) -> Vec<usize> {
    logical_tokens(chars, words).into_iter().flatten().collect()
}

/// Reading-order tokens of the visual words, as in `logical_word_order`:
/// each token is a range of visual word indices, a lone word or a Latin
/// phrase whose words keep their left-to-right order.
fn logical_tokens(chars: &[StripChar], words: &[Range<usize>]) -> Vec<Range<usize>> {
    let latin = |w: &Range<usize>| {
        chars[w.clone()]
            .iter()
            .all(|c| is_forward(c.ch) || is_joiner(c.ch))
            && chars[w.clone()].iter().any(|c| is_latin_letter(c.ch))
    };
    let number = |w: &Range<usize>| {
        chars[w.clone()]
            .iter()
            .all(|c| is_european_digit_or_joiner(c.ch))
    };
    let mut tokens: Vec<Range<usize>> = Vec::new();
    let mut i = 0;
    while i < words.len() {
        if latin(&words[i]) {
            let mut end = i;
            let mut j = i + 1;
            while j < words.len() && (latin(&words[j]) || number(&words[j])) {
                if latin(&words[j]) {
                    end = j;
                }
                j += 1;
            }
            tokens.push(i..end + 1);
            i = end + 1;
        } else {
            tokens.push(i..i + 1);
            i += 1;
        }
    }
    tokens.reverse();
    tokens
}

/// Logical (reading) order of a strip's visual firings, each character with
/// its own `at` and score; words are separated by one space that carries the
/// whitespace firing between the two words where they meet on the strip
/// (`space_after`). Same order as `words_rtl`, one entry per character, for
/// callers that place letters rather than words.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn to_logical(chars: &[StripChar]) -> Vec<(char, f32, f32)> {
    let words = visual_words(chars);
    let tokens = logical_tokens(chars, &words);
    let mut out = Vec::new();
    let push_word = |out: &mut Vec<(char, f32, f32)>, wi: usize| {
        for i in logical_letters(chars, words[wi].clone()) {
            out.push((chars[i].ch, chars[i].at, chars[i].score));
        }
    };
    for (k, token) in tokens.iter().enumerate() {
        if k > 0 {
            // The previous token lies to the right: the two meet at this
            // token's rightmost word.
            let (at, score) = space_after(chars, &words, token.end - 1);
            out.push((' ', at, score));
        }
        for wi in token.clone() {
            if wi > token.start {
                let (at, score) = space_after(chars, &words, wi - 1);
                out.push((' ', at, score));
            }
            push_word(&mut out, wi);
        }
    }
    out
}

/// Median of the positive gaps between neighbouring firings of a line; a
/// line without one gets the share of one character of the strip.
fn median_gap(chars: &[StripChar]) -> f32 {
    let mut gaps: Vec<f32> = chars
        .windows(2)
        .map(|w| w[1].at - w[0].at)
        .filter(|g| *g > 0.0)
        .collect();
    if gaps.is_empty() {
        return 1.0 / chars.len().max(1) as f32;
    }
    gaps.sort_by(f32::total_cmp);
    let mid = gaps.len() / 2;
    if gaps.len() % 2 == 0 {
        (gaps[mid - 1] + gaps[mid]) * 0.5
    } else {
        gaps[mid]
    }
}

/// Words of one strip in logical order. A word spans
/// `[min(at) − d/2, max(at) + d/2]` of the strip width `strip_w`, where `d` is
/// the line's median letter gap, clamped to the strip; its confidence is its
/// lowest letter score; a letter gap above `GAP_FACTOR × d` marks it suspect.
pub(crate) fn words_rtl(chars: &[StripChar], strip_w: f32) -> Vec<WordSpan> {
    let words = visual_words(chars);
    if words.is_empty() {
        return Vec::new();
    }
    let d = median_gap(chars);
    logical_word_order(chars, &words)
        .into_iter()
        .map(|wi| {
            let range = words[wi].clone();
            let letters = &chars[range.clone()];
            let lo = letters.iter().map(|c| c.at).fold(f32::INFINITY, f32::min);
            let hi = letters
                .iter()
                .map(|c| c.at)
                .fold(f32::NEG_INFINITY, f32::max);
            WordSpan {
                text: logical_letters(chars, range)
                    .into_iter()
                    .map(|i| chars[i].ch)
                    .collect(),
                x0: (lo - d * 0.5).clamp(0.0, 1.0) * strip_w,
                x1: (hi + d * 0.5).clamp(0.0, 1.0) * strip_w,
                confidence: letters
                    .iter()
                    .map(|c| c.score)
                    .fold(f32::INFINITY, f32::min),
                gap_suspect: letters
                    .windows(2)
                    .any(|w| w[1].at - w[0].at > GAP_FACTOR * d),
            }
        })
        .collect()
}

/// Grows a box across its reading direction by `growth`, half on
/// each side, but never past the page: a side that meets the page edge stops
/// there. The rect, oriented box and contour grow together; the contour
/// points move away from the box's centre line.
pub(crate) fn expand_vertically(
    b: &DetectedTextBox,
    width: u32,
    height: u32,
    growth: f32,
) -> DetectedTextBox {
    let o = b.oriented_box;
    let (sin, cos) = o.angle_radians.sin_cos();
    let (nx, ny) = (-sin, cos);
    let hh = o.height * 0.5;
    let half_extent_y = (sin.abs() * o.width + cos.abs() * o.height) * 0.5;
    let grow = o.height * growth * 0.5;
    let room_top = (o.cy - half_extent_y).max(0.0);
    let room_bottom = (height as f32 - (o.cy + half_extent_y)).max(0.0);
    let per_y = cos.abs().max(1e-3);
    let g_top = grow.min(room_top / per_y);
    let g_bottom = grow.min(room_bottom / per_y);
    let shift = (g_bottom - g_top) * 0.5;
    let oriented_box = OrientedRect {
        cx: o.cx + nx * shift,
        cy: o.cy + ny * shift,
        width: o.width,
        height: o.height + g_top + g_bottom,
        angle_radians: o.angle_radians,
    };
    let (max_x, max_y) = (width as f32, height as f32);
    let contour = if hh > 0.0 {
        b.contour
            .chunks_exact(2)
            .flat_map(|p| {
                let d = (p[0] - o.cx) * nx + (p[1] - o.cy) * ny;
                let g = if d < 0.0 { g_top } else { g_bottom };
                let s = d / hh * g;
                [
                    (p[0] + nx * s).clamp(0.0, max_x),
                    (p[1] + ny * s).clamp(0.0, max_y),
                ]
            })
            .collect()
    } else {
        b.contour.clone()
    };
    let rect = Rect {
        left: b.rect.left,
        right: b.rect.right,
        top: (b.rect.top as f32 - g_top).max(0.0).floor() as u32,
        bottom: ((b.rect.bottom as f32 + g_bottom).min(max_y)).ceil() as u32,
    };
    DetectedTextBox {
        rect,
        oriented_box,
        tight_box: b.tight_box,
        contour,
        score: b.score,
    }
}

#[cfg(test)]
fn axis_box(rect: Rect, score: f32) -> DetectedTextBox {
    let o = OrientedRect::axis_aligned(rect);
    DetectedTextBox {
        rect,
        oriented_box: o,
        tight_box: o,
        contour: Vec::new(),
        score,
    }
}

/// The groups of a page's boxes in reading order, each group read row by
/// row ([`order_rows`]): column by column, right column first, where a page
/// has columns ([`gutter`]); a page without columns is one group.
///
/// A gutter splits the page into horizontal bands at the lines that cross
/// it (a heading over both columns, a rule, a masthead): every band between
/// such lines is read column by column; a band of crossing lines, with the
/// lines beside them, is searched for its own columns. A band whose two
/// sides pair row by row ([`rows_pair`]) is one group unless a printed rule
/// runs down its gutter ([`rule_in_gutter`]): verse halves and lines the
/// detector cut at a word space stay one line of reading, and newspaper
/// columns set on one line grid are told apart by their rule. Columns on one
/// grid without a rule are read row by row. Columns of a column are found
/// the same way, up to [`MAX_COLUMN_DEPTH`] levels. `binary` is the page's
/// ink mask (0 ink, 255 paper).
pub(crate) fn column_groups(
    boxes: Vec<DetectedTextBox>,
    binary: &GrayImage,
) -> Vec<Vec<DetectedTextBox>> {
    order_region(boxes, binary, 0)
}

/// Deepest nesting of column splits [`column_groups`] looks for.
const MAX_COLUMN_DEPTH: usize = 3;
/// A gap is a gutter only when it is at least this many median line heights
/// wide.
const MIN_GUTTER_HEIGHTS: f32 = 0.5;
/// A gutter lies this share of the text width or more away from either
/// edge of the text.
const GUTTER_EDGE_SHARE: f32 = 0.15;
/// Boxes narrower than this many median line heights do not count against
/// a gutter.
const MIN_COVER_HEIGHTS: f32 = 1.5;
/// Lines that may cross a gutter: one in this many of the region's lines,
/// and at least two (a heading over both columns and a closing line).
const GUTTER_CROSSING_SHARE: usize = 6;
/// The side of a gutter with fewer lines holds at least this share of the
/// other side's lines: a column, not the ends of a few long lines.
const MIN_COLUMN_BALANCE: f32 = 1.0 / 3.0;
/// Rows covered by the lines of a column, as a share of its height.
const MIN_COLUMN_DENSITY: f32 = 0.5;
/// A column is at least this many median line heights wide. A narrower
/// strip beside the text is pieces of its lines (a damaged page the detector
/// cut up), not a column of its own.
const MIN_COLUMN_WIDTH_HEIGHTS: f32 = 8.0;
/// Two sides pair row by row when at least this share of the lines on the
/// side with fewer lines have a partner in the same row ([`rows_pair`]).
const ROW_PAIR_SHARE: f32 = 0.9;
/// A printed rule in a gutter runs over at least this share of its band.
const MIN_RULE_SHARE: f32 = 0.6;

fn order_region(
    boxes: Vec<DetectedTextBox>,
    binary: &GrayImage,
    depth: usize,
) -> Vec<Vec<DetectedTextBox>> {
    let Some((lo, hi)) = (depth < MAX_COLUMN_DEPTH).then(|| gutter(&boxes)).flatten() else {
        return vec![boxes];
    };
    // Lines that cross the gutter (not marks narrower than a word), merged
    // where their heights overlap, cut the region into bands.
    let min_width = (median_box_height(&boxes) as f32 * MIN_COVER_HEIGHTS) as u32;
    let crosses = |b: &DetectedTextBox| {
        b.rect.width() >= min_width && (b.rect.left as f32) < lo && (b.rect.right as f32) > hi
    };
    let mut spans: Vec<(u32, u32)> = boxes
        .iter()
        .filter(|b| crosses(b))
        .map(|b| (b.rect.top, b.rect.bottom))
        .collect();
    spans.sort_unstable();
    let mut merged: Vec<(u32, u32)> = Vec::new();
    for (top, bottom) in spans {
        match merged.last_mut() {
            Some(last) if top < last.1 => last.1 = last.1.max(bottom),
            _ => merged.push((top, bottom)),
        }
    }
    // Band 2k: between crossing span k - 1 and k; band 2k + 1: crossing
    // span k with the lines beside it.
    let band_of = |b: &DetectedTextBox| {
        let cy = (b.rect.top + b.rect.bottom) as f32 * 0.5;
        if let Some(k) = merged
            .iter()
            .position(|&(t, bt)| cy >= t as f32 && cy <= bt as f32)
        {
            return 2 * k + 1;
        }
        2 * merged.iter().filter(|&&(t, _)| (t as f32) < cy).count()
    };
    let mut bands: Vec<Vec<DetectedTextBox>> = vec![Vec::new(); 2 * merged.len() + 1];
    for b in boxes {
        let band = band_of(&b);
        bands[band].push(b);
    }
    let mut out = Vec::new();
    for (i, band) in bands.into_iter().enumerate() {
        if band.is_empty() {
            continue;
        }
        if i % 2 == 1 {
            out.extend(order_region(band, binary, depth + 1));
            continue;
        }
        let mid = (lo + hi) * 0.5;
        let (right, left): (Vec<_>, Vec<_>) = band
            .into_iter()
            .partition(|b| (b.rect.left + b.rect.right) as f32 * 0.5 >= mid);
        let top = right
            .iter()
            .chain(&left)
            .map(|b| b.rect.top)
            .min()
            .unwrap_or(0);
        let bottom = right
            .iter()
            .chain(&left)
            .map(|b| b.rect.bottom)
            .max()
            .unwrap_or(0);
        let one_text = right.is_empty()
            || left.is_empty()
            || (rows_pair(&right, &left) && !rule_in_gutter(binary, lo, hi, top, bottom));
        if one_text {
            out.push(right.into_iter().chain(left).collect());
        } else {
            out.extend(order_region(right, binary, depth + 1));
            out.extend(order_region(left, binary, depth + 1));
        }
    }
    out
}

/// The widest vertical gap through a region's lines that can part two
/// columns, as its left and right x: at most one line in
/// [`GUTTER_CROSSING_SHARE`] (at least two) of the lines at least
/// [`MIN_COVER_HEIGHTS`] line heights wide crosses it, it is at least
/// [`MIN_GUTTER_HEIGHTS`] median line heights wide, it lies
/// [`GUTTER_EDGE_SHARE`] of the text width or more inside the text, and the
/// lines wholly on each side of it are columns: at least two, the fewer at
/// least [`MIN_COLUMN_BALANCE`] of the more, each side [`stacked`] and at
/// least [`MIN_COLUMN_WIDTH_HEIGHTS`] line heights wide. The gap holds for the
/// whole region at once, so a gap that only some rows leave (word spaces
/// that happen to line up) is no gutter.
fn gutter(boxes: &[DetectedTextBox]) -> Option<(f32, f32)> {
    if boxes.len() < 4 {
        return None;
    }
    let x0 = boxes.iter().map(|b| b.rect.left).min()?;
    let x1 = boxes.iter().map(|b| b.rect.right).max()?;
    let width = x1.checked_sub(x0)? as usize;
    if width < 8 {
        return None;
    }
    let line_height = median_box_height(boxes);
    let min_gap = (line_height as f32 * MIN_GUTTER_HEIGHTS).max(4.0);
    // Marks narrower than a word (pieces of a printed rule, dots) do not
    // close a gutter.
    let min_width = (line_height as f32 * MIN_COVER_HEIGHTS) as u32;
    let wide: Vec<&DetectedTextBox> = boxes
        .iter()
        .filter(|b| b.rect.width() >= min_width)
        .collect();
    let tolerance = (wide.len() / GUTTER_CROSSING_SHARE).max(2);
    let mut delta = vec![0i32; width + 1];
    for b in wide {
        delta[(b.rect.left - x0) as usize] += 1;
        delta[(b.rect.right - x0) as usize] -= 1;
    }
    let edge = (width as f32 * GUTTER_EDGE_SHARE) as usize;
    let mut best: Option<(usize, usize)> = None;
    let (mut covered, mut run) = (0i32, None::<usize>);
    for (x, d) in delta.iter().enumerate().take(width) {
        covered += d;
        let open = x >= edge && x < width - edge && covered as usize <= tolerance;
        match (open, run) {
            (true, None) => run = Some(x),
            (false, Some(start)) => {
                if best.is_none_or(|(s, e)| x - start > e - s) {
                    best = Some((start, x));
                }
                run = None;
            }
            _ => {}
        }
    }
    if let Some(start) = run {
        if best.is_none_or(|(s, e)| width - edge - start > e - s) {
            best = Some((start, width - edge));
        }
    }
    let (s, e) = best?;
    if ((e - s) as f32) < min_gap {
        return None;
    }
    let (lo, hi) = ((x0 as usize + s) as f32, (x0 as usize + e) as f32);
    let left: Vec<&DetectedTextBox> = boxes.iter().filter(|b| b.rect.right as f32 <= hi).collect();
    let right: Vec<&DetectedTextBox> = boxes.iter().filter(|b| b.rect.left as f32 >= lo).collect();
    let (few, many) = (left.len().min(right.len()), left.len().max(right.len()));
    let min_column = line_height as f32 * MIN_COLUMN_WIDTH_HEIGHTS;
    let wide_enough = |side: &[&DetectedTextBox]| {
        let x0 = side.iter().map(|b| b.rect.left).min().unwrap_or(0);
        let x1 = side.iter().map(|b| b.rect.right).max().unwrap_or(0);
        x1.saturating_sub(x0) as f32 >= min_column
    };
    let columns = few >= 2
        && few as f32 >= many as f32 * MIN_COLUMN_BALANCE
        && stacked(&left)
        && stacked(&right)
        && wide_enough(&left)
        && wide_enough(&right);
    columns.then_some((lo, hi))
}

/// The median height of `boxes`; 0 without boxes.
fn median_box_height(boxes: &[DetectedTextBox]) -> u32 {
    let mut heights: Vec<u32> = boxes.iter().map(|b| b.rect.height()).collect();
    heights.sort_unstable();
    heights.get(heights.len() / 2).copied().unwrap_or(0)
}

/// True when `boxes` stack as the lines of a column: the rows they cover
/// are at least [`MIN_COLUMN_DENSITY`] of the height from the first to the
/// last. The ends of a few long lines past the others, or scattered words,
/// leave most of that height empty.
fn stacked(boxes: &[&DetectedTextBox]) -> bool {
    let mut spans: Vec<(u32, u32)> = boxes.iter().map(|b| (b.rect.top, b.rect.bottom)).collect();
    spans.sort_unstable();
    let (Some(&first), Some(last)) = (spans.first(), spans.iter().map(|s| s.1).max()) else {
        return false;
    };
    let (mut covered, mut end) = (0u32, first.0);
    for (top, bottom) in spans {
        let from = top.max(end);
        if bottom > from {
            covered += bottom - from;
        }
        end = end.max(bottom);
    }
    let height = last.saturating_sub(first.0).max(1);
    covered as f32 >= height as f32 * MIN_COLUMN_DENSITY
}

/// True when the lines on the two sides of a gutter pair up row by row: at
/// least [`ROW_PAIR_SHARE`] of the lines on the side with fewer lines have a
/// line on the other side whose centre lies within a third of the smaller
/// height of their own. Verse halves pair so, and so do the pieces of lines
/// a detector cut at a word space; columns of running text drift apart over
/// a page, unless they are set on one line grid.
fn rows_pair(right: &[DetectedTextBox], left: &[DetectedTextBox]) -> bool {
    let cy = |x: &DetectedTextBox| (x.rect.top + x.rect.bottom) as f32 * 0.5;
    let same_row = |x: &DetectedTextBox, y: &DetectedTextBox| {
        (cy(x) - cy(y)).abs() < x.rect.height().min(y.rect.height()) as f32 / 3.0
    };
    let (few, many) = if right.len() <= left.len() {
        (right, left)
    } else {
        (left, right)
    };
    let paired = few
        .iter()
        .filter(|x| many.iter().any(|y| same_row(x, y)))
        .count();
    !few.is_empty() && paired as f32 >= few.len() as f32 * ROW_PAIR_SHARE
}

/// True when a printed rule runs down the gutter `lo..hi` of a band: one
/// pixel column of `binary` (0 ink) within [`RULE_EDGE`] of the gutter holds
/// ink over at least [`MIN_RULE_SHARE`] of the band's height (`top..bottom`).
fn rule_in_gutter(binary: &GrayImage, lo: f32, hi: f32, top: u32, bottom: u32) -> bool {
    let (w, h) = binary.dimensions();
    let (top, bottom) = (top.min(h), bottom.min(h));
    if bottom <= top {
        return false;
    }
    let from = (lo.max(0.0) as u32).saturating_sub(RULE_EDGE as u32);
    let to = ((hi.max(0.0) as u32) + RULE_EDGE as u32).min(w);
    let need = ((bottom - top) as f32 * MIN_RULE_SHARE) as usize;
    (from..to).any(|x| {
        (top..bottom)
            .filter(|&y| binary.get_pixel(x, y).0[0] == 0)
            .count()
            >= need
    })
}

/// Rows top to bottom (boxes whose centres lie within half the smaller
/// height share a row), right to left within a row.
fn order_rows(mut boxes: Vec<DetectedTextBox>) -> Vec<DetectedTextBox> {
    let cy = |b: &DetectedTextBox| (b.rect.top + b.rect.bottom) as f32 * 0.5;
    boxes.sort_by(|a, b| cy(a).total_cmp(&cy(b)));
    let mut rows: Vec<Vec<DetectedTextBox>> = Vec::new();
    for b in boxes {
        match rows.last_mut() {
            Some(row)
                if (cy(&b) - cy(&row[0])).abs()
                    < b.rect.height().min(row[0].rect.height()) as f32 * 0.5 =>
            {
                row.push(b)
            }
            _ => rows.push(vec![b]),
        }
    }
    rows.into_iter()
        .flat_map(|mut row| {
            row.sort_by(|a, b| b.rect.right.cmp(&a.rect.right));
            row
        })
        .collect()
}

/// A level box is cut where a run of its columns at least this many line
/// heights wide holds no ink (the page's median box height, or the box's own
/// when lower): the detector joins the lines of two columns across a narrow
/// gutter, with or without a rule in it, sometimes several lines in one box.
const SPLIT_GAP_HEIGHTS: f32 = 0.6;
/// Columns on each side of a printed rule that go with it (its soft edges).
const RULE_EDGE: usize = 2;
/// Only boxes leaning less than this (about 1°) are cut at gaps; columns of
/// a leaning box do not run straight down the page.
const SPLIT_MAX_ANGLE: f32 = 0.02;

/// `b` cut at its wide gaps ([`SPLIT_GAP_HEIGHTS`]) over `binary` (0 ink,
/// 255 paper), inside the box or at its ends, as axis-aligned pieces with
/// the box's score; a box without such a gap, without ink, or leaning
/// ([`SPLIT_MAX_ANGLE`]) comes back whole. A column
/// counts as empty when at most one in twenty of its rows holds ink, or when
/// it belongs to a run of columns with ink in half their rows or more (a
/// printed rule) at most a sixth of the box height wide, or lies within
/// [`RULE_EDGE`] columns of such a run. Every piece holds ink; the gaps carry none,
/// so no letter is lost.
fn split_at_gaps(
    b: &DetectedTextBox,
    binary: &GrayImage,
    line_height: u32,
) -> Vec<DetectedTextBox> {
    let angle = b.oriented_box.angle_radians;
    let level = angle.sin().abs() < SPLIT_MAX_ANGLE.sin();
    let (pw, ph) = binary.dimensions();
    let r = Rect {
        left: b.rect.left.min(pw),
        top: b.rect.top.min(ph),
        right: b.rect.right.min(pw),
        bottom: b.rect.bottom.min(ph),
    };
    let h = r.bottom.saturating_sub(r.top);
    let min_gap = (line_height.min(h).max(1) as f32 * SPLIT_GAP_HEIGHTS).ceil() as usize;
    if !level || h == 0 || (r.right.saturating_sub(r.left) as usize) < 3 * min_gap.max(1) {
        return vec![b.clone()];
    }
    let ink: Vec<u32> = (r.left..r.right)
        .map(|x| {
            (r.top..r.bottom)
                .filter(|&y| binary.get_pixel(x, y).0[0] == 0)
                .count() as u32
        })
        .collect();
    let mut empty: Vec<bool> = ink.iter().map(|&n| n * 20 <= h).collect();
    let full = |n: u32| n * 2 >= h;
    let max_rule = (h / 6).max(2) as usize;
    let mut x = 0;
    while x < ink.len() {
        if full(ink[x]) {
            let start = x;
            while x < ink.len() && full(ink[x]) {
                x += 1;
            }
            if x - start <= max_rule {
                // The rule's soft edges go with it.
                let from = start.saturating_sub(RULE_EDGE);
                let to = (x + RULE_EDGE).min(ink.len());
                empty[from..to].iter_mut().for_each(|e| *e = true);
            }
        } else {
            x += 1;
        }
    }
    // Runs of empty columns at least `min_gap` wide, inside the box or at
    // its ends (a box that runs on over a gutter and its rule).
    let mut cuts: Vec<(usize, usize)> = Vec::new();
    let mut x = 0;
    while x < empty.len() {
        if empty[x] {
            let start = x;
            while x < empty.len() && empty[x] {
                x += 1;
            }
            if x - start >= min_gap {
                cuts.push((start, x));
            }
        } else {
            x += 1;
        }
    }
    if cuts.is_empty() {
        return vec![b.clone()];
    }
    let mut bounds = vec![0usize];
    for (s, e) in cuts {
        bounds.push(s);
        bounds.push(e);
    }
    bounds.push(empty.len());
    let pieces: Vec<(usize, usize)> = bounds
        .chunks_exact(2)
        .map(|p| (p[0], p[1]))
        .filter(|&(s, e)| empty[s..e].iter().any(|e| !e))
        .collect();
    if pieces.is_empty() {
        return vec![b.clone()];
    }
    pieces
        .into_iter()
        .map(|(s, e)| [s, e])
        .map(|p| {
            let rect = Rect {
                left: r.left + p[0] as u32,
                top: r.top,
                right: r.left + p[1] as u32,
                bottom: r.bottom,
            };
            let oriented = OrientedRect::axis_aligned(rect);
            let (l, t, rr, bb) = (
                rect.left as f32,
                rect.top as f32,
                rect.right as f32,
                rect.bottom as f32,
            );
            DetectedTextBox {
                rect,
                oriented_box: oriented,
                tight_box: oriented,
                contour: vec![l, t, rr, t, rr, bb, l, bb],
                score: b.score,
            }
        })
        .collect()
}

/// Line boxes of a page: detector boxes grown across the line by
/// `VERTICAL_GROWTH`, cut at wide inner gaps ([`split_at_gaps`]), parted
/// into columns ([`column_groups`]), then within
/// each column repaired into lines by the scanner's shared line rule
/// ([`merge_and_split_lines`] over the page's Otsu ink mask: fragments of
/// one line joined, stacked lines cut apart) and put in row order
/// ([`order_rows`]). Columns are parted before the repair so that a line is
/// never joined with its neighbour across a narrow gutter. On a page without
/// columns the repair starts from the grown detector boxes, uncut, so word
/// gaps never part a line there.
pub(crate) fn line_boxes(boxes: &[DetectedTextBox], gray: &GrayImage) -> Vec<DetectedTextBox> {
    let (w, h) = gray.dimensions();
    let grown: Vec<DetectedTextBox> = boxes
        .iter()
        .map(|b| expand_vertically(b, w, h, VERTICAL_GROWTH))
        .collect();
    let binary = ink_mask(gray);
    let mut heights: Vec<u32> = grown.iter().map(|b| b.rect.height()).collect();
    heights.sort_unstable();
    let line_height = heights.get(heights.len() / 2).copied().unwrap_or(0);
    let pieces: Vec<DetectedTextBox> = grown
        .iter()
        .flat_map(|b| split_at_gaps(b, &binary, line_height))
        .collect();
    let mut groups = column_groups(pieces, &binary);
    if groups.len() <= 1 {
        // A page without columns is repaired from the detector's own boxes.
        groups = vec![grown];
    }
    groups
        .into_iter()
        .flat_map(|group| {
            order_rows(
                merge_and_split_lines(&group, &binary)
                    .into_iter()
                    .map(|line| line.text_box)
                    .collect(),
            )
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use translator_ocr::ppocr::PpocrProfile;

    /// Visual firings of `visual` (left to right) evenly spaced from 0.05
    /// with `step`, all with `score`.
    fn firings(visual: &str, step: f32, score: f32) -> Vec<StripChar> {
        visual
            .chars()
            .enumerate()
            .map(|(i, ch)| StripChar {
                ch,
                score,
                at: 0.05 + i as f32 * step,
            })
            .collect()
    }

    fn logical_text(chars: &[StripChar]) -> String {
        to_logical(chars).into_iter().map(|(c, _, _)| c).collect()
    }

    #[test]
    fn logical_order_reverses_words_and_letters() {
        // Logical "کتاب جدید" fires right to left: "دیدج باتک".
        let chars = firings("دیدج باتک", 0.1, 0.9);
        let logical = to_logical(&chars);
        assert_eq!(logical.iter().map(|t| t.0).collect::<String>(), "کتاب جدید");
        // Each letter keeps its own firing position.
        assert_eq!(logical[0].0, 'ک');
        assert!((logical[0].1 - chars[8].at).abs() < 1e-6);
        assert_eq!(logical[4].0, ' ');
        assert!((logical[4].1 - chars[4].at).abs() < 1e-6);
    }

    #[test]
    fn digit_run_stays_ltr_in_logical_order() {
        // A year printed left to right fires in that order; the Arabic word
        // to its right fires reversed.
        assert_eq!(logical_text(&firings("١٣٢٦ هنس", 0.1, 0.9)), "سنه ١٣٢٦");
        assert_eq!(logical_text(&firings("۱۳۲۶ هنس", 0.1, 0.9)), "سنه ۱۳۲۶");
        assert_eq!(
            logical_text(&firings("١٣٢٦٫٥ هنس", 0.05, 0.9)),
            "سنه ١٣٢٦٫٥"
        );
        // A dash between Eastern digit runs is a range: the first number is
        // printed on the right, so visual "١٣٢٧-١٣٢٦" reads "١٣٢٦-١٣٢٧".
        assert_eq!(
            logical_text(&firings("١٣٢٧-١٣٢٦ هنس", 0.05, 0.9)),
            "سنه ١٣٢٦-١٣٢٧"
        );
        // An ASCII range keeps the dash inside one left-to-right run.
        assert_eq!(
            logical_text(&firings("1326-1327 هنس", 0.05, 0.9)),
            "سنه 1326-1327"
        );
        // Review focus: "sene 1326 Paris'de" in an Ottoman line.
        assert_eq!(
            logical_text(&firings("Paris'de 1326 هنس", 0.04, 0.9)),
            "سنه 1326 Paris'de"
        );
        // A Latin phrase keeps its word order.
        assert_eq!(
            logical_text(&firings("Paris 1326 London هنس", 0.04, 0.9)),
            "سنه Paris 1326 London"
        );
        // Word boxes follow the same order: the year's box is the left one.
        let words = words_rtl(&firings("١٣٢٦ هنس", 0.1, 0.9), 1000.0);
        assert_eq!(words[0].text, "سنه");
        assert_eq!(words[1].text, "١٣٢٦");
        assert!(words[1].x1 < words[0].x0 + 1.0);
    }

    #[test]
    fn single_letter_word_keeps_box() {
        // Logical "و کتاب" fires as "باتک و".
        let words = words_rtl(&firings("باتک و", 0.1, 0.9), 1000.0);
        assert_eq!(words.len(), 2);
        assert_eq!(words[0].text, "و");
        let w = &words[0];
        assert!(
            (w.x0 - 500.0).abs() < 1e-3 && (w.x1 - 600.0).abs() < 1e-3,
            "{w:?}"
        );
    }

    #[test]
    fn empty_strip_yields_no_words() {
        assert!(words_rtl(&[], 100.0).is_empty());
        assert!(to_logical(&[]).is_empty());
        assert!(words_rtl(&firings("   ", 0.1, 0.9), 100.0).is_empty());
    }

    #[test]
    fn word_box_spans_min_max_at_with_half_gap() {
        // at 0.05, 0.15 | space 0.25 | 0.35, 0.45; median gap 0.1.
        let words = words_rtl(&firings("دج با", 0.1, 0.9), 1000.0);
        assert_eq!(words.len(), 2);
        // Logical first word is the visual right one.
        assert_eq!(words[0].text, "اب");
        assert!((words[0].x0 - 300.0).abs() < 1e-3, "{:?}", words[0]);
        assert!((words[0].x1 - 500.0).abs() < 1e-3, "{:?}", words[0]);
        assert_eq!(words[1].text, "جد");
        assert!((words[1].x0 - 0.0).abs() < 1e-3, "{:?}", words[1]);
        assert!((words[1].x1 - 200.0).abs() < 1e-3, "{:?}", words[1]);
    }

    #[test]
    fn word_confidence_is_min_letter_score() {
        let mut chars = firings("باتک", 0.1, 0.95);
        chars[2].score = 0.61;
        let words = words_rtl(&chars, 100.0);
        assert_eq!(words.len(), 1);
        assert!((words[0].confidence - 0.61).abs() < 1e-6);
        assert_eq!(
            word_level(words[0].confidence, words[0].gap_suspect),
            WordLevel::Check
        );
        assert_eq!(word_level(0.9, false), WordLevel::Ok);
        assert_eq!(word_level(0.80, false), WordLevel::Ok);
        assert_eq!(word_level(0.44, false), WordLevel::Unreadable);
        assert_eq!(word_level(0.3, true), WordLevel::Unreadable);
    }

    #[test]
    fn wide_gap_marks_check() {
        // Letters 0.05 apart, then one gap of 0.3 inside the second word.
        let mut chars = firings("دج باتک", 0.05, 0.95);
        for c in chars.iter_mut().skip(6) {
            c.at += 0.3;
        }
        let words = words_rtl(&chars, 100.0);
        let gapped = words.iter().find(|w| w.text == "کتاب").expect("word");
        assert!(gapped.gap_suspect, "{gapped:?}");
        assert_eq!(
            word_level(gapped.confidence, gapped.gap_suspect),
            WordLevel::Check
        );
        let plain = words.iter().find(|w| w.text == "جد").expect("word");
        assert!(!plain.gap_suspect);
        assert_eq!(
            word_level(plain.confidence, plain.gap_suspect),
            WordLevel::Ok
        );
    }

    fn rect_box(left: u32, top: u32, right: u32, bottom: u32) -> DetectedTextBox {
        let rect = Rect {
            left,
            top,
            right,
            bottom,
        };
        let mut b = axis_box(rect, 0.9);
        b.contour = vec![
            left as f32,
            top as f32,
            right as f32,
            top as f32,
            right as f32,
            bottom as f32,
            left as f32,
            bottom as f32,
        ];
        b
    }

    #[test]
    fn vertical_expand_clamped_to_page() {
        // 40 px tall box: 3 px growth per side in the open.
        let open = expand_vertically(&rect_box(10, 100, 200, 140), 300, 400, 0.15);
        assert!((open.oriented_box.height - 46.0).abs() < 1e-3);
        assert!((open.oriented_box.cy - 120.0).abs() < 1e-3);
        assert_eq!((open.rect.top, open.rect.bottom), (97, 143));
        assert!((open.contour[1] - 97.0).abs() < 1e-3 && (open.contour[5] - 143.0).abs() < 1e-3);
        // 1 px from the top edge: the top side stops at the page.
        let top = expand_vertically(&rect_box(10, 1, 200, 41), 300, 400, 0.15);
        assert_eq!(top.rect.top, 0);
        assert!(
            (top.oriented_box.height - 44.0).abs() < 1e-3,
            "{:?}",
            top.oriented_box
        );
        assert!(top.oriented_box.cy - top.oriented_box.height * 0.5 >= -1e-3);
        assert!(top.contour.iter().all(|v| *v >= 0.0));
        // Flush with the bottom edge: no growth below.
        let bottom = expand_vertically(&rect_box(10, 360, 200, 400), 300, 400, 0.15);
        assert_eq!(bottom.rect.bottom, 400);
        assert!(bottom.oriented_box.cy + bottom.oriented_box.height * 0.5 <= 400.0 + 1e-3);
        assert!(
            bottom
                .contour
                .iter()
                .skip(1)
                .step_by(2)
                .all(|y| *y <= 400.0)
        );
    }

    /// Tops and lefts of `boxes` in reading order: [`column_groups`], each
    /// group in row order.
    fn order_tops(boxes: Vec<DetectedTextBox>) -> Vec<(u32, u32)> {
        order_tops_over(
            boxes,
            &GrayImage::from_pixel(1000, 1000, image::Luma([255])),
        )
    }

    /// [`order_tops`] over the ink mask `binary`.
    fn order_tops_over(boxes: Vec<DetectedTextBox>, binary: &GrayImage) -> Vec<(u32, u32)> {
        column_groups(boxes, binary)
            .into_iter()
            .flat_map(order_rows)
            .map(|b| (b.rect.top, b.rect.left))
            .collect()
    }

    #[test]
    fn two_columns_are_read_right_column_first_between_full_width_lines() {
        let mut boxes = vec![rect_box(40, 0, 960, 40), rect_box(40, 600, 960, 640)];
        // Right column 520–960, left column 40–480, rows drifting apart.
        for i in 0..5 {
            boxes.push(rect_box(520, 80 + i * 90, 960, 120 + i * 90));
            boxes.push(rect_box(40, 110 + i * 85, 480, 150 + i * 85));
        }
        boxes.reverse();
        let order = order_tops(boxes);
        let mut expected = vec![(0, 40)];
        expected.extend((0..5).map(|i| (80 + i * 90, 520)));
        expected.extend((0..5).map(|i| (110 + i * 85, 40)));
        expected.push((600, 40));
        assert_eq!(order, expected);
    }

    #[test]
    fn a_box_is_cut_at_a_gutter_with_a_rule_but_not_at_word_spaces() {
        // Ink 40 px high: words 100–300 and 320–470 (a 20 px word space),
        // a gutter 470–530 with a 3 px rule at 499–502 running the whole
        // height, then words 530–900.
        let mut binary = GrayImage::from_pixel(1000, 100, image::Luma([255]));
        for x in (100..300).chain(320..470).chain(530..900) {
            for y in 30..70 {
                if (x + y) % 3 != 0 {
                    binary.put_pixel(x, y, image::Luma([0]));
                }
            }
        }
        for x in 499..502 {
            for y in 30..70 {
                binary.put_pixel(x, y, image::Luma([0]));
            }
        }
        let pieces = split_at_gaps(&rect_box(90, 30, 910, 70), &binary, 40);
        let spans: Vec<(u32, u32)> = pieces.iter().map(|b| (b.rect.left, b.rect.right)).collect();
        assert_eq!(spans, vec![(90, 470), (530, 910)]);
        // Word spaces alone keep the box whole.
        let whole = split_at_gaps(&rect_box(90, 30, 480, 70), &binary, 40);
        assert_eq!(whole.len(), 1);
        assert_eq!((whole[0].rect.left, whole[0].rect.right), (90, 480));
    }

    #[test]
    fn the_ends_of_a_few_long_lines_are_no_column() {
        // Short lines at the right, a few long lines reaching far left and
        // their last words detected apart: one column, read row by row.
        let mut boxes = Vec::new();
        for i in 0..12 {
            let top = 100 + i * 60;
            match i % 4 {
                0 => {
                    boxes.push(rect_box(400, top, 960, top + 40));
                    boxes.push(rect_box(40, top, 300, top + 40));
                }
                _ => boxes.push(rect_box(500, top, 960, top + 40)),
            }
        }
        let tops: Vec<u32> = order_tops(boxes).iter().map(|t| t.0).collect();
        let mut sorted = tops.clone();
        sorted.sort_unstable();
        assert_eq!(tops, sorted);
    }

    /// An ink mask with a printed rule down x 498–501 from y 100 to 460.
    fn ruled() -> GrayImage {
        let mut binary = GrayImage::from_pixel(1000, 1000, image::Luma([255]));
        for x in 498..501 {
            for y in 100..460 {
                binary.put_pixel(x, y, image::Luma([0]));
            }
        }
        binary
    }

    #[test]
    fn columns_on_one_line_grid_with_a_rule_are_read_column_by_column() {
        // Rows aligned across a gutter one line height wide, a rule in it:
        // a newspaper set on one grid.
        let mut boxes = Vec::new();
        for i in 0..6 {
            boxes.push(rect_box(40, 100 + i * 60, 480, 140 + i * 60));
            boxes.push(rect_box(520, 100 + i * 60, 960, 140 + i * 60));
        }
        let order = order_tops_over(boxes.clone(), &ruled());
        let mut expected: Vec<(u32, u32)> = (0..6).map(|i| (100 + i * 60, 520)).collect();
        expected.extend((0..6).map(|i| (100 + i * 60, 40)));
        assert_eq!(order, expected);
        // Without the rule the paired rows read as lines cut at a word space.
        let rows: Vec<(u32, u32)> = (0..6)
            .flat_map(|i| [(100 + i * 60, 520), (100 + i * 60, 40)])
            .collect();
        assert_eq!(order_tops(boxes), rows);
    }

    #[test]
    fn pieces_of_a_rule_in_the_gutter_neither_close_it_nor_cut_the_columns() {
        let mut boxes = Vec::new();
        for i in 0..6 {
            boxes.push(rect_box(520, 100 + i * 60, 960, 140 + i * 60));
            boxes.push(rect_box(40, 110 + i * 60, 480, 150 + i * 60));
        }
        // Rule pieces detected as boxes, across the whole gutter.
        boxes.push(rect_box(475, 150, 525, 190));
        boxes.push(rect_box(475, 330, 525, 370));
        let order = order_tops_over(boxes, &ruled());
        let lefts: Vec<u32> = order.iter().map(|t| t.1).filter(|&l| l != 475).collect();
        let mut expected = vec![520; 6];
        expected.extend([40; 6]);
        assert_eq!(lefts, expected);
    }

    #[test]
    fn verse_halves_in_one_row_stay_one_line_of_reading() {
        // Each row holds a right and a left half, the gap between them the
        // same on every row.
        let mut boxes = Vec::new();
        for i in 0..6 {
            boxes.push(rect_box(40, 100 + i * 60, 450, 140 + i * 60));
            boxes.push(rect_box(550, 102 + i * 60, 960, 142 + i * 60));
        }
        let order = order_tops(boxes);
        let expected: Vec<(u32, u32)> = (0..6)
            .flat_map(|i| [(102 + i * 60, 550), (100 + i * 60, 40)])
            .collect();
        assert_eq!(order, expected);
    }

    #[test]
    fn a_strip_narrower_than_a_column_beside_the_text_is_no_column() {
        // A damaged verse page the detector cut into pieces: ragged pieces
        // 4–5 line heights wide at the right, the rest of each line at the
        // left, rows not paired. Too narrow for a column: read row by row.
        let mut boxes = Vec::new();
        for i in 0..10 {
            let top = 100 + i * 60;
            boxes.push(rect_box(760 + (i % 3) * 20, top, 960, top + 40));
            boxes.push(rect_box(40, top + 25, 700, top + 65));
        }
        let tops: Vec<u32> = order_tops(boxes).iter().map(|t| t.0).collect();
        let mut sorted = tops.clone();
        sorted.sort_unstable();
        assert_eq!(tops, sorted);
    }

    #[test]
    fn a_single_column_with_short_lines_reads_row_by_row() {
        // Full lines, a short last line at the right and a centred page
        // number: no gap runs through the whole text.
        let mut boxes: Vec<DetectedTextBox> = (0..5)
            .map(|i| rect_box(40, 100 + i * 60, 960, 140 + i * 60))
            .collect();
        boxes.push(rect_box(700, 400, 960, 440));
        boxes.push(rect_box(480, 500, 520, 540));
        let order = order_tops(boxes);
        let tops: Vec<u32> = order.iter().map(|t| t.0).collect();
        assert_eq!(tops, vec![100, 160, 220, 280, 340, 400, 500]);
    }

    #[test]
    fn fragments_of_one_line_merge_and_rows_read_right_to_left() {
        let boxes = vec![
            rect_box(300, 10, 500, 50),
            rect_box(520, 12, 700, 52),
            rect_box(100, 100, 700, 140),
            rect_box(20, 10, 120, 50),
        ];
        let blank = GrayImage::from_pixel(800, 200, image::Luma([255]));
        let merged = line_boxes(&boxes, &blank);
        // 300–700 is one line (gap 20 < 60); the 20–120 box is 180 px away.
        assert_eq!(merged.len(), 3);
        assert_eq!((merged[0].rect.left, merged[0].rect.right), (300, 700));
        assert_eq!((merged[1].rect.left, merged[1].rect.right), (20, 120));
        assert_eq!(merged[2].rect.top, 100);
    }

    #[test]
    fn tall_box_splits_at_the_blank_row() {
        // Two ink bands (rows 10–30 and 50–70) inside one 80 px box; the
        // other boxes set the median height to 40.
        let mut gray = GrayImage::from_pixel(200, 300, image::Luma([255]));
        for y in (10..30).chain(50..70) {
            for x in 0..200 {
                gray.put_pixel(x, y, image::Luma([0]));
            }
        }
        let boxes = vec![
            rect_box(0, 0, 200, 80),
            rect_box(0, 100, 200, 140),
            rect_box(0, 150, 200, 190),
        ];
        let out = line_boxes(&boxes, &gray);
        assert_eq!(out.len(), 4);
        let cut = out[0].rect.bottom;
        assert!((30..50).contains(&cut), "cut at {cut}");
        assert_eq!(out[1].rect.top, cut);
    }

    #[test]
    fn cancel_while_waiting_for_a_load_returns_cancelled() {
        let dir = std::env::temp_dir().join(format!("ota-wait-{}", std::process::id()));
        std::fs::create_dir_all(&dir).expect("dir");
        let file = |name: &str| {
            let path = dir.join(name);
            std::fs::write(&path, b"not a model").expect("write");
            path.to_string_lossy().into_owned()
        };
        let models = OtaOcrModels {
            detector: file("det.onnx"),
            recognizer: file("rec.onnx"),
            keys: file("keys.txt"),
        };
        let cancel = CancelToken::new();
        let held = LOADING.lock().unwrap_or_else(PoisonError::into_inner);
        let waiter = {
            let cancel = cancel.clone();
            std::thread::spawn(move || ota_engine(&models, &cancel).map(|_| ()))
        };
        cancel.cancel();
        drop(held);
        let result = waiter.join().expect("join");
        let _ = std::fs::remove_dir_all(&dir);
        assert!(matches!(result, Err(ScanError::Cancelled)), "{result:?}");
    }

    #[test]
    fn loading_the_strip_engine_releases_the_kraken_engine() {
        let dir = std::env::temp_dir().join(format!("ota-strip-load-{}", std::process::id()));
        std::fs::create_dir_all(&dir).expect("dir");
        let file = |name: &str| {
            let path = dir.join(name);
            std::fs::write(&path, b"not a model").expect("write");
            path.to_string_lossy().into_owned()
        };
        let models = OtaOcrModels {
            detector: file("det.onnx"),
            recognizer: file("rec.onnx"),
            keys: file("keys.txt"),
        };
        let before = super::super::kraken::releases();
        let result = ota_engine(&models, &CancelToken::new()).map(|_| ());
        let _ = std::fs::remove_dir_all(&dir);
        assert!(result.is_err(), "garbage models must not load");
        assert!(super::super::kraken::releases() > before);
    }

    #[test]
    fn cancel_between_lines() {
        let boxes = vec![rect_box(0, 0, 100, 20), rect_box(0, 30, 100, 50)];
        let strip = || {
            Some(DewarpedStrip {
                image: image::RgbImage::new(96, 48),
                src_map: None,
            })
        };
        let cancel = CancelToken::new();
        let mut calls = 0;
        let result = recognize_strips(&boxes, vec![strip(), strip()], &cancel, |_| {
            calls += 1;
            cancel.cancel();
            Ok(firings("باتک", 0.1, 0.9))
        });
        assert!(matches!(result, Err(ScanError::Cancelled)), "{result:?}");
        assert_eq!(calls, 1);
    }

    #[test]
    fn low_confidence_line_is_kept_with_words_and_boxes() {
        let boxes = vec![rect_box(100, 0, 300, 20)];
        let strip = Some(DewarpedStrip {
            image: image::RgbImage::new(960, 48),
            src_map: None,
        });
        let cancel = CancelToken::new();
        let (lines, _) = recognize_strips(&boxes, vec![strip], &cancel, |_| {
            Ok(firings("دج با", 0.1, 0.35))
        })
        .expect("lines");
        assert_eq!(lines.len(), 1);
        let line = &lines[0];
        assert_eq!(line.direction, TextDirection::Rtl);
        assert_eq!(line.script, "Arab");
        assert_eq!(line.words.len(), 2);
        assert!(line.words.iter().all(|w| w.level == WordLevel::Unreadable));
        // Strip pixels 288–480 of 960 map onto page x 160–200 of the box.
        let q = &line.words[0].quad;
        assert!(
            (q.top_left.x - 160.0).abs() < 1e-3 && (q.top_right.x - 200.0).abs() < 1e-3,
            "{q:?}"
        );
        // Without measurable ink, boxes cover the line band without the
        // recognition margin, centred.
        let band = 20.0 / (1.0 + VERTICAL_GROWTH);
        let height = q.bottom_left.y - q.top_left.y;
        assert!((height - band).abs() < 1e-3, "{q:?}");
        assert!(
            ((q.top_left.y + q.bottom_left.y) * 0.5 - 10.0).abs() < 1e-3,
            "{q:?}"
        );
        let lq = &line.quad;
        assert!(
            (lq.bottom_left.y - lq.top_left.y - band).abs() < 1e-3,
            "{lq:?}"
        );
    }

    #[test]
    fn word_boxes_cover_the_ink_rows_of_the_strip() {
        // White strip with ink on rows 12..36 of 48; the box maps 1:1.
        let mut image = image::RgbImage::from_pixel(1000, 48, image::Rgb([240, 236, 230]));
        for y in 12..36 {
            for x in (300..500).step_by(3) {
                image.put_pixel(x, y, image::Rgb([20, 20, 24]));
            }
        }
        let boxes = vec![rect_box(100, 0, 300, 48)];
        let strip = Some(DewarpedStrip {
            image,
            src_map: None,
        });
        let (lines, _) = recognize_strips(&boxes, vec![strip], &CancelToken::new(), |_| {
            Ok(firings("دج با", 0.1, 0.9))
        })
        .expect("lines");
        let q = &lines[0].words[0].quad;
        assert!((q.top_left.y - 12.0).abs() < 1e-3, "{q:?}");
        assert!((q.bottom_left.y - 36.0).abs() < 1e-3, "{q:?}");
        let lq = &lines[0].quad;
        assert!((lq.top_left.y - 12.0).abs() < 1e-3 && (lq.bottom_left.y - 36.0).abs() < 1e-3);
    }

    /// 2000 × 48 strip with ink in every fourth column (3 px blank runs
    /// inside words) and, with `gap`, one wide blank gap.
    fn dotted_strip(gap: Option<std::ops::Range<u32>>) -> image::RgbImage {
        let mut image = image::RgbImage::from_pixel(2000, 48, image::Rgb([240, 240, 240]));
        for x in (0..2000).filter(|x| !gap.as_ref().is_some_and(|g| g.contains(x)) && x % 4 == 0) {
            for y in 10..38 {
                image.put_pixel(x, y, image::Rgb([10, 10, 10]));
            }
        }
        image
    }

    #[test]
    fn long_strip_is_read_in_chunks_with_positions_on_the_strip() {
        // The first cut falls in a 3 px run inside a word, the second in
        // the 40 px gap at 1600..1640.
        let boxes = vec![rect_box(0, 0, 2000, 48)];
        let strip = Some(DewarpedStrip {
            image: dotted_strip(Some(1600..1640)),
            src_map: None,
        });
        let mut widths = Vec::new();
        let (lines, _) = recognize_strips(&boxes, vec![strip], &CancelToken::new(), |chunk| {
            widths.push(chunk.width());
            // One two-letter word in the middle of every chunk.
            Ok(vec![
                StripChar {
                    ch: 'ب',
                    score: 0.9,
                    at: 0.45,
                },
                StripChar {
                    ch: 'ا',
                    score: 0.9,
                    at: 0.55,
                },
            ])
        })
        .expect("lines");
        assert_eq!(widths.len(), 3, "{widths:?}");
        assert!(widths.iter().all(|w| *w <= 960), "{widths:?}");
        let words = &lines[0].words;
        // The rightmost chunk is a word of its own; the first two pieces
        // join without a space.
        assert_eq!(words.len(), 2, "{words:?}");
        assert_eq!(words[0].text, "اب");
        assert_eq!(words[1].text, "اباب");
        let centre = |w: &RecognizedWord| (w.quad.top_left.x + w.quad.top_right.x) * 0.5;
        assert!(centre(&words[0]) > centre(&words[1]));
    }

    #[test]
    fn chunk_cut_in_an_inner_word_gap_adds_no_space() {
        // Only 3 px runs: every cut is inside a word.
        let chunks = strip_chunks(&dotted_strip(None), 960);
        assert!(chunks.len() >= 3, "{chunks:?}");
        assert!(chunks.iter().all(|c| !c.word_gap_before), "{chunks:?}");
        assert!(chunks.windows(2).all(|p| p[0].x1 == p[1].x0));
        // A wide gap in the cut window is a word gap.
        let chunks = strip_chunks(&dotted_strip(Some(700..740)), 960);
        assert!(chunks[1].word_gap_before, "{chunks:?}");
        assert!((700..740).contains(&chunks[1].x0), "{chunks:?}");
        // A strip without measurable ink is cut at the width limit, no space.
        let flat = image::RgbImage::from_pixel(2000, 48, image::Rgb([200, 200, 200]));
        let chunks = strip_chunks(&flat, 960);
        assert_eq!(chunks[1].x0, 960);
        assert!(!chunks[1].word_gap_before);
    }

    #[test]
    fn line_confidence_counts_letters_only() {
        let mut chars = firings("دج با", 0.1, 0.5);
        chars[2].score = 1.0;
        assert!((line_confidence(&chars) - 0.5).abs() < 1e-6);
        assert_eq!(line_confidence(&firings("  ", 0.1, 1.0)), 0.0);
        assert_eq!(line_confidence(&[]), 0.0);
    }

    #[test]
    fn space_between_tokens_comes_from_where_they_meet() {
        // Visual: Arabic word 0, Latin words 1 and 2, Arabic word 3; logical
        // order 3, (1 2), 0. Every whitespace firing has its own score.
        let mut chars = firings("دج ab cd اب", 0.1, 0.9);
        for (i, c) in chars.iter_mut().enumerate() {
            if c.ch == ' ' {
                c.score = 0.1 * i as f32;
            }
        }
        let spaces: Vec<(f32, f32)> = to_logical(&chars)
            .into_iter()
            .filter(|(c, _, _)| *c == ' ')
            .map(|(_, at, score)| (at, score))
            .collect();
        assert_eq!(logical_text(&chars), "با ab cd جد");
        // 3 | (1 2): words 2 and 3 meet at the space at index 8; inside the
        // phrase the space at index 5; (1 2) | 0: the space at index 2.
        let expected: Vec<(f32, f32)> = [8, 5, 2]
            .iter()
            .map(|&i| (chars[i].at, chars[i].score))
            .collect();
        assert_eq!(spaces.len(), 3);
        for (got, want) in spaces.iter().zip(&expected) {
            assert!(
                (got.0 - want.0).abs() < 1e-6 && (got.1 - want.1).abs() < 1e-6,
                "{spaces:?} vs {expected:?}"
            );
        }
    }

    #[test]
    fn upstream_digit_rule_revision_is_pinned() {
        // `book_ocr::restore_eastern_digit_runs` undoes one upstream RTL rule
        // and the strip path keeps the same digit order; a new translator-rs
        // revision must be checked for that rule before this pin moves. A
        // lock without any translator-rs git source is a local path build.
        let lock = include_str!("../../Cargo.lock");
        let pinned = format!(
            "translator-rs.git#{}",
            crate::book_ocr::UPSTREAM_DIGIT_RULE_REV
        );
        let sources: Vec<&str> = lock
            .lines()
            .filter(|l| l.contains("translator-rs.git#"))
            .collect();
        assert!(
            sources.iter().all(|l| l.contains(&pinned)),
            "translator-rs moved: re-check ppocr::reverse_visual_to_logical for Arabic-Indic digits"
        );
    }

    #[test]
    fn word_level_rule_is_pinned() {
        // Spec 8.3 values; the shared handwriting rule uses the same ones.
        assert_eq!(OK_THRESHOLD, 0.80);
        assert_eq!(UNREADABLE_THRESHOLD, 0.45);
        assert_eq!(GAP_FACTOR, 2.5);
        assert_eq!(word_level(0.799, false), WordLevel::Check);
        assert_eq!(word_level(0.80, true), WordLevel::Check);
        assert_eq!(word_level(0.45, false), WordLevel::Check);
        assert_eq!(word_level(0.449, true), WordLevel::Unreadable);
    }

    #[test]
    fn missing_models_are_a_model_error_without_paths() {
        let models = OtaOcrModels {
            detector: "/nonexistent/det.mnn".into(),
            recognizer: "/nonexistent/rec.mnn".into(),
            keys: "/nonexistent/keys.txt".into(),
        };
        let err = recognize_ottoman_page(
            models,
            "/nonexistent/page.png".into(),
            "ottoman-print".into(),
            CancelToken::new(),
        )
        .expect_err("missing models");
        match err {
            ScanError::Model { reason } => assert!(!reason.contains("nonexistent"), "{reason}"),
            other => panic!("{other:?}"),
        }
    }

    fn edit_distance(a: &[char], b: &[char]) -> usize {
        let mut prev: Vec<usize> = (0..=b.len()).collect();
        for (i, ca) in a.iter().enumerate() {
            let mut row = vec![i + 1; b.len() + 1];
            for (j, cb) in b.iter().enumerate() {
                row[j + 1] = (prev[j] + usize::from(ca != cb))
                    .min(prev[j + 1] + 1)
                    .min(row[j] + 1);
            }
            prev = row;
        }
        prev[b.len()]
    }

    fn cer(gt: &str, hyp: &str) -> f64 {
        let (g, h): (Vec<char>, Vec<char>) = (gt.chars().collect(), hyp.chars().collect());
        edit_distance(&g, &h) as f64 / g.len().max(1) as f64
    }

    fn iou(a: [f32; 4], b: [f32; 4]) -> f32 {
        let iw = (a[2].min(b[2]) - a[0].max(b[0])).max(0.0);
        let ih = (a[3].min(b[3]) - a[1].max(b[1])).max(0.0);
        let inter = iw * ih;
        let area = |r: [f32; 4]| (r[2] - r[0]) * (r[3] - r[1]);
        inter / (area(a) + area(b) - inter)
    }

    fn aabb(q: &DocumentQuad) -> [f32; 4] {
        let xs = q.corners().map(|p| p.x);
        let ys = q.corners().map(|p| p.y);
        let min = |v: [f32; 4]| v.into_iter().fold(f32::INFINITY, f32::min);
        let max = |v: [f32; 4]| v.into_iter().fold(f32::NEG_INFINITY, f32::max);
        [min(xs), min(ys), max(xs), max(ys)]
    }

    /// Reads synthetic Ottoman lines drawn from S1 text with their word
    /// boxes (`line.png`, `line.gt.txt`, `line.boxes.json` in every folder
    /// listed in `OKUMAHANE_OTA_LINES`, colon-separated) with the PP-OCRv5
    /// detector and Arabic recognizer under `OKUMAHANE_OCR_MODELS`. The strip
    /// path must stay within 0.05 CER of the book OCR path on the same line,
    /// and the word boxes must reach a mean IoU of 0.6 over the ground-truth
    /// words, each ground-truth word scored with its best-overlapping
    /// recognized box. A word the recognizer drops or joins to a neighbour
    /// scores low here, so this gate covers recognition as well as box
    /// placement. The IoU of each recognized box with the union of the
    /// ground-truth words it covers is printed as a placement-only figure.
    /// Synthetic CER is optimistic.
    ///
    /// Known failure: synthetic line 8 scores 0.570, because the recognizer
    /// fires no space between `١٣٣٩` and `٢٥`. The gate is open until the
    /// Ottoman recognizer is tuned (user-questions 23); a red line 8 is not
    /// a regression.
    #[test]
    #[ignore = "needs local OCR models and synthetic line fixtures; line 8 fails the IoU gate (known, user-questions 23)"]
    fn recognizes_synthetic_ottoman_line() {
        use crate::ota::normalize::eval_normalize;
        let base =
            PathBuf::from(std::env::var("OKUMAHANE_OCR_MODELS").expect("OKUMAHANE_OCR_MODELS"));
        let find = |name: &str| {
            let nested = base.join("ppocr/PP-OCRv5").join(name);
            let path = if nested.is_file() {
                nested
            } else {
                base.join(name)
            };
            path.to_string_lossy().into_owned()
        };
        let models = OtaOcrModels {
            detector: find("PP-OCRv5_mobile_det_int8.mnn"),
            recognizer: find("arabic_PP-OCRv5_mobile_rec_infer_int8.mnn"),
            keys: find("arabic_PP-OCRv5_keys.txt"),
        };
        let engine = ota_engine(&models, &CancelToken::new()).expect("engine");
        let dirs = std::env::var("OKUMAHANE_OTA_LINES").expect("OKUMAHANE_OTA_LINES");
        for dir in dirs.split(':').map(PathBuf::from) {
            let gt = eval_normalize(&std::fs::read_to_string(dir.join("line.gt.txt")).unwrap());
            let boxes: Vec<[f32; 4]> = serde_json::from_str(
                &std::fs::read_to_string(dir.join("line.boxes.json")).unwrap(),
            )
            .unwrap();
            let image_path = dir.join("line.png");

            let image = image::open(&image_path).expect("image");
            let detected = engine
                .detect_only_image(&image, PpocrProfile::Still)
                .unwrap();
            let scripts = vec![PpocrScript::Arabic; detected.len()];
            let mut baseline_lines = engine
                .recognize_text_in_boxes_image(
                    &image,
                    &detected,
                    &scripts,
                    PpocrProfile::Still,
                    None,
                )
                .unwrap();
            baseline_lines.sort_by(|a, b| b.rect.right.cmp(&a.rect.right));
            let baseline: Vec<String> = baseline_lines
                .iter()
                .map(|l| crate::book_ocr::restore_eastern_digit_runs(&l.text))
                .collect();
            let baseline_cer = cer(&gt, &eval_normalize(&baseline.join(" ")));

            let page = recognize_ottoman_page(
                models.clone(),
                image_path.to_string_lossy().into_owned(),
                "ottoman-print".into(),
                CancelToken::new(),
            )
            .expect("page");
            let words: Vec<&RecognizedWord> = page.lines.iter().flat_map(|l| &l.words).collect();
            let text: Vec<&str> = words.iter().map(|w| w.text.as_str()).collect();
            let strip_cer = cer(&gt, &eval_normalize(&text.join(" ")));
            let ious: Vec<f32> = boxes
                .iter()
                .map(|g| {
                    words
                        .iter()
                        .map(|w| iou(*g, aabb(&w.quad)))
                        .fold(0.0, f32::max)
                })
                .collect();
            eprintln!(
                "{}: strip CER {strip_cer:.3}, book OCR CER {baseline_cer:.3}, words {}/{}, IoU {:?}, levels {:?} (sentetik CER iyimserdir)",
                dir.display(),
                words.len(),
                boxes.len(),
                ious.iter()
                    .map(|v| (v * 100.0).round() / 100.0)
                    .collect::<Vec<_>>(),
                words
                    .iter()
                    .map(|w| (w.level, (w.confidence * 100.0).round() / 100.0))
                    .collect::<Vec<_>>()
            );
            eprintln!(
                "  words {text:?}\n  boxes {:?}\n  truth {boxes:?}",
                words
                    .iter()
                    .map(|w| aabb(&w.quad).map(|v| v.round()))
                    .collect::<Vec<_>>()
            );
            assert!(
                strip_cer < baseline_cer + 0.05,
                "{strip_cer} vs {baseline_cer}"
            );
            let placed: Vec<f32> = words
                .iter()
                .map(|w| {
                    let p = aabb(&w.quad);
                    let covered = boxes
                        .iter()
                        .filter(|g| {
                            (p[2].min(g[2]) - p[0].max(g[0])).max(0.0) > 0.5 * (g[2] - g[0])
                        })
                        .fold(None, |acc: Option<[f32; 4]>, g| {
                            Some(acc.map_or(*g, |a| {
                                [
                                    a[0].min(g[0]),
                                    a[1].min(g[1]),
                                    a[2].max(g[2]),
                                    a[3].max(g[3]),
                                ]
                            }))
                        });
                    covered.map_or(0.0, |g| iou(p, g))
                })
                .collect();
            let mean = placed.iter().sum::<f32>() / placed.len().max(1) as f32;
            let per_truth = ious.iter().sum::<f32>() / ious.len().max(1) as f32;
            eprintln!(
                "  IoU per ground-truth word mean {per_truth:.3}; placement only (recognized box vs covered truth) {placed:?}, mean {mean:.3}"
            );
            assert!(
                per_truth >= 0.6,
                "mean IoU over ground-truth words {per_truth}: {ious:?}"
            );
        }
    }
}
