//! Printed Ottoman (Naskh) page recognition with the OpenITI Kraken
//! `all_arabic_scripts` line recognizer (CC0), converted to MNN.
//!
//! The PP-OCR detector finds the text boxes and the strip path's line repair
//! joins them into lines ([`super::ocr::line_boxes`]). Each line's page
//! rectangle is cut from the grayscale page, scaled to [`LINE_HEIGHT`] pixels
//! (Lanczos), padded by [`PAD`] white columns on both sides and inverted
//! (`1 − x / 255`), as Kraken prepares a baseline line. The network gives
//! one class score column per 8 input columns; greedy CTC
//! (blank 0, repeats merged) turns them into characters in visual order,
//! each with the highest probability of its run as its score. Words, their
//! boxes, logical order and confidence then come from the strip path's word
//! rule ([`super::ocr::words_rtl`]), so callers get the same
//! [`RecognizedPage`] as from [`super::ocr::recognize_ottoman_page`].
//!
//! Every line the detector found keeps an entry in reading order. A line
//! whose mean letter score is below [`LOW_LINE_SCORE`] keeps its words, all
//! `Unreadable`, so the reader marks the line instead of leaving it out. A
//! box of text-line size ([`TEXT_LINE_HEIGHT_SHARE`], [`TEXT_LINE_WIDTH`])
//! the network reads no letters in (a faded, stained or blurred line) keeps
//! one `Unreadable` word without text over the whole line
//! ([`is_unreadable_line`]); only a smaller box without letters (a rule, a
//! speck) keeps no words. When more than
//! [`MAX_LOW_LINE_SHARE`] of a page's lines are low, more than
//! [`MAX_FLAGGED_SHARE`] of the words of its other lines are not `Ok`, or
//! the Kraken engine cannot read at all, the page is read again by the strip
//! path with the fallback models, when the caller gives them
//! ([`needs_fallback`]). A weak page keeps the strip read only when that read
//! offers more letters outside low lines ([`shown_letters`]).
//!
//! A page whose lines lean ([`super::deskew::page_lean`], between
//! [`super::deskew::MIN_LEAN`] and [`super::deskew::MAX_LEAN`]) is turned
//! level before its lines are cut; the boxes of the result are in the
//! original page's pixels. Lines come in reading order, column by column
//! where the page has columns ([`super::ocr::line_boxes`]).
//!
//! Before scaling, each line piece is divided by its paper level per column
//! ([`paper_levels`]), so a shadow or a darker paper along the line reads as
//! paper.
//!
//! Lines are read by [`WORKERS`] single-thread engines in parallel; each
//! worker holds one line's input at a time, and a line wider than
//! [`MAX_INPUT_WIDTH`] after scaling is read in pieces, so memory stays
//! bounded whatever the page. `cancel` is checked before every line.
//!
//! Everything runs on the device; nothing is sent anywhere. Errors carry
//! kinds only, never text or file names.

use std::collections::HashMap;
use std::num::NonZeroUsize;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

use image::imageops::FilterType;
use image::{DynamicImage, GrayImage};
use mnn_sys::{
    InferenceConfig, MemoryMode, ModuleEngine, NamedInput, PowerMode, PrecisionMode, TensorData,
};
use translator::OrientedRect;
use translator::ocr::DetectedTextBox;
use translator_ocr::ppocr::{PpocrEngine, StripChar};

use super::deskew::{Level, MAX_LEAN, MIN_LEAN, page_lean};
use super::ocr::{
    LEVEL_OPTIONS, OtaOcrModels, StripChunk, StripGeometry, ink_band, line_boxes, line_confidence,
    strip_chunks, words_rtl,
};
use crate::book_ocr::detect_page_boxes;
use crate::scan::pdf_writer::decode_processed;
use crate::scan::{
    CancelToken, RecognizedLine, RecognizedPage, RecognizedWord, ScanError, TextDirection,
    WordLevel,
};

/// Version prefix stored with every page this path reads; the recognizer
/// file's name follows it.
pub const KRAKEN_OCR_VERSION: &str = "ota-kraken-1";
/// Height of a line image as the network reads it.
pub const LINE_HEIGHT: u32 = 120;
/// White columns added on each side of a scaled line.
pub const PAD: u32 = 16;
/// Words of a line whose mean letter score is below this are `Unreadable`.
pub const LOW_LINE_SCORE: f32 = 0.5;
/// A page with a larger share of low lines ([`LOW_LINE_SCORE`]) is read
/// again by the fallback recognizer.
pub const MAX_LOW_LINE_SHARE: f32 = 0.25;
/// A page whose words outside low lines are more often than this not `Ok`
/// is read again by the fallback recognizer.
pub const MAX_FLAGGED_SHARE: f32 = 0.20;
/// Widest scaled line read in one pass, in network input pixels. The first
/// convolution's output for one pass is `32 × 120 × width` floats (about
/// 37 MB at this width), so this caps a worker's memory.
pub const MAX_INPUT_WIDTH: u32 = 2400;
/// Engines reading lines at the same time, one thread each: two big cores
/// on the target phones.
pub const WORKERS: usize = 2;
/// Network input and output names in the converted model.
const INPUT: &str = "x";
const OUTPUT: &str = "logits";

/// The Kraken recognizer's engines: the PP-OCR detector and [`WORKERS`]
/// single-thread recognizer engines with the model's codec.
struct KrakenEngine {
    detector: PpocrEngine,
    workers: Vec<Mutex<ModuleEngine>>,
    codec: Codec,
}

/// Engine built from the last requested model files; see the strip path's
/// cache in `ocr.rs`, which this one mirrors.
static KRAKEN_ENGINE: Mutex<Option<(OtaOcrModels, Arc<KrakenEngine>)>> = Mutex::new(None);
static RELEASES: AtomicU64 = AtomicU64::new(0);
static LOADING: Mutex<()> = Mutex::new(());

/// Whether an engine is cached.
pub(crate) fn engine_loaded() -> bool {
    KRAKEN_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .is_some()
}

/// Drops the cached engine so its models leave memory. It does not wait for
/// a model load in progress.
pub(crate) fn release_engine() {
    RELEASES.fetch_add(1, Ordering::SeqCst);
    *KRAKEN_ENGINE.lock().unwrap_or_else(PoisonError::into_inner) = None;
}

/// Number of `release_engine` calls so far.
#[cfg(test)]
pub(crate) fn releases() -> u64 {
    RELEASES.load(Ordering::SeqCst)
}

/// Class index to characters: entry 0 is the CTC blank and holds nothing.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Codec {
    labels: Vec<Vec<char>>,
}

impl Codec {
    /// Parses the codec file: a JSON object from class index (`"1"`, `"2"`,
    /// …) to its label string. Every index from 1 to the largest must be
    /// present with a non-empty label; index 0 is the blank and must not be.
    pub(crate) fn parse(json: &str) -> Result<Self, ScanError> {
        let bad = || ScanError::Model {
            reason: "OCR codec is invalid".to_string(),
        };
        let map: HashMap<String, String> = serde_json::from_str(json).map_err(|_| bad())?;
        let mut entries = Vec::with_capacity(map.len());
        for (k, v) in map {
            let index: usize = k.parse().map_err(|_| bad())?;
            if index == 0 || v.is_empty() {
                return Err(bad());
            }
            entries.push((index, v));
        }
        if entries.is_empty() {
            return Err(bad());
        }
        entries.sort_unstable_by_key(|e| e.0);
        let mut labels = vec![Vec::new()];
        for (expected, (index, label)) in (1..).zip(entries) {
            if index != expected {
                return Err(bad());
            }
            labels.push(label.chars().collect());
        }
        Ok(Self { labels })
    }

    /// Number of network classes, the blank included.
    pub(crate) fn classes(&self) -> usize {
        self.labels.len()
    }
}

/// Network input of one line piece: the grayscale piece scaled to
/// [`LINE_HEIGHT`] (width keeps the aspect, at least 1), [`PAD`] white
/// columns on each side, values `1 − v / 255` so paper is 0 and ink near 1.
/// Returns the input and its width; the scaled piece starts at column `PAD`.
pub(crate) fn line_input(piece: &GrayImage) -> (Vec<f32>, usize) {
    let (w, h) = piece.dimensions();
    let scaled_w = if h == 0 {
        1
    } else {
        ((w as f64 * LINE_HEIGHT as f64 / h as f64).round() as u32).max(1)
    };
    let width = (scaled_w + 2 * PAD) as usize;
    let mut input = vec![0.0f32; LINE_HEIGHT as usize * width];
    if w == 0 || h == 0 {
        return (input, width);
    }
    let scaled = image::imageops::resize(piece, scaled_w, LINE_HEIGHT, FilterType::Lanczos3);
    let paper = paper_levels(&scaled);
    for (y, row) in input.chunks_exact_mut(width).enumerate() {
        for x in 0..scaled_w as usize {
            let v = scaled.get_pixel(x as u32, y as u32).0[0] as f32;
            row[PAD as usize + x] = (1.0 - v / paper[x]).clamp(0.0, 1.0);
        }
    }
    (input, width)
}

/// Paper brightness under each column of a scaled line: the brightest pixel
/// within [`PAPER_WINDOW`] columns either side, at least [`MIN_PAPER`].
/// Dividing by it evens out a shadow or a darker paper along the line.
fn paper_levels(scaled: &GrayImage) -> Vec<f32> {
    let (w, h) = scaled.dimensions();
    let column_max: Vec<u8> = (0..w)
        .map(|x| {
            (0..h)
                .map(|y| scaled.get_pixel(x, y).0[0])
                .max()
                .unwrap_or(255)
        })
        .collect();
    let n = column_max.len();
    (0..n)
        .map(|x| {
            let (a, b) = (
                x.saturating_sub(PAPER_WINDOW),
                (x + PAPER_WINDOW + 1).min(n),
            );
            column_max[a..b]
                .iter()
                .copied()
                .max()
                .unwrap_or(255)
                .max(MIN_PAPER) as f32
        })
        .collect()
}

/// Columns either side searched for the paper level, in scaled pixels.
const PAPER_WINDOW: usize = LINE_HEIGHT as usize / 2;
/// Darkest value taken as paper; a darker column is mostly ink.
const MIN_PAPER: u8 = 96;

/// Greedy CTC decode of one line piece's network output `logits`
/// (`classes × frames`, class-major as the network writes `1×C×1×T`).
/// Each frame's best class is taken; runs of one class merge, blanks (class
/// 0) separate them. A character's score is the highest softmax probability
/// of its run; its `at` is the centre of the run's best frame, mapped from
/// the network input (`input_width` columns, the scaled piece of
/// `scaled_width` columns starting at [`PAD`]) to a fraction of the piece,
/// clamped to `[0, 1]`. Characters come in visual (left-to-right) order;
/// paired brackets are mirrored, since in a right-to-left line the network
/// names the glyph it sees, not the character that draws it.
pub(crate) fn ctc_decode(
    logits: &[f32],
    codec: &Codec,
    frames: usize,
    input_width: usize,
    scaled_width: usize,
) -> Vec<StripChar> {
    let classes = codec.classes();
    if frames == 0 || logits.len() < classes * frames {
        return Vec::new();
    }
    let frame_w = input_width as f32 / frames as f32;
    let at = |t: usize| {
        let x = (t as f32 + 0.5) * frame_w - PAD as f32;
        (x / scaled_width.max(1) as f32).clamp(0.0, 1.0)
    };
    let mut out: Vec<StripChar> = Vec::new();
    // (class, best probability, frame of it)
    let mut run: Option<(usize, f32, usize)> = None;
    let close = |out: &mut Vec<StripChar>, run: Option<(usize, f32, usize)>| {
        if let Some((class, p, t)) = run {
            out.extend(codec.labels[class].iter().map(|&ch| StripChar {
                ch: mirror(ch),
                score: p,
                at: at(t),
            }));
        }
    };
    let mut prev = 0usize;
    for t in 0..frames {
        let column = |c: usize| logits[c * frames + t];
        let (best, max) = (0..classes).fold((0usize, f32::NEG_INFINITY), |b, c| {
            let v = column(c);
            if v > b.1 { (c, v) } else { b }
        });
        let sum: f32 = (0..classes).map(|c| (column(c) - max).exp()).sum();
        let p = 1.0 / sum;
        if best == 0 {
            close(&mut out, run.take());
        } else if best == prev {
            if let Some(r) = run.as_mut()
                && p > r.1
            {
                r.1 = p;
                r.2 = t;
            }
        } else {
            close(&mut out, run.take());
            run = Some((best, p, t));
        }
        prev = best;
    }
    close(&mut out, run);
    out
}

/// The character a right-to-left line draws with the glyph of `c`.
fn mirror(c: char) -> char {
    match c {
        '(' => ')',
        ')' => '(',
        '[' => ']',
        ']' => '[',
        '{' => '}',
        '}' => '{',
        '<' => '>',
        '>' => '<',
        '\u{ab}' => '\u{bb}',
        '\u{bb}' => '\u{ab}',
        other => other,
    }
}

/// Word level on the Kraken path: the strip path's rule
/// ([`super::ocr::word_level`]) at [`KRAKEN_OK_THRESHOLD`] and
/// [`KRAKEN_UNREADABLE_THRESHOLD`].
pub(crate) fn word_level(confidence: f32, gap_suspect: bool) -> WordLevel {
    crate::scan::word_level(
        confidence,
        gap_suspect,
        None,
        crate::scan::handwriting::HandwritingOptions {
            ok_threshold: KRAKEN_OK_THRESHOLD,
            unreadable_threshold: KRAKEN_UNREADABLE_THRESHOLD,
            ..LEVEL_OPTIONS
        },
    )
}

/// Lowest word confidence (lowest letter score) read as `Ok` on this path.
///
/// On S3 (30 public-domain pages, ground truth not human-checked) no
/// threshold reaches the 95% target: the share of correct words among `Ok`
/// words stays between 0.68 and 0.74 from 0.30 to 0.99, because most wrong
/// words are word-gap or single-letter errors read with high scores. Words
/// below 0.50 are right about a third of the time, words from 0.50 to 0.80
/// about two thirds, as often as the rest, so 0.50 is the cut that carries
/// information: 7.6% of the words are flagged and about two thirds of the
/// `Ok` words are right. `Ok` is therefore no reliability claim, and `Ok`
/// words carry no mark of their own: every page this path reads carries a
/// page note that it is a machine reading to check (the app's
/// `OttomanPageSummary`).
pub const KRAKEN_OK_THRESHOLD: f32 = 0.50;
/// Word confidence below which a word is unreadable on this path. Lower
/// than the strip path's: words between 0.30 and 0.45 were still right
/// about a quarter of the time on S3, too often to hide them.
pub const KRAKEN_UNREADABLE_THRESHOLD: f32 = 0.30;

/// One read line: its words, each word's suspect-gap flag, its line
/// confidence and its page quad.
type ReadLine = (RecognizedLine, Vec<bool>);

/// A line without words at the page rectangle `rect` with line score
/// `confidence`.
fn empty_line(rect: translator::Rect, confidence: f32) -> ReadLine {
    let oriented = OrientedRect::axis_aligned(rect);
    let geometry = StripGeometry {
        width: (rect.right - rect.left).max(1),
        height: (rect.bottom - rect.top).max(1),
        band: (0.0, 1.0),
        src_map: None,
        oriented,
    };
    (
        RecognizedLine {
            words: Vec::new(),
            direction: TextDirection::Rtl,
            script: "Arab".to_string(),
            line_confidence: confidence,
            quad: geometry.quad(0.0, geometry.width as f32),
        },
        Vec::new(),
    )
}

/// The line at the page rectangle `rect` the network read no letters in:
/// one `Unreadable` word without text over the whole line, with line score
/// `confidence`, so the reader marks the line and counts it.
fn unreadable_line(rect: translator::Rect, confidence: f32) -> ReadLine {
    let (mut line, _) = empty_line(rect, confidence);
    line.words.push(RecognizedWord {
        text: String::new(),
        quad: line.quad.clone(),
        confidence,
        level: WordLevel::Unreadable,
    });
    (line, vec![false])
}

/// Reads one line box from `gray` with `forward` (input, shape → logits,
/// shape). A box lower than `sizes.min_height` (a rule, an underline: scaled
/// to the line height it would cost many passes and hold no text) comes back
/// without words and a score of 0. A box read without letters comes back as
/// an [`unreadable_line`] when it has the size of a text line
/// ([`LineSizes::is_text_line`]), else without words, with its score. On a
/// line with a mean letter score below [`LOW_LINE_SCORE`] every word is
/// `Unreadable`.
fn read_line<F>(
    gray: &GrayImage,
    line: &DetectedTextBox,
    sizes: LineSizes,
    codec: &Codec,
    forward: &F,
) -> Result<ReadLine, ScanError>
where
    F: Fn(&[f32], &[usize]) -> Result<(Vec<f32>, Vec<usize>), ScanError>,
{
    let r = line.rect;
    let (pw, ph) = gray.dimensions();
    let (x0, y0) = (r.left.min(pw), r.top.min(ph));
    let (w, h) = (r.right.min(pw) - x0, r.bottom.min(ph) - y0);
    if w == 0 || h == 0 || h < sizes.min_height {
        return Ok(empty_line(r, 0.0));
    }
    let crop = image::imageops::crop_imm(gray, x0, y0, w, h).to_image();
    let rgb = DynamicImage::ImageLuma8(crop.clone()).into_rgb8();
    let max_piece = ((MAX_INPUT_WIDTH as u64 * h as u64) / LINE_HEIGHT as u64).max(2) as u32;
    let mut chars: Vec<StripChar> = Vec::new();
    for StripChunk {
        x0: c0,
        x1: c1,
        word_gap_before,
    } in strip_chunks(&rgb, max_piece)
    {
        let piece = image::imageops::crop_imm(&crop, c0, 0, c1 - c0, h).to_image();
        let (input, width) = line_input(&piece);
        let scaled = width - 2 * PAD as usize;
        let (logits, shape) = forward(&input, &[1, 1, LINE_HEIGHT as usize, width])?;
        if shape.len() != 4 || shape[1] != codec.classes() {
            return Err(engine_failed());
        }
        let read = ctc_decode(&logits, codec, shape[3], width, scaled);
        if word_gap_before && !chars.is_empty() && !read.is_empty() {
            chars.push(StripChar {
                ch: ' ',
                score: 1.0,
                at: c0 as f32 / w as f32,
            });
        }
        let (offset, span) = (c0 as f32, (c1 - c0) as f32);
        chars.extend(read.into_iter().map(|c| StripChar {
            at: (offset + c.at * span) / w as f32,
            ..c
        }));
    }
    let confidence = line_confidence(&chars);
    if chars.iter().all(|c| c.ch.is_whitespace()) {
        let rect = translator::Rect {
            left: x0,
            top: y0,
            right: x0 + w,
            bottom: y0 + h,
        };
        return Ok(if sizes.is_text_line(w, h) {
            unreadable_line(rect, confidence)
        } else {
            empty_line(rect, confidence)
        });
    }
    let geometry = StripGeometry {
        width: w,
        height: h,
        band: ink_band(&rgb).unwrap_or((0.0, 1.0)),
        src_map: None,
        oriented: OrientedRect::axis_aligned(translator::Rect {
            left: x0,
            top: y0,
            right: x0 + w,
            bottom: y0 + h,
        }),
    };
    let spans = words_rtl(&chars, w as f32);
    let gaps = spans.iter().map(|s| s.gap_suspect).collect();
    let low = confidence < LOW_LINE_SCORE;
    let words = spans
        .into_iter()
        .map(|s| RecognizedWord {
            quad: geometry.quad(s.x0, s.x1),
            level: if low {
                WordLevel::Unreadable
            } else {
                word_level(s.confidence, s.gap_suspect)
            },
            confidence: s.confidence,
            text: s.text,
        })
        .collect();
    Ok((
        RecognizedLine {
            words,
            direction: TextDirection::Rtl,
            script: "Arab".to_string(),
            line_confidence: confidence,
            quad: geometry.quad(0.0, w as f32),
        },
        gaps,
    ))
}

/// Reads `lines` of `gray` with `workers` parallel workers; worker `i` runs
/// `forward(i, input, shape)`. Every line box gives one line, in order; the
/// words of low lines are `Unreadable` ([`read_line`]). Every worker checks `cancel` before each line, and the first
/// error stops the others before their next line.
#[allow(clippy::type_complexity)]
pub(crate) fn read_lines<F>(
    gray: &GrayImage,
    lines: &[DetectedTextBox],
    codec: &Codec,
    workers: usize,
    cancel: &CancelToken,
    forward: F,
) -> Result<(Vec<RecognizedLine>, Vec<Vec<bool>>), ScanError>
where
    F: Fn(usize, &[f32], &[usize]) -> Result<(Vec<f32>, Vec<usize>), ScanError> + Sync,
{
    let sizes = LineSizes::of(lines);
    let next = AtomicUsize::new(0);
    let failed = AtomicBool::new(false);
    let results: Mutex<Vec<Option<ReadLine>>> = Mutex::new(vec![None; lines.len()]);
    let first_error: Mutex<Option<ScanError>> = Mutex::new(None);
    let work = |worker: usize| {
        let forward = |input: &[f32], shape: &[usize]| forward(worker, input, shape);
        loop {
            if failed.load(Ordering::SeqCst) {
                return;
            }
            let i = next.fetch_add(1, Ordering::SeqCst);
            let Some(line) = lines.get(i) else { return };
            let read = cancel
                .check()
                .and_then(|()| read_line(gray, line, sizes, codec, &forward));
            match read {
                Ok(read) => results.lock().unwrap_or_else(PoisonError::into_inner)[i] = Some(read),
                Err(e) => {
                    failed.store(true, Ordering::SeqCst);
                    first_error
                        .lock()
                        .unwrap_or_else(PoisonError::into_inner)
                        .get_or_insert(e);
                    return;
                }
            }
        }
    };
    let workers = workers.clamp(1, lines.len().max(1));
    if workers == 1 {
        work(0);
    } else {
        std::thread::scope(|scope| {
            for worker in 1..workers {
                let work = &work;
                scope.spawn(move || work(worker));
            }
            work(0);
        });
    }
    if let Some(e) = first_error
        .into_inner()
        .unwrap_or_else(PoisonError::into_inner)
    {
        return Err(e);
    }
    let (lines, gaps) = results
        .into_inner()
        .unwrap_or_else(PoisonError::into_inner)
        .into_iter()
        .flatten()
        .unzip();
    Ok((lines, gaps))
}

/// Boxes lower than this share of the page's median line height hold no
/// line of text.
const MIN_LINE_HEIGHT_SHARE: f32 = 0.3;
/// A box at least this share of the page's median line height high...
pub const TEXT_LINE_HEIGHT_SHARE: f32 = 0.6;
/// ...and at least this many median line heights wide has the size of a
/// line of text: read without letters, it is a damaged line, not a rule or
/// a speck.
pub const TEXT_LINE_WIDTH: f32 = 3.0;

/// Box sizes of one page's lines, from the median height of its boxes.
#[derive(Debug, Clone, Copy)]
struct LineSizes {
    /// The lowest box height read as a line: [`MIN_LINE_HEIGHT_SHARE`] of
    /// the median height, at least 2 px.
    min_height: u32,
    /// The median box height.
    median: u32,
}

impl LineSizes {
    fn of(lines: &[DetectedTextBox]) -> Self {
        let mut heights: Vec<u32> = lines.iter().map(|l| l.rect.height()).collect();
        heights.sort_unstable();
        let median = heights.get(heights.len() / 2).copied().unwrap_or(0);
        LineSizes {
            min_height: ((median as f32 * MIN_LINE_HEIGHT_SHARE) as u32).max(2),
            median,
        }
    }

    /// True when a box `w` × `h` px has the size of a line of text
    /// ([`TEXT_LINE_HEIGHT_SHARE`], [`TEXT_LINE_WIDTH`]).
    fn is_text_line(self, w: u32, h: u32) -> bool {
        let median = self.median as f32;
        h as f32 >= median * TEXT_LINE_HEIGHT_SHARE && w as f32 >= median * TEXT_LINE_WIDTH
    }
}

/// True when `line` is a text line read without letters
/// ([`unreadable_line`]): one `Unreadable` word without text.
pub fn is_unreadable_line(line: &RecognizedLine) -> bool {
    matches!(line.words.as_slice(), [w] if w.text.is_empty() && w.level == WordLevel::Unreadable)
}

/// True when a line is low: below [`LOW_LINE_SCORE`], without words, or a
/// text line read without letters ([`is_unreadable_line`]).
pub fn is_low_line(line: &RecognizedLine) -> bool {
    line.words.is_empty() || is_unreadable_line(line) || line.line_confidence < LOW_LINE_SCORE
}

/// True when the Kraken read of a page is too weak to show: more than
/// [`MAX_LOW_LINE_SHARE`] of its lines are low ([`is_low_line`]), or more
/// than [`MAX_FLAGGED_SHARE`] of the words of its other lines are not `Ok`.
/// A blurred, skewed, noisy or unsupported-script page gives many such lines
/// or words; a page without lines does not count as weak.
pub fn needs_fallback(lines: &[RecognizedLine]) -> bool {
    if lines.is_empty() {
        return false;
    }
    let low = lines.iter().filter(|l| is_low_line(l)).count();
    let words = lines
        .iter()
        .filter(|l| !is_low_line(l))
        .flat_map(|l| &l.words);
    let (total, flagged) = words.fold((0usize, 0usize), |(n, f), w| {
        (n + 1, f + usize::from(w.level != WordLevel::Ok))
    });
    low as f32 > MAX_LOW_LINE_SHARE * lines.len() as f32
        || flagged as f32 > MAX_FLAGGED_SHARE * total as f32
}

/// A page with each word's suspect-gap flag, as the readers return it.
type GappedPage = (RecognizedPage, Vec<Vec<bool>>);

/// Letters (alphabetic characters) of the words on a page's lines that are
/// not low ([`is_low_line`]): the text a read offers above the low-line
/// score. The two recognizers' word levels are not on one scale (the strip
/// path flags most of its words), so a weak Kraken page and its strip read
/// are compared on this count.
///
/// Chosen over the letters of words that are not `Unreadable`, over all
/// letters and over always taking the strip read, on degraded copies of
/// three S3 pages (blur, shadow, noise + JPEG, skew; the same pages, no
/// separate validation set; ground truth not human-checked). Mean page CER
/// over the weak pages, Mac / emulator: Kraken alone 0.400 / 0.396, always
/// the strip read 0.247 / 0.445, this count 0.279 / 0.322, the better read
/// of each page 0.242 / 0.322.
pub fn shown_letters(lines: &[RecognizedLine]) -> usize {
    lines
        .iter()
        .filter(|l| !is_low_line(l))
        .flat_map(|l| &l.words)
        .map(|w| w.text.chars().filter(|c| c.is_alphabetic()).count())
        .sum()
}

/// The Kraken read `kraken` unless it should not be shown and `fallback` can
/// read the page instead: on a model or engine error of the Kraken path, and
/// on a weak page ([`needs_fallback`]) whose fallback read offers more
/// letters outside low lines ([`shown_letters`]). A weak page whose fallback read
/// fails with other than cancellation, or reads no more letters, is still
/// returned; cancellation always ends the read.
pub(crate) fn with_fallback<K, B>(
    kraken: K,
    fallback: Option<B>,
    cancel: &CancelToken,
) -> Result<GappedPage, ScanError>
where
    K: FnOnce() -> Result<GappedPage, ScanError>,
    B: FnOnce() -> Result<GappedPage, ScanError>,
{
    let Some(fallback) = fallback else {
        return kraken();
    };
    match kraken() {
        Err(ScanError::Model { .. } | ScanError::Engine { .. }) => {
            cancel.check()?;
            fallback()
        }
        Err(e) => Err(e),
        Ok(read) if needs_fallback(&read.0.lines) => {
            cancel.check()?;
            match fallback() {
                Err(ScanError::Cancelled) => Err(ScanError::Cancelled),
                Err(_) => Ok(read),
                Ok(other) if shown_letters(&other.0.lines) > shown_letters(&read.0.lines) => {
                    Ok(other)
                }
                Ok(_) => Ok(read),
            }
        }
        Ok(read) => Ok(read),
    }
}

/// Recognises the printed Ottoman text of one page image with the Kraken
/// recognizer. `models.recognizer` is the converted model and `models.keys`
/// its codec JSON. Lines come back in reading order, words in logical order
/// with boxes in page pixels; the words of low lines are `Unreadable`.
///
/// With `fallback` (strip-path models, see
/// [`super::ocr::recognize_ottoman_page`]) a page the Kraken path cannot read
/// or reads weakly ([`needs_fallback`]) is read by the strip path instead
/// when that read offers more letters outside low lines; its `recognizer_version`
/// then starts with the strip path's version.
#[uniffi::export]
pub fn recognize_ottoman_page_kraken(
    models: OtaOcrModels,
    fallback: Option<OtaOcrModels>,
    image_path: String,
    recognizer_id: String,
    cancel: Arc<CancelToken>,
) -> Result<RecognizedPage, ScanError> {
    recognize_ottoman_page_kraken_with_gaps(models, fallback, image_path, recognizer_id, &cancel)
        .map(|(page, _)| page)
}

/// `recognize_ottoman_page_kraken`, with each word's suspect-gap flag next
/// to the page: `gaps[l][w]` belongs to `page.lines[l].words[w]`.
pub fn recognize_ottoman_page_kraken_with_gaps(
    models: OtaOcrModels,
    fallback: Option<OtaOcrModels>,
    image_path: String,
    recognizer_id: String,
    cancel: &CancelToken,
) -> Result<GappedPage, ScanError> {
    let strip = fallback.map(|f| {
        let (path, id) = (image_path.clone(), recognizer_id.clone());
        move || {
            // The Kraken engine's buffers leave memory before the strip
            // engine loads, so a page never holds both engines' peaks.
            release_engine();
            super::ocr::recognize_ottoman_page_with_gaps(f, path, id, cancel)
        }
    });
    with_fallback(
        || read_page_kraken(models, image_path, recognizer_id, cancel),
        strip,
        cancel,
    )
}

/// The Kraken path's read of one page, without fallback.
fn read_page_kraken(
    models: OtaOcrModels,
    image_path: String,
    recognizer_id: String,
    cancel: &CancelToken,
) -> Result<GappedPage, ScanError> {
    cancel.check()?;
    let engine = kraken_engine(&models, cancel)?;
    let decoded = decode_processed(Path::new(&image_path))?;
    let (width, height) = (decoded.width(), decoded.height());
    let image = match decoded {
        DynamicImage::ImageLuma8(_) | DynamicImage::ImageRgb8(_) => decoded,
        other => DynamicImage::ImageRgb8(other.into_rgb8()),
    };
    cancel.check()?;
    let boxes = detect_page_boxes(&engine.detector, &image).map_err(|_| engine_failed())?;
    cancel.check()?;
    let gray = luma_rounded(&image);
    drop(image);
    let lean = page_lean(&boxes).filter(|a| (MIN_LEAN..=MAX_LEAN).contains(&a.abs()));
    let (gray, boxes, level) = match lean {
        Some(lean) => {
            let (level, turned) = Level::new(&gray, lean);
            let boxes: Vec<DetectedTextBox> = boxes.iter().map(|b| level.box_to_level(b)).collect();
            (turned, boxes, Some(level))
        }
        None => (gray, boxes, None),
    };
    cancel.check()?;
    let lines = line_boxes(&boxes, &gray);
    let (mut lines, gaps) = read_lines(
        &gray,
        &lines,
        &engine.codec,
        engine.workers.len(),
        cancel,
        |worker, input, shape| {
            let module = engine.workers[worker]
                .lock()
                .unwrap_or_else(PoisonError::into_inner);
            let mut out = module
                .run_named_dynamic(
                    &[NamedInput {
                        name: INPUT,
                        data: TensorData::F32(input),
                        shape,
                    }],
                    &[OUTPUT],
                )
                .map_err(|_| engine_failed())?;
            if out.is_empty() {
                return Err(engine_failed());
            }
            let out = out.swap_remove(0);
            Ok((out.data, out.shape))
        },
    )?;
    if let Some(level) = level {
        for line in &mut lines {
            line.quad = level.quad_to_page(&line.quad);
            for word in &mut line.words {
                word.quad = level.quad_to_page(&word.quad);
            }
        }
    }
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

/// Grayscale with the weights Kraken's training images were made with
/// (`(299 R + 587 G + 114 B) / 1000`, rounded); a gray page is taken as is.
fn luma_rounded(image: &DynamicImage) -> GrayImage {
    match image {
        DynamicImage::ImageLuma8(g) => g.clone(),
        other => {
            let rgb = other.to_rgb8();
            GrayImage::from_fn(rgb.width(), rgb.height(), |x, y| {
                let [r, g, b] = rgb.get_pixel(x, y).0;
                let v = (r as u32 * 299 + g as u32 * 587 + b as u32 * 114 + 500) / 1000;
                image::Luma([v as u8])
            })
        }
    }
}

fn engine_failed() -> ScanError {
    ScanError::Engine {
        reason: "OCR failed".to_string(),
    }
}

fn recognizer_version(models: &OtaOcrModels) -> String {
    let stem = Path::new(&models.recognizer)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("unknown");
    format!("{KRAKEN_OCR_VERSION}:{stem}")
}

fn cached_engine(models: &OtaOcrModels) -> Option<Arc<KrakenEngine>> {
    KRAKEN_ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .as_ref()
        .filter(|(cached, _)| cached == models)
        .map(|(_, engine)| engine.clone())
}

fn kraken_engine(
    models: &OtaOcrModels,
    cancel: &CancelToken,
) -> Result<Arc<KrakenEngine>, ScanError> {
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
    // The strip path's engine (a weak page's fallback) leaves memory before
    // this one loads, so the two engines' models are never resident together;
    // so do the book OCR engines.
    super::ocr::release_engine();
    crate::book_ocr::release_page_engines();
    let releases = RELEASES.load(Ordering::SeqCst);
    let cannot_load = || ScanError::Model {
        reason: "OCR model cannot be loaded".to_string(),
    };
    let codec = Codec::parse(&std::fs::read_to_string(&models.keys).map_err(ScanError::io)?)?;
    let performance = translator::cpu::read_cpu_topology()
        .map(|t| t.performance_cores())
        .unwrap_or_else(|_| std::thread::available_parallelism().unwrap_or(NonZeroUsize::MIN));
    let detector = PpocrEngine::load(
        Path::new(&models.detector),
        None,
        None,
        Vec::new(),
        performance,
        None,
    )
    .map_err(|_| cannot_load())?;
    let config = || {
        InferenceConfig::new(NonZeroUsize::MIN)
            .with_power(PowerMode::High)
            .with_precision(PrecisionMode::Low)
            .with_memory(MemoryMode::Low)
    };
    let mut workers = Vec::with_capacity(WORKERS);
    for _ in 0..WORKERS.min(performance.get()).max(1) {
        cancel.check()?;
        workers.push(Mutex::new(
            ModuleEngine::from_file(&models.recognizer, &[INPUT], &[OUTPUT], config())
                .map_err(|_| cannot_load())?,
        ));
    }
    let engine = Arc::new(KrakenEngine {
        detector,
        workers,
        codec,
    });
    let mut cache = KRAKEN_ENGINE.lock().unwrap_or_else(PoisonError::into_inner);
    if RELEASES.load(Ordering::SeqCst) == releases {
        *cache = Some((models.clone(), engine.clone()));
    }
    Ok(engine)
}

#[cfg(test)]
mod tests {
    use super::*;
    use translator::Rect;

    fn codec() -> Codec {
        // 1 space, 2 ا, 3 ب, 4 ت, 5 ك, 6 (, 7 ١
        Codec::parse(r#"{"1":" ","2":"ا","3":"ب","4":"ت","5":"ك","6":"(","7":"١"}"#).unwrap()
    }

    /// Logits (`classes × frames`) whose best class per frame is `path[t]`
    /// with margin `margin` over every other class.
    fn logits(classes: usize, path: &[usize], margin: f32) -> Vec<f32> {
        let frames = path.len();
        let mut l = vec![0.0f32; classes * frames];
        for (t, &c) in path.iter().enumerate() {
            l[c * frames + t] = margin;
        }
        l
    }

    #[test]
    fn codec_parses_indices_and_rejects_gaps() {
        let c = codec();
        assert_eq!(c.classes(), 8);
        assert_eq!(c.labels[5], vec!['ك']);
        assert!(c.labels[0].is_empty());
        assert!(Codec::parse(r#"{"1":"a","3":"b"}"#).is_err());
        assert!(Codec::parse(r#"{"0":"a"}"#).is_err());
        assert!(Codec::parse(r#"{"1":""}"#).is_err());
        assert!(Codec::parse("{}").is_err());
        assert!(Codec::parse("[1]").is_err());
    }

    #[test]
    fn line_input_scales_pads_and_inverts() {
        // 10 × 20 piece: left half black, right half white.
        let piece = GrayImage::from_fn(10, 20, |x, _| image::Luma([if x < 5 { 0 } else { 255 }]));
        let (input, width) = line_input(&piece);
        assert_eq!(width, 60 + 2 * PAD as usize);
        assert_eq!(input.len(), LINE_HEIGHT as usize * width);
        let at = |x: usize, y: usize| input[y * width + x];
        // Padding and paper are 0, ink is near 1.
        assert_eq!(at(0, 60), 0.0);
        assert_eq!(at(width - 1, 60), 0.0);
        assert!(at(PAD as usize + 5, 60) > 0.95);
        assert!(at(PAD as usize + 55, 60).abs() < 0.05);
    }

    #[test]
    fn line_input_handles_an_empty_piece() {
        let (input, width) = line_input(&GrayImage::new(0, 0));
        assert_eq!(width, 1 + 2 * PAD as usize);
        assert!(input.iter().all(|&v| v == 0.0));
    }

    #[test]
    fn ctc_merges_repeats_and_keeps_blank_separated_doubles() {
        let c = codec();
        // ب ب blank ب ا ا blank blank ك
        let path = [3, 3, 0, 3, 2, 2, 0, 0, 5];
        let l = logits(c.classes(), &path, 10.0);
        let out = ctc_decode(&l, &c, path.len(), 72, 40);
        let text: String = out.iter().map(|c| c.ch).collect();
        assert_eq!(text, "ببا".to_string() + "ك");
        assert!(out.iter().all(|c| c.score > 0.99));
        // Positions rise left to right and stay in [0, 1].
        assert!(out.windows(2).all(|w| w[0].at < w[1].at));
        assert!(out.iter().all(|c| (0.0..=1.0).contains(&c.at)));
    }

    #[test]
    fn ctc_score_is_best_probability_of_the_run() {
        let c = codec();
        let classes = c.classes();
        let mut l = logits(classes, &[4, 4], 1.0);
        // Second frame more certain.
        l[4 * 2 + 1] = 8.0;
        let out = ctc_decode(&l, &c, 2, 16, 8);
        assert_eq!(out.len(), 1);
        let expected = 1.0 / (1.0 + (classes - 1) as f32 * (-8.0f32).exp());
        assert!((out[0].score - expected).abs() < 1e-5);
        let low = 1.0 / (1.0 + (classes - 1) as f32 * (-1.0f32).exp());
        assert!(out[0].score > low);
    }

    #[test]
    fn ctc_mirrors_brackets_and_maps_frame_positions() {
        let c = codec();
        // input 32 px wide: PAD 16 left, scaled piece 0 px? use 64 wide, 32 scaled.
        let path = [0, 6, 0, 0, 0, 0, 0, 0];
        let l = logits(c.classes(), &path, 10.0);
        let out = ctc_decode(&l, &c, path.len(), 64, 32);
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].ch, ')');
        // Frame 1 centre: 1.5 × 8 = 12 px, inside the left pad → clamped to 0.
        assert_eq!(out[0].at, 0.0);
        let path = [0, 0, 0, 0, 7, 0, 0, 0];
        let out = ctc_decode(&logits(c.classes(), &path, 10.0), &c, 8, 64, 32);
        // Frame 4 centre 36 px → 20 px into the piece of 32.
        assert!((out[0].at - 20.0 / 32.0).abs() < 1e-6);
    }

    #[test]
    fn ctc_ignores_short_output() {
        let c = codec();
        assert!(ctc_decode(&[0.0; 3], &c, 2, 16, 8).is_empty());
        assert!(ctc_decode(&[], &c, 0, 16, 8).is_empty());
    }

    fn line_box(left: u32, top: u32, right: u32, bottom: u32) -> DetectedTextBox {
        let rect = Rect {
            left,
            top,
            right,
            bottom,
        };
        let o = OrientedRect::axis_aligned(rect);
        DetectedTextBox {
            rect,
            oriented_box: o,
            tight_box: o,
            contour: Vec::new(),
            score: 0.9,
        }
    }

    /// A page with a dark bar per line box so pieces have ink.
    fn page(lines: &[DetectedTextBox]) -> GrayImage {
        GrayImage::from_fn(400, 200, |x, y| {
            let ink = lines.iter().any(|b| {
                x >= b.rect.left + 4
                    && x + 4 < b.rect.right
                    && y >= b.rect.top + 4
                    && y + 4 < b.rect.bottom
            });
            image::Luma([if ink { 0 } else { 255 }])
        })
    }

    /// Logits and their shape, as a network gives them.
    type NetworkOutput = Result<(Vec<f32>, Vec<usize>), ScanError>;

    /// Fake network: one frame per 8 input columns; the visual word "باتك"
    /// (logical "كتاب") spread over the line, every letter at `margin`.
    fn fake(c: &Codec, margin: f32) -> impl Fn(&[f32], &[usize]) -> NetworkOutput + Sync {
        let classes = c.classes();
        move |_input, shape| {
            let frames = shape[3] / 8;
            let mut path = vec![0usize; frames];
            for (k, class) in [3usize, 2, 4, 5].into_iter().enumerate() {
                path[(k + 1) * frames / 6] = class;
            }
            Ok((logits(classes, &path, margin), vec![1, classes, 1, frames]))
        }
    }

    #[test]
    fn read_lines_gives_logical_words_with_page_boxes() {
        let c = codec();
        let boxes = vec![line_box(20, 20, 380, 60), line_box(20, 100, 380, 140)];
        let gray = page(&boxes);
        let f = fake(&c, 10.0);
        let (lines, gaps) = read_lines(&gray, &boxes, &c, 2, &CancelToken::default(), |_, i, s| {
            f(i, s)
        })
        .unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(gaps.len(), 2);
        for (line, b) in lines.iter().zip(&boxes) {
            assert_eq!(line.words.len(), 1);
            assert_eq!(line.words[0].text, "كتاب");
            assert_eq!(line.direction, TextDirection::Rtl);
            assert!(line.line_confidence > 0.99);
            let q = &line.words[0].quad;
            for p in [q.top_left, q.top_right, q.bottom_right, q.bottom_left] {
                assert!(p.x >= b.rect.left as f32 - 1.0 && p.x <= b.rect.right as f32 + 1.0);
                assert!(p.y >= b.rect.top as f32 - 1.0 && p.y <= b.rect.bottom as f32 + 1.0);
            }
        }
        // Reading order kept.
        assert!(lines[0].quad.top_left.y < lines[1].quad.top_left.y);
    }

    #[test]
    fn read_lines_marks_every_word_of_a_low_confidence_line_unreadable() {
        let c = codec();
        let boxes = vec![line_box(20, 20, 380, 60), line_box(20, 100, 380, 140)];
        let gray = page(&boxes);
        // Margin 0.5: best probability about 0.2 per letter.
        let f = fake(&c, 0.5);
        let (lines, gaps) = read_lines(&gray, &boxes, &c, 2, &CancelToken::default(), |_, i, s| {
            f(i, s)
        })
        .unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(gaps, vec![vec![false], vec![false]]);
        for (line, b) in lines.iter().zip(&boxes) {
            // The line stays in the text, marked, instead of leaving a silent gap.
            assert_eq!(line.words.len(), 1);
            assert_eq!(line.words[0].text, "كتاب");
            assert_eq!(line.words[0].level, WordLevel::Unreadable);
            assert!(line.line_confidence > 0.0 && line.line_confidence < LOW_LINE_SCORE);
            let q = &line.quad;
            assert!(q.top_left.y >= b.rect.top as f32 && q.bottom_right.y <= b.rect.bottom as f32);
            assert_eq!(q.bottom_right.x, b.rect.right as f32);
        }
    }

    #[test]
    fn read_lines_keeps_an_empty_line_for_a_box_outside_the_page() {
        let c = codec();
        let boxes = vec![line_box(20, 20, 380, 60), line_box(500, 20, 600, 60)];
        let gray = page(&boxes[..1]);
        let f = fake(&c, 10.0);
        let (lines, _) = read_lines(&gray, &boxes, &c, 1, &CancelToken::default(), |_, i, s| {
            f(i, s)
        })
        .unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].words.len(), 1);
        assert!(lines[1].words.is_empty());
        assert_eq!(lines[1].line_confidence, 0.0);
    }

    /// A network that reads nothing: every frame is blank.
    fn blank(c: &Codec) -> impl Fn(&[f32], &[usize]) -> NetworkOutput + Sync {
        let classes = c.classes();
        move |_input, shape| {
            let frames = shape[3] / 8;
            Ok((
                logits(classes, &vec![0; frames], 10.0),
                vec![1, classes, 1, frames],
            ))
        }
    }

    #[test]
    fn a_text_line_read_without_letters_stays_one_unreadable_mark() {
        let c = codec();
        // Three text lines 40 px high and 360 px wide (9 line heights).
        let boxes = vec![
            line_box(20, 20, 380, 60),
            line_box(20, 80, 380, 120),
            line_box(20, 140, 380, 180),
        ];
        let gray = page(&boxes);
        let f = blank(&c);
        let (lines, gaps) = read_lines(&gray, &boxes, &c, 2, &CancelToken::default(), |_, i, s| {
            f(i, s)
        })
        .unwrap();
        assert_eq!(lines.len(), 3);
        assert_eq!(gaps, vec![vec![false]; 3]);
        for (line, b) in lines.iter().zip(&boxes) {
            // A faded, stained or blurred line keeps its place in the text,
            // marked, instead of vanishing.
            assert_eq!(line.words.len(), 1);
            let word = &line.words[0];
            assert!(word.text.is_empty());
            assert_eq!(word.level, WordLevel::Unreadable);
            assert_eq!(word.quad.top_left.y, b.rect.top as f32);
            assert_eq!(word.quad.bottom_right.y, b.rect.bottom as f32);
            assert_eq!(word.quad.top_left.x, b.rect.left as f32);
            assert_eq!(word.quad.bottom_right.x, b.rect.right as f32);
            assert!(is_low_line(line));
            assert!(is_unreadable_line(line));
        }
        assert!(needs_fallback(&lines));
        assert_eq!(shown_letters(&lines), 0);
    }

    #[test]
    fn a_small_box_read_without_letters_keeps_no_words() {
        let c = codec();
        let boxes = vec![
            line_box(20, 20, 380, 60),
            line_box(20, 70, 380, 110),
            line_box(20, 120, 380, 160),
            // Half a line high (a rule, a stain): above the 30% cut, below
            // the height of a text line.
            line_box(20, 165, 380, 185),
            // Full height but only two line heights wide (a speck, a mark).
            line_box(300, 20, 380, 60),
        ];
        let gray = page(&boxes);
        let f = blank(&c);
        let (lines, _) = read_lines(&gray, &boxes, &c, 1, &CancelToken::default(), |_, i, s| {
            f(i, s)
        })
        .unwrap();
        assert_eq!(lines.len(), 5);
        assert!(lines[..3].iter().all(is_unreadable_line));
        assert!(lines[3].words.is_empty());
        assert!(lines[4].words.is_empty());
        assert!(!is_unreadable_line(&lines[3]));
    }

    #[test]
    fn a_line_with_letters_is_not_an_unreadable_line() {
        assert!(!is_unreadable_line(&read_line_with(1, 0.2)));
        assert!(!is_unreadable_line(&read_line_with(0, 0.2)));
    }

    fn read_line_with(words: usize, confidence: f32) -> RecognizedLine {
        read_line_levels(words, confidence, 0)
    }

    /// A line of `words` words, the first `flagged` of them `Check`.
    fn read_line_levels(words: usize, confidence: f32, flagged: usize) -> RecognizedLine {
        use translator::doc_align::{DocumentPoint, DocumentQuad};
        let p = DocumentPoint { x: 0.0, y: 0.0 };
        let quad = DocumentQuad {
            top_left: p,
            top_right: p,
            bottom_right: p,
            bottom_left: p,
        };
        RecognizedLine {
            words: (0..words)
                .map(|i| RecognizedWord {
                    text: "ب".to_string(),
                    quad: quad.clone(),
                    confidence,
                    level: if i < flagged {
                        WordLevel::Check
                    } else {
                        WordLevel::Ok
                    },
                })
                .collect(),
            direction: TextDirection::Rtl,
            script: "Arab".to_string(),
            line_confidence: confidence,
            quad,
        }
    }

    #[test]
    fn a_page_is_weak_when_more_than_the_share_of_lines_is_low() {
        assert!(!needs_fallback(&[]));
        let good = || read_line_with(3, 0.9);
        let low = || read_line_with(0, 0.3);
        assert!(!needs_fallback(&[good(), good(), good(), low()]));
        assert!(needs_fallback(&[good(), good(), low(), low()]));
        assert!(needs_fallback(&[low()]));
        // A line with words below the score counts as low too.
        assert!(needs_fallback(&[good(), read_line_with(2, 0.4)]));
        // An empty line counts as low whatever its score.
        assert!(needs_fallback(&[good(), read_line_with(0, 0.9)]));
        // Words: 2 of 10 flagged is within the share, 3 of 10 is not.
        assert!(!needs_fallback(&[read_line_levels(10, 0.9, 2)]));
        assert!(needs_fallback(&[read_line_levels(10, 0.9, 3)]));
        // The words of a low line count with the low lines, not with the
        // flagged words: one low line of 10 unreadable words among four.
        let low_with_words = read_line_levels(10, 0.3, 10);
        assert!(!needs_fallback(&[good(), good(), good(), low_with_words]));
    }

    /// A line of `words` one-letter words at `confidence`, every word at
    /// `level`.
    fn line_at(words: usize, confidence: f32, level: WordLevel) -> RecognizedLine {
        let mut line = read_line_with(words, confidence);
        for w in &mut line.words {
            w.level = level;
        }
        line
    }

    #[test]
    fn shown_letters_count_letters_of_lines_that_are_not_low() {
        let mut line = line_at(3, 0.9, WordLevel::Ok);
        line.words[0].text = "كتاب ١٢".to_string();
        line.words[1].level = WordLevel::Check;
        line.words[2].level = WordLevel::Unreadable;
        // "كتاب" 4 letters (digits and the space are not), then one letter
        // each, whatever the word's level; a low line counts none.
        let low = line_at(5, 0.3, WordLevel::Unreadable);
        assert_eq!(shown_letters(&[line, low]), 6);
        assert_eq!(shown_letters(&[]), 0);
    }

    #[test]
    fn line_input_reads_a_shadowed_paper_as_paper() {
        // 400 × 40 piece: paper darkens from 250 to 120 left to right, with
        // ink (a third of the paper level) in the middle rows every 20 px.
        let piece = GrayImage::from_fn(400, 40, |x, y| {
            let paper = 250.0 - 130.0 * x as f32 / 399.0;
            let ink = (15..25).contains(&y) && x % 20 < 6;
            image::Luma([if ink { paper / 3.0 } else { paper } as u8])
        });
        let (input, width) = line_input(&piece);
        let at = |x: usize, y: usize| input[y * width + x];
        let scaled = width - 2 * PAD as usize;
        for x in [PAD as usize + 10, PAD as usize + scaled - 10] {
            // Paper rows near 0, at both the bright and the dark end.
            assert!(at(x, 5) < 0.15, "paper at {x}: {}", at(x, 5));
        }
        // Ink at the dark end still reads as ink.
        let dark_ink = (PAD as usize + scaled - 120..PAD as usize + scaled)
            .map(|x| at(x, 60))
            .fold(0.0f32, f32::max);
        assert!(dark_ink > 0.5, "ink {dark_ink}");
    }

    fn gapped(lines: Vec<RecognizedLine>, version: &str) -> GappedPage {
        let gaps = lines.iter().map(|l| vec![false; l.words.len()]).collect();
        (
            RecognizedPage {
                recognizer_id: "ottoman-print".to_string(),
                recognizer_version: version.to_string(),
                width: 1,
                height: 1,
                lines,
            },
            gaps,
        )
    }

    type Read = Result<GappedPage, ScanError>;

    fn version(read: Read) -> String {
        read.map(|(p, _)| p.recognizer_version)
            .unwrap_or_else(|e| format!("error: {e}"))
    }

    #[test]
    fn a_good_kraken_page_is_kept_and_a_weak_one_is_read_again() {
        let cancel = CancelToken::default();
        let good = || Ok(gapped(vec![read_line_with(2, 0.9)], "kraken"));
        let weak = || Ok(gapped(vec![read_line_with(0, 0.2)], "kraken"));
        let strip = || Ok(gapped(vec![read_line_with(2, 0.6)], "strip"));
        let no_fallback: Option<fn() -> Read> = None;
        assert_eq!(version(with_fallback(good, Some(strip), &cancel)), "kraken");
        // A weak page keeps the Kraken read when the strip read offers no
        // more letters outside low lines: 6 Kraken letters (4 of them
        // flagged) against 2 strip letters, then 10 letters on a low line.
        let weak_but_fuller = || Ok(gapped(vec![read_line_levels(6, 0.9, 4)], "kraken"));
        assert_eq!(
            version(with_fallback(weak_but_fuller, Some(strip), &cancel)),
            "kraken"
        );
        let strip_unreadable = || {
            Ok(gapped(
                vec![line_at(10, 0.2, WordLevel::Unreadable)],
                "strip",
            ))
        };
        assert_eq!(
            version(with_fallback(
                weak_but_fuller,
                Some(strip_unreadable),
                &cancel
            )),
            "kraken"
        );
        let strip_fuller = || Ok(gapped(vec![read_line_with(7, 0.6)], "strip"));
        assert_eq!(
            version(with_fallback(weak_but_fuller, Some(strip_fuller), &cancel)),
            "strip"
        );
        assert_eq!(version(with_fallback(weak, Some(strip), &cancel)), "strip");
        assert_eq!(version(with_fallback(weak, no_fallback, &cancel)), "kraken");
        // A weak page stays when the fallback cannot read it.
        let broken = || -> Read {
            Err(ScanError::Model {
                reason: "OCR model missing".to_string(),
            })
        };
        assert_eq!(
            version(with_fallback(weak, Some(broken), &cancel)),
            "kraken"
        );
    }

    #[test]
    fn a_kraken_model_or_engine_failure_is_read_by_the_fallback() {
        let cancel = CancelToken::default();
        let strip = || Ok(gapped(vec![read_line_with(2, 0.6)], "strip"));
        let model = || -> Read {
            Err(ScanError::Model {
                reason: "OCR model cannot be loaded".to_string(),
            })
        };
        let engine = || -> Read { Err(engine_failed()) };
        let io = || -> Read {
            Err(ScanError::Io {
                reason: "not found".to_string(),
            })
        };
        let no_fallback: Option<fn() -> Read> = None;
        assert_eq!(version(with_fallback(model, Some(strip), &cancel)), "strip");
        assert_eq!(
            version(with_fallback(engine, Some(strip), &cancel)),
            "strip"
        );
        assert!(version(with_fallback(io, Some(strip), &cancel)).starts_with("error: io"));
        assert!(version(with_fallback(model, no_fallback, &cancel)).starts_with("error: model"));
    }

    #[test]
    fn cancellation_is_never_answered_by_the_fallback() {
        let cancel = CancelToken::default();
        let weak = || Ok(gapped(vec![read_line_with(0, 0.2)], "kraken"));
        let cancelled = || -> Read { Err(ScanError::Cancelled) };
        let strip = || Ok(gapped(vec![read_line_with(2, 0.6)], "strip"));
        assert!(matches!(
            with_fallback(cancelled, Some(strip), &cancel),
            Err(ScanError::Cancelled)
        ));
        assert!(matches!(
            with_fallback(weak, Some(cancelled), &cancel),
            Err(ScanError::Cancelled)
        ));
        let model = || -> Read {
            Err(ScanError::Model {
                reason: "OCR model cannot be loaded".to_string(),
            })
        };
        cancel.cancel();
        assert!(matches!(
            with_fallback(model, Some(strip), &cancel),
            Err(ScanError::Cancelled)
        ));
    }

    #[test]
    fn read_lines_stops_when_cancelled() {
        let c = codec();
        let boxes = vec![line_box(20, 20, 380, 60), line_box(20, 100, 380, 140)];
        let gray = page(&boxes);
        let cancel = CancelToken::default();
        cancel.cancel();
        let f = fake(&c, 10.0);
        let err = read_lines(&gray, &boxes, &c, 2, &cancel, |_, i, s| f(i, s)).unwrap_err();
        assert!(matches!(err, ScanError::Cancelled));
    }

    #[test]
    fn read_lines_reports_a_wrong_class_count() {
        let c = codec();
        let boxes = vec![line_box(20, 20, 380, 60)];
        let gray = page(&boxes);
        let err = read_lines(&gray, &boxes, &c, 1, &CancelToken::default(), |_, _, s| {
            Ok((vec![0.0; 3 * (s[3] / 8)], vec![1, 3, 1, s[3] / 8]))
        })
        .unwrap_err();
        assert!(matches!(err, ScanError::Engine { .. }));
    }

    #[test]
    fn read_lines_cuts_wide_lines_into_bounded_pieces() {
        let c = codec();
        // 10 px tall, 390 px wide: 4 680 input px scaled, above MAX_INPUT_WIDTH.
        let boxes = vec![line_box(5, 20, 395, 30)];
        let gray = GrayImage::from_fn(400, 200, |x, y| {
            let ink = (20..30).contains(&y) && x % 40 < 30;
            image::Luma([if ink { 0 } else { 255 }])
        });
        let widest = AtomicUsize::new(0);
        let f = fake(&c, 10.0);
        let (lines, _) = read_lines(&gray, &boxes, &c, 1, &CancelToken::default(), |_, i, s| {
            widest.fetch_max(s[3], Ordering::SeqCst);
            f(i, s)
        })
        .unwrap();
        assert_eq!(lines.len(), 1);
        assert!(widest.load(Ordering::SeqCst) <= (MAX_INPUT_WIDTH + 2 * PAD + 12) as usize);
    }

    #[test]
    fn word_level_uses_kraken_threshold() {
        assert_eq!(word_level(0.99, false), WordLevel::Ok);
        assert_eq!(word_level(0.55, false), WordLevel::Ok);
        assert_eq!(word_level(0.99, true), WordLevel::Check);
        assert_eq!(word_level(0.40, false), WordLevel::Check);
        assert_eq!(word_level(0.1, false), WordLevel::Unreadable);
    }
}
