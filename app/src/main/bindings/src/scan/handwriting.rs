//! Handwriting recognition of a processed page with word boxes and a
//! per-word confidence level.
//!
//! Pipeline: optional ruled-line removal on a recognition copy of the page,
//! text detection, line repair (fragments on one baseline merge, boxes
//! holding several lines split; a page where the detector finds nothing is
//! cut into lines by horizontal ink projection), one dewarped strip per line,
//! strips cut at whitespace into pieces padded to fixed widths, and the Latin
//! v5 recognizer's per-character firings on every piece. No line is dropped
//! for low confidence: every line stays, a line without letters keeps an
//! empty word list, and each word carries its own level so the user can check
//! doubtful words.
//!
//! Everything runs on the device; the page file is only read. Errors carry
//! kinds only, never text or file names.

use std::num::NonZeroUsize;
use std::path::Path;
use std::sync::Arc;

use image::{DynamicImage, GrayImage, Luma, Rgb, RgbImage};
use translator::doc_align::{DocumentPoint, DocumentQuad};
use translator::ocr::DetectedTextBox;
use translator::{OrientedRect, PpocrScript, Rect};
use translator_ocr::ppocr::{DewarpedStrip, PpocrProfile, StripChar};

use super::pdf_writer::decode_processed;
use super::recognize::load_error;
use super::recognized::{RecognizedLine, RecognizedPage, RecognizedWord, TextDirection, WordLevel};
use super::split::{StripChunk, split_strip_on_whitespace};
use super::wordlist::{WordList, fold_circumflex, list_key};
use super::{CancelToken, ScanError};
use crate::book_ocr::{LatinV5Models, latin_v5_engine, warm_recognizers};

/// Identifier stored with every page this recognizer reads.
pub const HANDWRITING_RECOGNIZER_ID: &str = "handwriting-tr";
/// Version stored with every page this recognizer reads; it changes whenever
/// the pipeline would read the same page differently.
const HANDWRITING_RECOGNIZER_VERSION: &str = "ppocr-latin-v5-htr-1";

/// Widths a strip piece is padded to before recognition, in pixels at the
/// recognizer's 48 px strip height. A few fixed input widths keep the
/// recognizer from re-allocating for every piece.
const WIDTH_BUCKETS: [u32; 5] = [256, 384, 512, 768, 960];
/// Widest piece read in one pass; wider strips are cut at whitespace.
const MAX_PIECE_WIDTH: u32 = 960;

/// Two boxes are one line when, in their own line frame, their overlap
/// across the line exceeds this share of the median box height and the gap
/// between them along the line is below `MERGE_GAP` median heights.
const MERGE_OVERLAP: f32 = 0.5;
const MERGE_GAP: f32 = 1.5;
/// A box taller than this many median heights may hold several lines.
const SPLIT_HEIGHT: f32 = 1.8;
/// A word that ends a row in reading order continues to the next word on
/// its right when they overlap across the line by more than this share of
/// the smaller height (below the `MERGE_OVERLAP` row test, above the few
/// pixels by which touching rows meet).
const CONTINUE_OVERLAP: f32 = 0.35;
/// A row inside a tall box separates two lines when its ink is at most this
/// share of the box's fullest row (ascenders and descenders may cross it).
const SPLIT_ROW_INK: f32 = 0.10;
/// Smallest difference between the mean luma of ink and paper for a page
/// to have ink at all.
const MIN_CLASS_CONTRAST: f64 = 40.0;
/// Confidence change for a word found in, or missing from, a word list.
const LEXICON_STEP: f32 = 0.10;

/// Settings of the handwriting path.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct HandwritingOptions {
    /// Remove long ruled or squared paper lines before recognition. Only the
    /// recognition copy changes; the processed page and the PDF image stay
    /// as they are.
    pub remove_rules: bool,
    /// Lowest word confidence read as `Ok`.
    pub ok_threshold: f32,
    /// Word confidence below which a word is `Unreadable`.
    pub unreadable_threshold: f32,
    /// A gap between two neighbouring letters of a word longer than this
    /// many median letter gaps of the line marks a possibly dropped letter.
    pub gap_factor: f32,
}

/// Thresholds of the handwriting path: `Ok` from 0.80, `Unreadable` below
/// 0.43, a letter gap above 2.5 median gaps is suspect. `Unreadable` is the
/// largest cut that leaves at most 20 % correct words below it on the
/// 500-page synthetic set (`htr_eval --tune`, Latin v5); no `Ok` cut up to
/// 0.95 reaches 95 % correct unmarked words there, so `Ok` keeps 0.80.
#[uniffi::export]
pub fn default_handwriting_options() -> HandwritingOptions {
    HandwritingOptions {
        remove_rules: false,
        ok_threshold: 0.80,
        unreadable_threshold: 0.43,
        gap_factor: 2.5,
    }
}

/// Level of a word from its raw confidence (its lowest letter score).
///
/// A word list hit raises the confidence by 0.10 (at most to 1), a miss
/// lowers it by 0.10, `None` (no list) leaves it. Then: `Unreadable` below
/// `unreadable_threshold`; `Ok` from `ok_threshold` up unless a letter gap is
/// suspect, which caps the word at `Check`; `Check` between. The scanner,
/// the review screen and the evaluation tool all use this one rule.
#[uniffi::export]
pub fn word_level(
    confidence: f32,
    gap_suspect: bool,
    lexicon_hit: Option<bool>,
    options: HandwritingOptions,
) -> WordLevel {
    let c = match lexicon_hit {
        Some(true) => (confidence + LEXICON_STEP).min(1.0),
        Some(false) => confidence - LEXICON_STEP,
        None => confidence,
    };
    if c < options.unreadable_threshold {
        WordLevel::Unreadable
    } else if c >= options.ok_threshold && !gap_suspect {
        WordLevel::Ok
    } else {
        WordLevel::Check
    }
}

/// Recognises the handwriting on a processed page.
///
/// Lines come back top to bottom, words left to right with boxes in
/// processed-page pixels. Word list evidence (see [`lexicon_evidence`]): a
/// word in `user_words`, the user's own words, or in `lexicon`, the Turkish
/// word list pack, is a hit (Turkish case folding, edge punctuation ignored);
/// a word with letters missing from `lexicon` is a miss. Without `lexicon`
/// there is no miss, since the user's words are not a dictionary. `cancel` is checked between stages, between lines and
/// between the pieces of a line. Engine load and the full-page text
/// detection cannot be interrupted, so a cancel during them takes effect
/// when they finish; the caller should show the cancel as pending at once.
#[uniffi::export]
pub fn recognize_handwriting_page(
    models: LatinV5Models,
    processed_path: String,
    options: HandwritingOptions,
    lexicon: Option<Arc<WordList>>,
    user_words: Vec<String>,
    cancel: Arc<CancelToken>,
) -> Result<RecognizedPage, ScanError> {
    cancel.check()?;
    let threads = translator::cpu::read_cpu_topology()
        .map(|t| t.performance_cores())
        .unwrap_or_else(|_| std::thread::available_parallelism().unwrap_or(NonZeroUsize::MIN));
    let engine = latin_v5_engine(models, threads).map_err(load_error)?;
    warm_recognizers(&engine, &[PpocrScript::Latin]).map_err(load_error)?;
    cancel.check()?;
    let decoded = decode_processed(Path::new(&processed_path))?;
    let (width, height) = (decoded.width(), decoded.height());
    let image = recognition_copy(decoded, options.remove_rules);
    cancel.check()?;
    let boxes = engine
        .detect_only_image(&image, PpocrProfile::Still)
        .map_err(|_| engine_failed())?;
    cancel.check()?;
    let lines = {
        let binary = ink_mask(&image.to_luma8());
        page_lines(&boxes, &binary)
    };
    let detected: Vec<DetectedTextBox> = lines.into_iter().map(|l| l.text_box).collect();
    let strips = engine.dewarp_strips(&image, &detected, None);
    drop(image);
    let known = user_word_set(&user_words);
    let evidence = |word: &str| lexicon_evidence(word, &known, lexicon.as_deref());
    let lines = recognize_strips(&detected, strips, &options, &evidence, &cancel, |strip| {
        engine
            .recognize_strip_firings(strip, PpocrScript::Latin)
            .map_err(|_| engine_failed())
    })?;
    Ok(RecognizedPage {
        recognizer_id: HANDWRITING_RECOGNIZER_ID.to_string(),
        recognizer_version: HANDWRITING_RECOGNIZER_VERSION.to_string(),
        width,
        height,
        lines,
    })
}

/// A failure of the loaded engine while it reads the page (memory,
/// inference); the models loaded, so the pack is not the cause.
fn engine_failed() -> ScanError {
    ScanError::Engine {
        reason: "OCR failed".to_string(),
    }
}

/// The page as the recognizer reads it: gray or RGB, with ruled lines
/// painted over in the paper tone when `remove_rules` is set. It is a copy;
/// the file the page came from is never written.
fn recognition_copy(decoded: DynamicImage, remove_rules: bool) -> DynamicImage {
    let mut image = match decoded {
        DynamicImage::ImageLuma8(_) | DynamicImage::ImageRgb8(_) => decoded,
        other => DynamicImage::ImageRgb8(other.into_rgb8()),
    };
    if !remove_rules {
        return image;
    }
    let gray = image.to_luma8();
    let rules = rule_pixels(&ink_mask(&gray));
    let paper = median_luma(&gray);
    drop(gray);
    match &mut image {
        DynamicImage::ImageLuma8(g) => {
            for (p, &rule) in g.pixels_mut().zip(&rules) {
                if rule {
                    *p = Luma([paper]);
                }
            }
        }
        DynamicImage::ImageRgb8(rgb) => {
            for (p, &rule) in rgb.pixels_mut().zip(&rules) {
                if rule {
                    *p = Rgb([paper; 3]);
                }
            }
        }
        _ => unreachable!("recognition copy is gray or RGB"),
    }
    image
}

/// Ink pixels of a binary page (0 ink, 255 paper) that belong to long thin
/// horizontal or vertical lines: the opening of the ink with a horizontal
/// and a vertical line element. For a line element the opening keeps
/// exactly the ink runs at least as long as the element, so runs are
/// measured directly. Row-major, one flag per pixel.
///
/// A horizontal line is followed from row to row: ink segments of one row
/// at least `min_h_run / 32` (and 16) pixels long are chained to the
/// segments of the next row that touch them, also diagonally, so a tilted
/// rule, whose rows are steps of 1/tan(tilt) pixels, forms one chain up to
/// a tilt of about 2° on a 2480 px wide page. A chain spanning at least a
/// third of the page width is a rule and all its segments are marked, with
/// the shorter last step where it runs off the page side. Letter strokes
/// that touch the rule are short segments, outside any chain, and stay; a
/// letter's horizontal stroke at least `min_own_run` long resting on the
/// rule (the bottom of a heavy `o`) joins the chain, but only the rule's
/// own band of rows is erased in its columns (see [`rule_band`]). A
/// strike-through or underline shorter than a third of the page width is
/// not a rule and stays; a longer one is removed like a rule. Vertical
/// lines (margins, squared paper) are single ink runs of at least an
/// eighth of the page height.
fn rule_pixels(binary: &GrayImage) -> Vec<bool> {
    let (w, h) = binary.dimensions();
    let (wu, hu) = (w as usize, h as usize);
    let ink: Vec<bool> = binary.pixels().map(|p| p[0] == 0).collect();
    let mut rule = vec![false; wu * hu];
    let min_h_run = (w / 3).max(40) as usize;
    let min_own_run = (min_h_run / 32).max(16);
    let min_v_run = (h / 8).max(40) as usize;
    // Long segments as (row, start, end), row-major; `row_start[y]` is the
    // first segment of row `y`.
    let mut segs: Vec<(usize, usize, usize)> = Vec::new();
    let mut row_start = Vec::with_capacity(hu + 1);
    for y in 0..hu {
        row_start.push(segs.len());
        let mut x = 0;
        while x < wu {
            if !ink[y * wu + x] {
                x += 1;
                continue;
            }
            let start = x;
            while x < wu && ink[y * wu + x] {
                x += 1;
            }
            if x - start >= min_own_run {
                segs.push((y, start, x));
            }
        }
    }
    row_start.push(segs.len());
    let mut chains = UnionFind::new(segs.len());
    for y in 1..hu {
        let (mut i, mut j) = (row_start[y - 1], row_start[y]);
        while i < row_start[y] && j < row_start[y + 1] {
            let ((_, a0, a1), (_, b0, b1)) = (segs[i], segs[j]);
            if a0 <= b1 && b0 <= a1 {
                chains.union(i, j);
            }
            if a1 < b1 {
                i += 1;
            } else {
                j += 1;
            }
        }
    }
    let mut extent = vec![(usize::MAX, 0usize); segs.len()];
    for (k, &(_, x0, x1)) in segs.iter().enumerate() {
        let e = &mut extent[chains.root(k)];
        *e = (e.0.min(x0), e.1.max(x1));
    }
    // Per rule chain and column: chain pixel count, top row, bottom row.
    let mut chain_of = vec![usize::MAX; segs.len()];
    let mut covers: Vec<(usize, Vec<ColumnCover>)> = Vec::new();
    for (k, &(y, x0, x1)) in segs.iter().enumerate() {
        let r = chains.root(k);
        let (lo, hi) = extent[r];
        if hi - lo < min_h_run {
            continue;
        }
        if chain_of[r] == usize::MAX {
            chain_of[r] = covers.len();
            covers.push((lo, vec![(0, u32::MAX, 0); hi - lo]));
        }
        let (lo, cover) = &mut covers[chain_of[r]];
        for c in &mut cover[x0 - *lo..x1 - *lo] {
            *c = (c.0 + 1, c.1.min(y as u32), c.2.max(y as u32));
        }
    }
    let ink_at = |x: usize, y: u32| (y as usize) < hu && ink[y as usize * wu + x];
    let bands: Vec<Vec<Option<(u32, u32)>>> = covers
        .iter()
        .map(|(lo, c)| {
            rule_band(c, |i, top, bot| {
                (top > 0 && ink_at(lo + i, top - 1)) || ink_at(lo + i, bot + 1)
            })
        })
        .collect();
    for (k, &(y, x0, x1)) in segs.iter().enumerate() {
        let chain = chain_of[chains.root(k)];
        if chain == usize::MAX {
            continue;
        }
        let lo = covers[chain].0;
        for x in x0..x1 {
            if bands[chain][x - lo].is_some_and(|(top, bot)| (top..=bot).contains(&(y as u32))) {
                rule[y * wu + x] = true;
            }
        }
    }
    // The last step of a tilted rule at the page side can be shorter than
    // `min_own_run`: an ink run touching the side whose inner end touches a
    // rule pixel on the next or previous row is part of that rule. A letter
    // stroke at the very page side resting on a rule loses its bottom row.
    for y in 0..hu {
        let row = &ink[y * wu..(y + 1) * wu];
        let left_end = row.iter().position(|&i| !i).unwrap_or(wu);
        let right_start = row.iter().rposition(|&i| !i).map_or(0, |x| x + 1);
        let continues = |x: usize| {
            [y.wrapping_sub(1), y + 1]
                .into_iter()
                .filter(|&ny| ny < hu)
                .any(|ny| rule[ny * wu + x])
        };
        let left = left_end > 0 && left_end < min_own_run && continues(left_end);
        let right = right_start > 0
            && right_start < wu
            && wu - right_start < min_own_run
            && continues(right_start - 1);
        if left {
            rule[y * wu..y * wu + left_end].fill(true);
        }
        if right {
            rule[y * wu + right_start..(y + 1) * wu].fill(true);
        }
    }
    for x in 0..wu {
        let mut y = 0;
        while y < hu {
            if !ink[y * wu + x] {
                y += 1;
                continue;
            }
            let start = y;
            while y < hu && ink[y * wu + x] {
                y += 1;
            }
            if y - start >= min_v_run {
                for i in start..y {
                    rule[i * wu + x] = true;
                }
            }
        }
    }
    rule
}

/// One column of a rule chain: pixel count, top row, bottom row.
type ColumnCover = (u32, u32, u32);

/// Rows of a rule chain to erase in each column, from the chain's cover
/// per column (pixel count, top row, bottom row). The rule's thickness `t`
/// is the median count. A column whose chain pixels are one run of at most
/// `t` rows, or of `t + 1` rows with no ink right above or below the run
/// (`ink_beyond(column, top, bottom)` false), holds only the rule and is
/// erased as it is: the extra row is the rule's own uneven edge, while a
/// letter's row continues into the letter. In any other
/// column a letter stroke resting on the rule has joined the chain, and
/// only the band interpolated between the nearest such clean columns on
/// either side is erased, so the letter keeps its rows above and below the
/// rule. The interpolated edges are rounded inwards: on a straight tilted
/// rule the band then never passes the rule's true edges, and where the
/// rule's step under the letter cannot be seen at most one rule row stays.
/// A chain without a clean column is erased whole. Past the last clean
/// column at either end of the chain the band keeps that column's rows, so
/// on a tilted rule a letter at the page edge can keep or lose one row more
/// than interpolation would give. A pen stroke one row thick lying flat on
/// the rule for at least the rule's minimum run length looks like the
/// rule's uneven edge (`t + 1` rows with paper beyond) and is erased with
/// it. The flat bottom of a thin-pen bowl is usually shorter than that run.
fn rule_band(
    cover: &[ColumnCover],
    ink_beyond: impl Fn(usize, u32, u32) -> bool,
) -> Vec<Option<(u32, u32)>> {
    let mut counts: Vec<u32> = cover.iter().map(|c| c.0).filter(|&n| n > 0).collect();
    if counts.is_empty() {
        return vec![None; cover.len()];
    }
    let mid = counts.len() / 2;
    let t = *counts.select_nth_unstable(mid).1;
    let clean: Vec<bool> = cover
        .iter()
        .enumerate()
        .map(|(x, &(n, top, bot))| {
            n > 0 && bot - top + 1 == n && (n <= t || (n == t + 1 && !ink_beyond(x, top, bot)))
        })
        .collect();
    let mut prev = vec![None; cover.len()];
    let mut last = None;
    for x in 0..cover.len() {
        if clean[x] {
            last = Some(x);
        }
        prev[x] = last;
    }
    let mut next = None;
    let mut band = vec![None; cover.len()];
    for x in (0..cover.len()).rev() {
        let c = &cover[x];
        if clean[x] {
            next = Some(x);
        }
        band[x] = match (c.0, prev[x], next) {
            (0, _, _) => None,
            _ if clean[x] => Some((c.1, c.2)),
            (_, Some(p), Some(q)) => {
                let f = (x - p) as f32 / (q - p) as f32;
                let at = |a: u32, b: u32| a as f32 + (b as f32 - a as f32) * f;
                let top = at(cover[p].1, cover[q].1).ceil() as u32;
                let bot = at(cover[p].2, cover[q].2).floor() as u32;
                (top <= bot).then_some((top, bot))
            }
            (_, Some(s), None) | (_, None, Some(s)) => Some((cover[s].1, cover[s].2)),
            (_, None, None) => Some((c.1, c.2)),
        };
    }
    band
}

/// Binary page: 0 where the gray page is at or below its Otsu threshold,
/// 255 elsewhere. A page whose two Otsu classes differ by less than
/// `MIN_CLASS_CONTRAST` in mean luma (blank paper, paper noise) is all
/// paper. The class means are used rather than percentiles because a
/// handwritten page often holds well under a tenth of its pixels in ink.
pub(crate) fn ink_mask(gray: &GrayImage) -> GrayImage {
    let mut hist = [0u64; 256];
    for p in gray.pixels() {
        hist[p[0] as usize] += 1;
    }
    let total: u64 = hist.iter().sum();
    let paper = || GrayImage::from_pixel(gray.width(), gray.height(), Luma([255]));
    if total == 0 {
        return paper();
    }
    let threshold = otsu(&hist, total);
    let mean = |range: std::ops::RangeInclusive<usize>| {
        let (sum, n) = range.fold((0f64, 0u64), |(s, n), v| {
            (s + v as f64 * hist[v] as f64, n + hist[v])
        });
        (n > 0).then(|| sum / n as f64)
    };
    let (Some(dark), Some(light)) = (
        mean(0..=threshold as usize),
        mean(threshold as usize + 1..=255),
    ) else {
        return paper();
    };
    if light - dark < MIN_CLASS_CONTRAST {
        return paper();
    }
    GrayImage::from_fn(gray.width(), gray.height(), |x, y| {
        Luma([if gray.get_pixel(x, y)[0] <= threshold {
            0
        } else {
            255
        }])
    })
}

/// Otsu threshold of a luma histogram: values at or below it are one class.
fn otsu(hist: &[u64; 256], total: u64) -> u8 {
    let sum: f64 = hist
        .iter()
        .enumerate()
        .map(|(v, &n)| v as f64 * n as f64)
        .sum();
    let (mut weight_b, mut sum_b) = (0f64, 0f64);
    let (mut best, mut best_var) = (127u8, -1f64);
    for (v, &n) in hist.iter().enumerate() {
        weight_b += n as f64;
        if weight_b == 0.0 {
            continue;
        }
        let weight_f = total as f64 - weight_b;
        if weight_f == 0.0 {
            break;
        }
        sum_b += v as f64 * n as f64;
        let mean_b = sum_b / weight_b;
        let mean_f = (sum - sum_b) / weight_f;
        let var = weight_b * weight_f * (mean_b - mean_f).powi(2);
        if var > best_var {
            best_var = var;
            best = v as u8;
        }
    }
    best
}

fn median_luma(gray: &GrayImage) -> u8 {
    let mut hist = [0u64; 256];
    for p in gray.pixels() {
        hist[p[0] as usize] += 1;
    }
    let half = (gray.width() as u64 * gray.height() as u64).div_ceil(2);
    let mut seen = 0;
    for (v, &n) in hist.iter().enumerate() {
        seen += n;
        if seen >= half {
            return v as u8;
        }
    }
    255
}

/// One text line handed to the strip dewarp: the detector's own box, with
/// its contour, for a line that stayed one box; a box without contour (the
/// strip is then cut along its oriented box) for a merged, split or
/// projected line.
#[derive(Debug, Clone)]
pub(crate) struct LineBox {
    pub text_box: DetectedTextBox,
}

/// Lines of a page in reading order (top to bottom by line centre, left to
/// right on the same row): the detector boxes repaired by
/// [`merge_and_split_lines`], or [`projection_lines`] of `binary` when the
/// detector found nothing.
fn page_lines(boxes: &[DetectedTextBox], binary: &GrayImage) -> Vec<LineBox> {
    let mut lines = merge_and_split_lines(boxes, binary);
    if lines.is_empty() {
        lines = projection_lines(binary);
    }
    reading_order(lines)
}

/// Lines grouped into rows and put in reading order. Heights are measured
/// in each box's line frame; the line height is [`median_height`] of the
/// boxes. Two boxes share a row when they overlap across the line (in the
/// pair's line frame) by more than `MERGE_OVERLAP` times the smaller of the
/// line height and the two heights.
///
/// A word is a box of ordinary size: from half to `SPLIT_HEIGHT` line
/// heights tall and at least a line height long. A box over `SPLIT_HEIGHT`
/// line heights is tall (a drawing, a stamp, a photo, a drop cap, unsplit
/// lines) when it shares a row with two words that do not share a row with
/// each other and stand more than a line height apart across it: it stands
/// beside two rows of ordinary writing. Words of large writing share a row
/// with at most one such row, so they stay lines, as do two drawings side by
/// side. A box that is not tall is small when it is less than half as long
/// as it is tall (a stroke, a tail, a lone `l`) or under half the
/// width-weighted median height of itself and the boxes that are not tall
/// it shares a row with (a comma, an i-dot, a speck, a small inserted word,
/// an x-height word beside tall ones). The other boxes are lines.
///
/// Each line links to its nearest row-sharing line on the right; linked
/// lines form one row. The link is dropped only when that line's own
/// nearest left line is another line clearly on a different row from this
/// one (no overlap across, more than a line height apart). A word with no
/// row-sharing line on its right also links to the nearest word on its
/// right within two line heights that it overlaps across the line by more
/// than `CONTINUE_OVERLAP` of the smaller height, when no link leads into
/// that word yet: a short word sitting low in a rising row then keeps the
/// row together. A word picked so by two or more row ends gets none of
/// those links and stands as its own row between them. A small box joins the row of the line it overlaps most
/// across (the upper one on a tie), so a mark in the band where two rows
/// touch neither joins the rows nor takes the place of a word's link to the
/// next word. A tall box joins the row of the highest line it shares a row
/// with, so a drop cap opens its first row and a drawing beside rows leaves
/// them apart. Small and tall boxes that share a row with no line link to
/// each other by the nearest-right rule.
///
/// Rows run top to bottom by the mean centre height of their lines (of all
/// their boxes when they hold none), so a tall box that joins a row does not
/// move the row past its neighbours. Boxes in a row run left to right. Every
/// choice above breaks ties on geometry and the final sort compares plain
/// keys (row height, row start, centre x, centre y), so the order is total
/// and does not depend on the order of `lines`.
fn reading_order(lines: Vec<LineBox>) -> Vec<LineBox> {
    let n = lines.len();
    if n < 2 {
        return lines;
    }
    let boxes: Vec<&OrientedRect> = lines.iter().map(|l| &l.text_box.oriented_box).collect();
    let frames: Vec<OrientedRect> = boxes.iter().map(|b| line_frame(b)).collect();
    let heights: Vec<f32> = frames.iter().map(|f| f.height).collect();
    let line_h = median_height(lines.iter().map(|l| &l.text_box)).max(1.0);
    let geometry: Vec<Vec<PairGeometry>> = (0..n)
        .map(|i| (0..n).map(|j| pair_geometry(boxes[i], boxes[j])).collect())
        .collect();
    let shares: Vec<Vec<bool>> = (0..n)
        .map(|i| {
            (0..n)
                .map(|j| {
                    let scale = line_h.min(heights[i].min(heights[j]).max(1.0));
                    i != j && geometry[i][j].overlap > MERGE_OVERLAP * scale
                })
                .collect()
        })
        .collect();
    let word: Vec<bool> = (0..n)
        .map(|i| {
            (0.5 * line_h..=SPLIT_HEIGHT * line_h).contains(&heights[i])
                && frames[i].width >= line_h
        })
        .collect();
    let tall: Vec<bool> = (0..n)
        .map(|i| {
            let mates: Vec<usize> = (0..n).filter(|&j| word[j] && shares[i][j]).collect();
            heights[i] > SPLIT_HEIGHT * line_h
                && mates.iter().any(|&a| {
                    mates.iter().any(|&b| {
                        let apart = (geometry[i][a].across - geometry[i][b].across).abs();
                        !shares[a][b] && apart > line_h
                    })
                })
        })
        .collect();
    let small: Vec<bool> = (0..n)
        .map(|i| {
            let near = (0..n).filter(|&j| j == i || (shares[i][j] && !tall[j]));
            !tall[i]
                && (frames[i].width < 0.5 * heights[i]
                    || heights[i]
                        < 0.5 * weighted_median(near.map(|j| (heights[j], frames[j].width))))
        })
        .collect();
    // Each box of `set` to its nearest row-sharing box of `set` on the
    // right, unless that box's own nearest left box of `set` is clearly on
    // another row. Ties go to the box nearer across the line, then the
    // upper one, then the one further left.
    let links = |set: &[bool]| -> Vec<(usize, usize)> {
        let nearest = |i: usize, right: bool| -> Option<usize> {
            (0..n)
                .filter(|&j| j != i && set[j] && shares[i][j])
                .filter_map(|j| {
                    let g = &geometry[i][j];
                    let side = if right { g.along > 0.0 } else { g.along < 0.0 };
                    side.then_some((j, g.gap, g.across))
                })
                .min_by(|a, b| {
                    a.1.total_cmp(&b.1)
                        .then(a.2.abs().total_cmp(&b.2.abs()))
                        .then(a.2.total_cmp(&b.2))
                        .then(boxes[a.0].cx.total_cmp(&boxes[b.0].cx))
                })
                .map(|(j, _, _)| j)
        };
        (0..n)
            .filter(|&i| set[i])
            .filter_map(|i| {
                let j = nearest(i, true)?;
                let other_row = nearest(j, false).filter(|&k| k != i).is_some_and(|k| {
                    let g = &geometry[i][k];
                    g.overlap <= 0.0 && g.across.abs() > line_h
                });
                (!other_row).then_some((i, j))
            })
            .collect()
    };
    let mut rows = UnionFind::new(n);
    let is_line: Vec<bool> = (0..n).map(|i| !small[i] && !tall[i]).collect();
    let mut linked_out = vec![false; n];
    let mut linked_in = vec![false; n];
    for (i, j) in links(&is_line) {
        rows.union(i, j);
        linked_out[i] = true;
        linked_in[j] = true;
    }
    let row_end = |i: usize| {
        word[i]
            && is_line[i]
            && !linked_out[i]
            && !(0..n).any(|j| is_line[j] && shares[i][j] && geometry[i][j].along > 0.0)
    };
    let continued: Vec<(usize, usize)> = (0..n)
        .filter(|&i| row_end(i))
        .filter_map(|i| {
            (0..n)
                .filter(|&j| j != i && word[j] && is_line[j] && !linked_in[j])
                .filter(|&j| {
                    let g = &geometry[i][j];
                    g.along > 0.0
                        && g.gap < 2.0 * line_h
                        && g.overlap > CONTINUE_OVERLAP * heights[i].min(heights[j])
                })
                .min_by(|&p, &q| {
                    let (gp, gq) = (&geometry[i][p], &geometry[i][q]);
                    gp.gap
                        .total_cmp(&gq.gap)
                        .then(gp.across.abs().total_cmp(&gq.across.abs()))
                        .then(boxes[p].cy.total_cmp(&boxes[q].cy))
                })
                .map(|j| (i, j))
        })
        .collect();
    // A word picked by two row ends stands between two rows and belongs to
    // neither; joining it to both would merge the rows.
    for &(i, j) in &continued {
        if continued.iter().all(|&(k, t)| t != j || k == i) {
            rows.union(i, j);
        }
    }
    let mut alone = vec![false; n];
    for i in (0..n).filter(|&i| small[i]) {
        let host = (0..n)
            .filter(|&j| is_line[j] && shares[i][j])
            .max_by(|&p, &q| {
                let (gp, gq) = (&geometry[i][p], &geometry[i][q]);
                gp.overlap
                    .total_cmp(&gq.overlap)
                    .then(gq.across.total_cmp(&gp.across))
                    .then(boxes[q].cx.total_cmp(&boxes[p].cx))
            });
        match host {
            Some(j) => rows.union(i, j),
            None => alone[i] = true,
        }
    }
    for i in (0..n).filter(|&i| tall[i]) {
        let host = (0..n)
            .filter(|&j| is_line[j] && shares[i][j])
            .min_by(|&p, &q| {
                let (gp, gq) = (&geometry[i][p], &geometry[i][q]);
                gp.across
                    .total_cmp(&gq.across)
                    .then(gp.gap.total_cmp(&gq.gap))
                    .then(boxes[p].cx.total_cmp(&boxes[q].cx))
            });
        match host {
            Some(j) => rows.union(i, j),
            None => alone[i] = true,
        }
    }
    for (i, j) in links(&alone) {
        rows.union(i, j);
    }
    // Per row: sum and count of line centres, of all centres, and the
    // leftmost centre.
    let mut row_sum: Vec<(f32, u32, f32, u32, f32)> = vec![(0.0, 0, 0.0, 0, f32::INFINITY); n];
    for (i, b) in boxes.iter().enumerate() {
        let sum = &mut row_sum[rows.root(i)];
        if is_line[i] {
            sum.0 += b.cy;
            sum.1 += 1;
        }
        sum.2 += b.cy;
        sum.3 += 1;
        sum.4 = sum.4.min(b.cx);
    }
    let mut keyed: Vec<(f32, f32, f32, f32, LineBox)> = lines
        .into_iter()
        .enumerate()
        .map(|(i, line)| {
            let (line_sum, line_count, all_sum, all_count, start) = row_sum[rows.root(i)];
            let row_cy = if line_count > 0 {
                line_sum / line_count as f32
            } else {
                all_sum / all_count as f32
            };
            let o = line.text_box.oriented_box;
            (row_cy, start, o.cx, o.cy, line)
        })
        .collect();
    keyed.sort_by(|a, b| {
        a.0.total_cmp(&b.0)
            .then(a.1.total_cmp(&b.1))
            .then(a.2.total_cmp(&b.2))
            .then(a.3.total_cmp(&b.3))
    });
    keyed.into_iter().map(|(_, _, _, _, line)| line).collect()
}

/// Median of the `(value, weight)` pairs weighted by `weight`: the first
/// value, in rising order, at which the running weight reaches half the
/// total. Zero for no pairs.
fn weighted_median(pairs: impl Iterator<Item = (f32, f32)>) -> f32 {
    let mut pairs: Vec<(f32, f32)> = pairs.collect();
    pairs.sort_by(|a, b| a.0.total_cmp(&b.0));
    let half = pairs.iter().map(|p| p.1.max(0.0)).sum::<f32>() * 0.5;
    let mut sum = 0.0;
    for &(value, weight) in &pairs {
        sum += weight.max(0.0);
        if sum >= half {
            return value;
        }
    }
    pairs.last().map_or(0.0, |p| p.0)
}

/// Disjoint sets over `0..n` with path halving.
struct UnionFind {
    parent: Vec<usize>,
}

impl UnionFind {
    fn new(n: usize) -> Self {
        Self {
            parent: (0..n).collect(),
        }
    }

    fn root(&mut self, mut i: usize) -> usize {
        while self.parent[i] != i {
            self.parent[i] = self.parent[self.parent[i]];
            i = self.parent[i];
        }
        i
    }

    fn union(&mut self, a: usize, b: usize) {
        let (ra, rb) = (self.root(a), self.root(b));
        self.parent[ra] = rb;
    }
}

/// `o` described with its angle in [-π/4, π/4]. The detector reports a
/// contour more than three times taller than wide (a lone `1`, `l` or `!`)
/// a quarter turn round, with width and height swapped; turning it back
/// makes width run along the text line, so the angles of boxes on one line
/// can be averaged and heights compared. The rectangle itself is the same.
/// Lines are taken to run across the page, as everywhere in line repair.
fn line_frame(o: &OrientedRect) -> OrientedRect {
    use std::f32::consts::{FRAC_PI_2, FRAC_PI_4, PI};
    let mut angle = o.angle_radians.rem_euclid(PI);
    let (mut width, mut height) = (o.width, o.height);
    if angle > PI - FRAC_PI_4 {
        angle -= PI;
    } else if angle > FRAC_PI_4 {
        angle -= FRAC_PI_2;
        std::mem::swap(&mut width, &mut height);
    }
    OrientedRect {
        width,
        height,
        angle_radians: angle,
        ..*o
    }
}

/// Position of box `b` relative to box `a` in the pair's own line frame
/// (the width-weighted mean of their [`line_frame`] angles), so slanted
/// lines are measured along and across their slant rather than on
/// axis-aligned boxes.
struct PairGeometry {
    /// Signed distance from `a`'s centre to `b`'s along the line.
    along: f32,
    /// Signed distance from `a`'s centre to `b`'s across the line.
    across: f32,
    /// Space between the near ends along the line; negative when the two
    /// overlap along it.
    gap: f32,
    /// Shared extent across the line: half the sum of the heights minus
    /// the distance across; negative when the two do not meet.
    overlap: f32,
}

fn pair_geometry(a: &OrientedRect, b: &OrientedRect) -> PairGeometry {
    let (a, b) = (line_frame(a), line_frame(b));
    let w = a.width + b.width;
    let angle = if w > 0.0 {
        (a.width * a.angle_radians + b.width * b.angle_radians) / w
    } else {
        0.0
    };
    let (sin, cos) = angle.sin_cos();
    let (dx, dy) = (b.cx - a.cx, b.cy - a.cy);
    let along = dx * cos + dy * sin;
    let across = -dx * sin + dy * cos;
    PairGeometry {
        along,
        across,
        gap: along.abs() - w * 0.5,
        overlap: (a.height + b.height) * 0.5 - across.abs(),
    }
}

/// Repairs detector boxes into lines. Boxes whose oriented height exceeds
/// `SPLIT_HEIGHT` median heights are first cut at near-empty rows of
/// `binary` (0 ink, 255 paper) along their own slant; then boxes whose
/// overlap across the line exceeds `MERGE_OVERLAP` median heights and whose
/// gap along the line is under `MERGE_GAP` median heights join into one
/// line; a joined line that is again too tall is cut once more. All of it is
/// measured in the boxes' line frame, so slanted lines neither merge with
/// their neighbours nor escape a split. The median is [`median_height`] of
/// the input boxes.
pub(crate) fn merge_and_split_lines(boxes: &[DetectedTextBox], binary: &GrayImage) -> Vec<LineBox> {
    if boxes.is_empty() {
        return Vec::new();
    }
    let median = median_height(boxes.iter()).max(1.0);
    let split: Vec<DetectedTextBox> = boxes
        .iter()
        .flat_map(|b| split_tall(b, binary, median))
        .collect();
    merge_boxes(&split, median)
        .into_iter()
        .flat_map(|b| split_tall(&b, binary, median))
        .map(|text_box| LineBox { text_box })
        .collect()
}

/// Median line-frame height of `boxes` weighted by their width along the
/// line, so that dots, commas and specks do not set it even when they
/// outnumber the words. Zero for no boxes.
fn median_height<'a>(boxes: impl Iterator<Item = &'a DetectedTextBox>) -> f32 {
    weighted_median(boxes.map(|b| {
        let frame = line_frame(&b.oriented_box);
        (frame.height, frame.width)
    }))
}

/// Groups boxes on one baseline (union of all pairs that meet the merge
/// rule, measured in the pair's line frame by [`pair_geometry`]) and
/// replaces each group of two or more by one box around it.
fn merge_boxes(boxes: &[DetectedTextBox], median: f32) -> Vec<DetectedTextBox> {
    let n = boxes.len();
    let mut sets = UnionFind::new(n);
    for i in 0..n {
        for j in i + 1..n {
            let g = pair_geometry(&boxes[i].oriented_box, &boxes[j].oriented_box);
            if g.overlap > MERGE_OVERLAP * median && g.gap < MERGE_GAP * median {
                sets.union(i, j);
            }
        }
    }
    let mut groups: Vec<Vec<usize>> = Vec::new();
    let mut group_of = vec![usize::MAX; n];
    for i in 0..n {
        let r = sets.root(i);
        if group_of[r] == usize::MAX {
            group_of[r] = groups.len();
            groups.push(Vec::new());
        }
        groups[group_of[r]].push(i);
    }
    groups
        .into_iter()
        .map(|g| match g.as_slice() {
            [only] => boxes[*only].clone(),
            members => union_box(members.iter().map(|&i| &boxes[i])),
        })
        .collect()
}

/// Box around `members` along their width-weighted mean [`line_frame`]
/// angle; no contour.
fn union_box<'a>(members: impl Iterator<Item = &'a DetectedTextBox> + Clone) -> DetectedTextBox {
    let (mut wsum, mut asum) = (0f32, 0f32);
    for m in members.clone() {
        let o = line_frame(&m.oriented_box);
        wsum += o.width;
        asum += o.width * o.angle_radians;
    }
    let angle = if wsum > 0.0 { asum / wsum } else { 0.0 };
    let (sin, cos) = angle.sin_cos();
    let (mut t0, mut t1, mut p0, mut p1) = (f32::MAX, f32::MIN, f32::MAX, f32::MIN);
    let mut score = 0f32;
    for m in members {
        score = score.max(m.score);
        for (x, y) in m.oriented_box.corners() {
            let t = x * cos + y * sin;
            let p = -x * sin + y * cos;
            t0 = t0.min(t);
            t1 = t1.max(t);
            p0 = p0.min(p);
            p1 = p1.max(p);
        }
    }
    let (tc, pc) = ((t0 + t1) * 0.5, (p0 + p1) * 0.5);
    let oriented = OrientedRect {
        cx: tc * cos - pc * sin,
        cy: tc * sin + pc * cos,
        width: t1 - t0,
        height: p1 - p0,
        angle_radians: angle,
    };
    synthetic_box(oriented, score)
}

fn synthetic_box(oriented: OrientedRect, score: f32) -> DetectedTextBox {
    DetectedTextBox {
        rect: oriented.to_aabb(),
        oriented_box: oriented,
        tight_box: oriented,
        contour: Vec::new(),
        score,
    }
}

/// `b` cut into lines at near-empty rows of its oriented box when its
/// oriented height exceeds `SPLIT_HEIGHT` median heights; otherwise `b`
/// itself. Rows run along the box's angle, one pixel apart across the line,
/// so a slanted box holding two slanted lines still has an empty row
/// between them. Each expected line boundary (the box height divided into
/// whole median-height lines) takes the emptiest row within half a median
/// height of it; a boundary without a row of at most `SPLIT_ROW_INK` of the
/// fullest row's ink is not cut, so a single tall word stays whole. Pieces
/// keep the box's angle and length, in its [`line_frame`].
fn split_tall(b: &DetectedTextBox, binary: &GrayImage, median: f32) -> Vec<DetectedTextBox> {
    let o = line_frame(&b.oriented_box);
    if o.height <= SPLIT_HEIGHT * median || o.width <= 0.0 {
        return vec![b.clone()];
    }
    let h = o.height.ceil() as u32;
    let rows = oriented_row_ink(&o, binary, h);
    let full = rows.iter().copied().max().unwrap_or(0);
    if full == 0 {
        return vec![b.clone()];
    }
    let count = ((o.height / median).round() as u32).max(2);
    let reach = (median * 0.5) as u32;
    let mut cuts: Vec<u32> = Vec::new();
    for k in 1..count {
        let expected = h * k / count;
        let lo = expected
            .saturating_sub(reach)
            .max(cuts.last().map_or(1, |c| c + 1));
        let hi = (expected + reach).min(h - 1);
        let best = (lo..=hi).filter(|&y| y < h).min_by(|&a, &c| {
            rows[a as usize]
                .cmp(&rows[c as usize])
                .then(a.abs_diff(expected).cmp(&c.abs_diff(expected)))
        });
        if let Some(y) = best
            && rows[y as usize] as f32 <= SPLIT_ROW_INK * full as f32
        {
            cuts.push(y);
        }
    }
    if cuts.is_empty() {
        return vec![b.clone()];
    }
    let mut bounds = vec![0.0];
    bounds.extend(cuts.iter().map(|&c| c as f32));
    bounds.push(o.height);
    let (sin, cos) = o.angle_radians.sin_cos();
    bounds
        .windows(2)
        .filter(|w| w[1] > w[0])
        .map(|w| {
            let shift = (w[0] + w[1]) * 0.5 - o.height * 0.5;
            let piece = OrientedRect {
                cx: o.cx - sin * shift,
                cy: o.cy + cos * shift,
                width: o.width,
                height: w[1] - w[0],
                angle_radians: o.angle_radians,
            };
            synthetic_box(piece, b.score)
        })
        .collect()
}

/// Ink pixels of `binary` (0 ink) in each of the `rows` one-pixel rows of
/// the oriented box `o`, counted from its top edge across the line. A pixel
/// belongs to the row its centre falls in; pixels outside the box or the
/// page are not counted.
fn oriented_row_ink(o: &OrientedRect, binary: &GrayImage, rows: u32) -> Vec<u32> {
    let mut ink = vec![0u32; rows as usize];
    let r = clamp_rect(o.to_aabb(), binary.width(), binary.height());
    let (sin, cos) = o.angle_radians.sin_cos();
    let (half_w, half_h) = (o.width * 0.5, o.height * 0.5);
    for y in r.top..r.bottom {
        for x in r.left..r.right {
            if binary.get_pixel(x, y)[0] != 0 {
                continue;
            }
            let (dx, dy) = (x as f32 + 0.5 - o.cx, y as f32 + 0.5 - o.cy);
            let along = dx * cos + dy * sin;
            let across = -dx * sin + dy * cos + half_h;
            if along.abs() > half_w || !(0.0..o.height).contains(&across) {
                continue;
            }
            ink[(across as usize).min(rows as usize - 1)] += 1;
        }
    }
    ink
}

fn clamp_rect(r: Rect, w: u32, h: u32) -> Rect {
    Rect {
        left: r.left.min(w),
        top: r.top.min(h),
        right: r.right.min(w),
        bottom: r.bottom.min(h),
    }
}

/// Lines of a binary page (0 ink, 255 paper) by horizontal ink projection:
/// runs of rows holding ink form bands; a band under 35% of the median band
/// height (an i-dot row, a speck) joins the nearest band within one median
/// height, or is dropped. Each line spans its band's ink columns, grown by
/// a fifth of its height on every side within the page.
pub(crate) fn projection_lines(binary: &GrayImage) -> Vec<LineBox> {
    let (w, h) = binary.dimensions();
    let min_row_ink = (w / 200).max(2);
    let row_has_ink: Vec<bool> = (0..h)
        .map(|y| (0..w).filter(|&x| binary.get_pixel(x, y)[0] == 0).count() as u32 >= min_row_ink)
        .collect();
    let mut bands: Vec<(u32, u32)> = Vec::new();
    let mut y = 0;
    while y < h {
        if !row_has_ink[y as usize] {
            y += 1;
            continue;
        }
        let start = y;
        while y < h && row_has_ink[y as usize] {
            y += 1;
        }
        bands.push((start, y));
    }
    if bands.is_empty() {
        return Vec::new();
    }
    let mut heights: Vec<u32> = bands.iter().map(|(a, b)| b - a).collect();
    heights.sort_unstable();
    let median = heights[heights.len() / 2] as f32;
    let small = |(a, b): (u32, u32)| ((b - a) as f32) < 0.35 * median;
    let mut kept: Vec<(u32, u32)> = bands.iter().copied().filter(|&b| !small(b)).collect();
    for band in bands.into_iter().filter(|&b| small(b)) {
        let nearest = kept.iter_mut().min_by_key(|k| band_gap(**k, band));
        if let Some(k) = nearest
            && band_gap(*k, band) as f32 <= median
        {
            *k = (k.0.min(band.0), k.1.max(band.1));
        }
    }
    kept.sort_unstable();
    kept.into_iter()
        .filter_map(|(top, bottom)| {
            let cols: Vec<u32> = (0..w)
                .filter(|&x| (top..bottom).any(|y| binary.get_pixel(x, y)[0] == 0))
                .collect();
            let (&left, &right) = (cols.first()?, cols.last()?);
            let grow = ((bottom - top) as f32 * 0.2).round() as u32;
            let rect = Rect {
                left: left.saturating_sub(grow),
                top: top.saturating_sub(grow),
                right: (right + 1 + grow).min(w),
                bottom: (bottom + grow).min(h),
            };
            Some(LineBox {
                text_box: synthetic_box(OrientedRect::axis_aligned(rect), 0.0),
            })
        })
        .collect()
}

fn band_gap(a: (u32, u32), b: (u32, u32)) -> u32 {
    if a.1 <= b.0 {
        b.0 - a.1
    } else {
        a.0.saturating_sub(b.1)
    }
}

/// A strip piece padded on the right with its own background tone (the
/// per-channel median) to the smallest width bucket that holds it. A piece
/// wider than the largest bucket is returned as is.
pub(crate) fn pad_to_bucket(piece: &RgbImage) -> RgbImage {
    let (w, h) = piece.dimensions();
    let Some(&bucket) = WIDTH_BUCKETS.iter().find(|&&b| b >= w) else {
        return piece.clone();
    };
    if bucket == w {
        return piece.clone();
    }
    let mut channels = [[0u32; 256]; 3];
    for p in piece.pixels() {
        for c in 0..3 {
            channels[c][p[c] as usize] += 1;
        }
    }
    let half = (w * h).div_ceil(2);
    let tone = channels.map(|hist| {
        let mut seen = 0;
        hist.iter()
            .position(|&n| {
                seen += n;
                seen >= half
            })
            .unwrap_or(255) as u8
    });
    let mut padded = RgbImage::from_pixel(bucket, h, Rgb(tone));
    image::imageops::replace(&mut padded, piece, 0, 0);
    padded
}

/// Position of a firing on the content part of a padded piece:
/// `at × padded_width / content_width`, or `None` when it falls in the
/// padding (beyond 1).
pub(crate) fn at_on_content(at: f32, padded_width: u32, content_width: u32) -> Option<f32> {
    if content_width == 0 {
        return None;
    }
    let on_content = at * padded_width as f32 / content_width as f32;
    (on_content <= 1.0).then_some(on_content)
}

/// How strip pixels map back to the page: through the contour dewarp's
/// per-pixel source map when there is one, otherwise along the oriented box
/// the strip was cut from. `ink` is the strip's binary image (0 ink), used
/// to fit boxes to the letters rather than to the strip's margins.
pub(crate) struct StripMap {
    pub width: u32,
    pub height: u32,
    pub src_map: Option<Vec<(f32, f32)>>,
    pub oriented: OrientedRect,
    pub ink: Option<GrayImage>,
}

impl StripMap {
    /// Page quad of the strip columns `[x0, x1]`, corners top-left,
    /// top-right, bottom-right, bottom-left. Vertically it spans the rows
    /// holding ink within those columns (the letters with their ascenders
    /// and descenders), or the full strip height when there is none.
    fn quad(&self, x0: f32, x1: f32) -> DocumentQuad {
        let w = self.width.max(1) as f32;
        let (top, bottom) = self.ink_rows(x0, x1).unwrap_or((0, self.height));
        match &self.src_map {
            Some(map)
                if self.height > 0
                    && self.width > 0
                    && map.len() == (self.width * self.height) as usize =>
            {
                let at = |x: f32, y: u32| {
                    let col = (x.round().max(0.0) as u32).min(self.width - 1);
                    let (sx, sy) = map[(y * self.width + col) as usize];
                    DocumentPoint { x: sx, y: sy }
                };
                let last = bottom.saturating_sub(1).max(top);
                DocumentQuad::from_corners([at(x0, top), at(x1, top), at(x1, last), at(x0, last)])
            }
            _ => {
                let scale = self.oriented.width / w;
                let mut span = self.oriented.subspan(x0 * scale, x1 * scale);
                if self.height > 0 {
                    let h = self.height as f32;
                    let (t, b) = (top as f32 / h, bottom as f32 / h);
                    let (sin, cos) = span.angle_radians.sin_cos();
                    let shift = ((t + b) * 0.5 - 0.5) * span.height;
                    span.cx -= sin * shift;
                    span.cy += cos * shift;
                    span.height *= b - t;
                }
                quad_of(&span)
            }
        }
    }

    /// First and one-past-last strip row with ink in columns `[x0, x1]`.
    fn ink_rows(&self, x0: f32, x1: f32) -> Option<(u32, u32)> {
        let ink = self.ink.as_ref()?;
        let (w, h) = ink.dimensions();
        if w == 0 || h == 0 {
            return None;
        }
        let c0 = (x0.floor().max(0.0) as u32).min(w - 1);
        let c1 = (x1.ceil().max(0.0) as u32).clamp(c0 + 1, w);
        let has_ink = |y: u32| (c0..c1).any(|x| ink.get_pixel(x, y)[0] == 0);
        let top = (0..h).find(|&y| has_ink(y))?;
        let bottom = (0..h).rev().find(|&y| has_ink(y))? + 1;
        Some((top, bottom))
    }
}

fn quad_of(rect: &OrientedRect) -> DocumentQuad {
    DocumentQuad::from_corners(rect.corners().map(|(x, y)| DocumentPoint { x, y }))
}

/// Words of one line from its firings, left to right. `chars[i].at` is the
/// firing position as a fraction of the whole strip width, in visual order.
///
/// Words split at whitespace firings. A word spans its first and last
/// firing with half the line's median firing gap on each side, shortened to
/// half the gap to a neighbouring firing when that is closer; the span maps
/// to page pixels through `map`. Confidence is the lowest letter score;
/// a gap between two letters of the word above `gap_factor` median gaps
/// marks it suspect; `lexicon` gives the word list evidence for its text.
pub(crate) fn words_from_chars(
    chars: &[StripChar],
    map: &StripMap,
    options: &HandwritingOptions,
    lexicon: &dyn Fn(&str) -> Option<bool>,
) -> Vec<RecognizedWord> {
    let at: Vec<f32> = chars.iter().map(|c| c.at).collect();
    let d = median_gap(&at);
    let spans: Vec<(f32, f32)> = (0..at.len())
        .map(|i| {
            let before = i
                .checked_sub(1)
                .map_or(d, |p| (at[i] - at[p]).clamp(0.0, d));
            let after = at.get(i + 1).map_or(d, |&n| (n - at[i]).clamp(0.0, d));
            (at[i] - before * 0.5, at[i] + after * 0.5)
        })
        .collect();
    let strip_w = map.width as f32;
    let mut words = Vec::new();
    let mut start: Option<usize> = None;
    for i in 0..=chars.len() {
        let is_space = chars.get(i).is_none_or(|c| c.ch.is_whitespace());
        match (start, is_space) {
            (None, false) => start = Some(i),
            (Some(s), true) => {
                let letters = &chars[s..i];
                let text: String = letters.iter().map(|c| c.ch).collect();
                let confidence = letters
                    .iter()
                    .map(|c| c.score)
                    .fold(f32::INFINITY, f32::min);
                let gap_suspect = letters
                    .windows(2)
                    .any(|p| p[1].at - p[0].at > options.gap_factor * d);
                let x0 = spans[s].0.clamp(0.0, 1.0) * strip_w;
                let x1 = spans[i - 1].1.clamp(0.0, 1.0) * strip_w;
                words.push(RecognizedWord {
                    level: word_level(confidence, gap_suspect, lexicon(&text), *options),
                    quad: map.quad(x0, x1),
                    confidence,
                    text,
                });
                start = None;
            }
            _ => {}
        }
    }
    words
}

/// Median of the positive gaps between neighbouring firings; one letter's
/// share of the strip when there is no gap.
fn median_gap(at: &[f32]) -> f32 {
    let mut gaps: Vec<f32> = at
        .windows(2)
        .map(|w| w[1] - w[0])
        .filter(|g| *g > 0.0)
        .collect();
    if gaps.is_empty() {
        return 1.0 / at.len().max(1) as f32;
    }
    gaps.sort_by(f32::total_cmp);
    let mid = gaps.len() / 2;
    if gaps.len() % 2 == 0 {
        (gaps[mid - 1] + gaps[mid]) * 0.5
    } else {
        gaps[mid]
    }
}

/// Firings of a whole strip: each piece padded and read by `recognize`, its
/// firings moved from the padded piece onto the strip, and a space firing
/// at a whitespace cut between two pieces that both have firings. `cancel`
/// is checked before each piece.
fn strip_firings<F>(
    strip: &RgbImage,
    cancel: &CancelToken,
    recognize: &mut F,
) -> Result<Vec<StripChar>, ScanError>
where
    F: FnMut(&DynamicImage) -> Result<Vec<StripChar>, ScanError>,
{
    let strip_w = strip.width().max(1) as f32;
    let mut chars: Vec<StripChar> = Vec::new();
    for StripChunk {
        image,
        src_x0,
        src_x1,
        join_before,
    } in split_strip_on_whitespace(strip, MAX_PIECE_WIDTH)
    {
        cancel.check()?;
        let content_w = src_x1 - src_x0;
        let padded = pad_to_bucket(&image);
        let padded_w = padded.width();
        drop(image);
        let read = recognize(&DynamicImage::ImageRgb8(padded))?;
        let mut piece: Vec<StripChar> = read
            .into_iter()
            .filter_map(|c| {
                let on_content = at_on_content(c.at, padded_w, content_w)?;
                Some(StripChar {
                    at: (src_x0 as f32 + on_content * content_w as f32) / strip_w,
                    ..c
                })
            })
            .collect();
        let has_letter = |cs: &[StripChar]| cs.iter().any(|c| !c.ch.is_whitespace());
        if !join_before.is_empty() && has_letter(&chars) && has_letter(&piece) {
            chars.push(StripChar {
                ch: ' ',
                score: 1.0,
                at: src_x0 as f32 / strip_w,
            });
        }
        chars.append(&mut piece);
    }
    Ok(chars)
}

/// Reads every line strip with `recognize`, checking `cancel` before each
/// line and each piece of a line. `boxes` and `strips` are 1:1; a box
/// without a strip, or a strip without letters, keeps a line with no words.
fn recognize_strips<F>(
    boxes: &[DetectedTextBox],
    strips: Vec<Option<DewarpedStrip>>,
    options: &HandwritingOptions,
    lexicon: &dyn Fn(&str) -> Option<bool>,
    cancel: &CancelToken,
    mut recognize: F,
) -> Result<Vec<RecognizedLine>, ScanError>
where
    F: FnMut(&DynamicImage) -> Result<Vec<StripChar>, ScanError>,
{
    let mut lines = Vec::with_capacity(boxes.len());
    for (b, strip) in boxes.iter().zip(strips) {
        cancel.check()?;
        let Some(strip) = strip else {
            lines.push(line(Vec::new(), 0.0, quad_of(&b.oriented_box)));
            continue;
        };
        let chars = strip_firings(&strip.image, cancel, &mut recognize)?;
        let map = StripMap {
            width: strip.image.width(),
            height: strip.image.height(),
            src_map: strip.src_map,
            oriented: b.oriented_box,
            ink: Some(ink_mask(
                &DynamicImage::ImageRgb8(strip.image.clone()).to_luma8(),
            )),
        };
        drop(strip.image);
        let letters: Vec<f32> = chars
            .iter()
            .filter(|c| !c.ch.is_whitespace())
            .map(|c| c.score)
            .collect();
        let line_confidence = if letters.is_empty() {
            0.0
        } else {
            letters.iter().sum::<f32>() / letters.len() as f32
        };
        let words = words_from_chars(&chars, &map, options, lexicon);
        lines.push(line(
            words,
            line_confidence,
            map.quad(0.0, map.width as f32),
        ));
    }
    Ok(lines)
}

fn line(words: Vec<RecognizedWord>, line_confidence: f32, quad: DocumentQuad) -> RecognizedLine {
    RecognizedLine {
        words,
        direction: TextDirection::Ltr,
        script: PpocrScript::Latin.as_slug().to_string(),
        line_confidence,
        quad,
    }
}

/// Lookup form of a word: Turkish lower case (`I` → `ı`, `İ` → `i`) without
/// leading or trailing punctuation. The form never holds U+0307 (combining dot
/// above), and `I` followed by that dot folds like `İ`, so the key is the one
/// the app's `TurkishText.fold` stores for the user's words.
pub(crate) fn fold_word(word: &str) -> String {
    let trimmed = word.trim_matches(|c: char| !c.is_alphanumeric());
    let mut out = String::with_capacity(trimmed.len());
    let mut chars = trimmed.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            'I' if chars.peek() == Some(&'\u{0307}') => {
                chars.next();
                out.push('i');
            }
            'I' => out.push('ı'),
            'İ' => out.push('i'),
            '\u{0307}' => {}
            other => out.extend(other.to_lowercase()),
        }
    }
    out
}

/// Word list evidence for one recognized word: `Some(true)` when its key
/// ([`list_key`]: folded case, edge punctuation and circumflex) is one of the
/// user's words (`known`, built by [`user_word_set`]) or in `list`,
/// `Some(false)` when `list` is given and lacks it, `None` otherwise. A word
/// without letters (a number, a lone mark) gives `None`: a word list says
/// nothing about it.
///
/// A word with an apostrophe inside (`'`, `’` or `ʼ`) is a proper noun,
/// abbreviation or number with its suffix written apart (`İstanbul'a`,
/// `Ayşe'ye`, `TBMM'de`). The whole word or the word without its apostrophe
/// must be a hit for `Some(true)`; anything else is `None`. A listed part
/// before the apostrophe is not enough: the suffix after it is unchecked, so
/// a misread suffix (`İstanbul'dun`) must not be trusted more than a plain
/// misspelling, and a list of common words cannot judge a name either.
pub fn lexicon_evidence(
    word: &str,
    known: &std::collections::HashSet<String>,
    list: Option<&WordList>,
) -> Option<bool> {
    let key = fold_word(word);
    if !key.chars().any(char::is_alphabetic) {
        return None;
    }
    let joined: Option<String> = key
        .contains(is_apostrophe)
        .then(|| key.chars().filter(|&c| !is_apostrophe(c)).collect());
    let forms = || std::iter::once(key.as_str()).chain(joined.as_deref());
    if forms().any(|form| known.contains(&fold_circumflex(form))) {
        return Some(true);
    }
    let list = list?;
    if forms().any(|form| list.contains_folded(form)) {
        return Some(true);
    }
    if joined.is_some() { None } else { Some(false) }
}

/// An apostrophe that separates a suffix from a name in Turkish writing.
fn is_apostrophe(c: char) -> bool {
    matches!(c, '\'' | '\u{2019}' | '\u{02BC}')
}

/// The user's words keyed like the word list ([`list_key`]), so a word taught
/// with or without a circumflex (`Nâzım`, `Nazım`) matches either spelling.
fn user_word_set(words: &[String]) -> std::collections::HashSet<String> {
    words
        .iter()
        .map(|w| list_key(w))
        .filter(|w| !w.is_empty())
        .collect()
}

#[cfg(test)]
#[path = "handwriting_order_tests.rs"]
mod order_tests;

#[cfg(test)]
mod tests {
    use super::*;

    fn rect_box(left: u32, top: u32, right: u32, bottom: u32) -> DetectedTextBox {
        synthetic_box(
            OrientedRect::axis_aligned(Rect {
                left,
                top,
                right,
                bottom,
            }),
            0.9,
        )
    }

    fn paper(w: u32, h: u32) -> GrayImage {
        GrayImage::from_pixel(w, h, Luma([255]))
    }

    fn ink(img: &mut GrayImage, x0: u32, y0: u32, x1: u32, y1: u32) {
        for y in y0..y1 {
            for x in x0..x1 {
                img.put_pixel(x, y, Luma([0]));
            }
        }
    }

    /// Letter-like strokes (6 px wide, 8 px apart) filling `x0..x1` on rows
    /// `y0..y1`.
    fn writing(img: &mut GrayImage, x0: u32, x1: u32, y0: u32, y1: u32) {
        let mut x = x0;
        while x + 6 <= x1 {
            ink(img, x, y0, x + 6, y1);
            x += 14;
        }
    }

    fn rect_of(line: &LineBox) -> Rect {
        line.text_box.oriented_box.to_aabb()
    }

    fn options() -> HandwritingOptions {
        default_handwriting_options()
    }

    fn no_lexicon(_: &str) -> Option<bool> {
        None
    }

    #[test]
    fn default_options_match_the_measured_thresholds() {
        let o = default_handwriting_options();
        assert!(!o.remove_rules);
        assert_eq!(
            (o.ok_threshold, o.unreadable_threshold, o.gap_factor),
            (0.80, 0.43, 2.5)
        );
    }

    #[test]
    fn default_unreadable_boundary_is_inclusive_at_the_threshold() {
        // A word at the threshold is shown for checking and one just below it
        // is unreadable. A word list hit moves the boundary down by its step;
        // 0.34 and 0.32 bracket the shifted cut, since the f32 sum at the cut
        // itself is not exact.
        let o = default_handwriting_options();
        assert_eq!(word_level(0.43, false, None, o), WordLevel::Check);
        assert_eq!(word_level(0.4299, false, None, o), WordLevel::Unreadable);
        assert_eq!(word_level(0.34, false, Some(true), o), WordLevel::Check);
        assert_eq!(
            word_level(0.32, false, Some(true), o),
            WordLevel::Unreadable
        );
    }

    #[test]
    fn merge_same_baseline_boxes() {
        // Three fragments of one handwritten line (40 px tall) with small
        // gaps, and a second line below that must stay separate.
        let boxes = [
            rect_box(100, 100, 300, 140),
            rect_box(330, 104, 500, 142),
            rect_box(540, 98, 700, 139),
            rect_box(100, 200, 400, 240),
        ];
        let lines = merge_and_split_lines(&boxes, &paper(1000, 400));
        assert_eq!(lines.len(), 2, "{lines:?}");
        let first = lines
            .iter()
            .map(rect_of)
            .find(|r| r.top < 150)
            .expect("first line");
        assert!(first.left <= 100 && first.right >= 700, "{first:?}");
        assert!(first.top <= 98 && first.bottom >= 142, "{first:?}");
        assert!(
            lines
                .iter()
                .all(|l| l.text_box.contour.is_empty() || l.text_box.oriented_box.width < 400.0)
        );
        // A far fragment on the same row (gap over 1.5 heights) stays apart.
        let far = [rect_box(100, 100, 300, 140), rect_box(400, 100, 600, 140)];
        assert_eq!(merge_and_split_lines(&far, &paper(1000, 400)).len(), 2);
    }

    #[test]
    fn single_detector_box_keeps_its_contour() {
        let mut b = rect_box(100, 100, 300, 140);
        b.contour = vec![100.0, 100.0, 300.0, 100.0, 300.0, 140.0, 100.0, 140.0];
        let lines =
            merge_and_split_lines(&[b.clone(), rect_box(100, 300, 300, 340)], &paper(500, 500));
        assert_eq!(lines[0].text_box.contour, b.contour);
    }

    #[test]
    fn split_tall_box_into_two_lines() {
        let mut page = paper(800, 400);
        writing(&mut page, 100, 600, 100, 130);
        writing(&mut page, 100, 600, 150, 180);
        let boxes = [
            // One box over both lines, and short boxes that set the median.
            rect_box(95, 95, 605, 185),
            rect_box(100, 250, 300, 290),
            rect_box(320, 250, 500, 290),
            rect_box(100, 320, 300, 360),
        ];
        let lines = merge_and_split_lines(&boxes, &page);
        let mut tall: Vec<Rect> = lines.iter().map(rect_of).filter(|r| r.top < 200).collect();
        tall.sort_by_key(|r| r.top);
        assert_eq!(tall.len(), 2, "{tall:?}");
        assert!(
            tall[0].top <= 100 && tall[0].bottom > 130 && tall[0].bottom <= 150,
            "{tall:?}"
        );
        assert!(
            tall[1].top >= 130 && tall[1].top < 150 && tall[1].bottom >= 180,
            "{tall:?}"
        );
        // A tall single word without an empty row stays one box.
        let mut word = paper(800, 400);
        ink(&mut word, 100, 100, 300, 190);
        let single = [
            rect_box(95, 95, 305, 195),
            rect_box(100, 250, 300, 290),
            rect_box(100, 320, 300, 360),
        ];
        assert_eq!(merge_and_split_lines(&single, &word).len(), 3);
    }

    #[test]
    fn projection_fallback_finds_lines_when_detector_empty() {
        let mut page = paper(1000, 600);
        writing(&mut page, 100, 800, 100, 140);
        writing(&mut page, 100, 600, 200, 240);
        writing(&mut page, 150, 700, 300, 340);
        // i-dots above the second line join it, a lone speck elsewhere goes.
        ink(&mut page, 120, 186, 126, 192);
        ink(&mut page, 900, 500, 903, 503);
        let lines = page_lines(&[], &page);
        assert_eq!(lines.len(), 3, "{lines:?}");
        let rects: Vec<Rect> = lines.iter().map(rect_of).collect();
        assert!(rects[0].top <= 100 && rects[0].bottom >= 140);
        assert!(
            rects[1].top <= 186 && rects[1].bottom >= 240,
            "{:?}",
            rects[1]
        );
        assert!(rects[2].left <= 150 && rects[2].right >= 690);
        assert!(rects.windows(2).all(|p| p[0].top < p[1].top));
    }

    fn write_png(img: &DynamicImage) -> std::path::PathBuf {
        use std::sync::atomic::{AtomicUsize, Ordering};
        static N: AtomicUsize = AtomicUsize::new(0);
        let path = std::env::temp_dir().join(format!(
            "htr-{}-{}.png",
            std::process::id(),
            N.fetch_add(1, Ordering::SeqCst)
        ));
        img.save(&path).expect("write test page");
        path
    }

    #[test]
    fn rule_removal_only_on_recognition_copy() {
        // Ruled paper: gray rules every 60 px across the page, a margin
        // line down the left, dark writing sitting on a rule and a short
        // dark strike-through between rules.
        let mut page = GrayImage::from_pixel(800, 600, Luma([245]));
        for y in (60..600).step_by(60) {
            for x in 0..800 {
                page.put_pixel(x, y, Luma([110]));
                page.put_pixel(x, y + 1, Luma([110]));
            }
        }
        for y in 0..600 {
            page.put_pixel(50, y, Luma([110]));
        }
        let mut words = page.clone();
        writing(&mut words, 100, 400, 95, 121);
        ink(&mut words, 500, 330, 700, 333);
        for (y0, y1) in [(95, 121), (330, 333)] {
            for y in y0..y1 {
                for x in 100..700 {
                    if words.get_pixel(x, y)[0] == 0 {
                        words.put_pixel(x, y, Luma([15]));
                    }
                }
            }
        }
        let path = write_png(&DynamicImage::ImageLuma8(words.clone()));
        let before = std::fs::read(&path).unwrap();

        let decoded = decode_processed(&path).unwrap();
        let copy = recognition_copy(decoded, true).to_luma8();
        assert!(
            (0..800).all(|x| copy.get_pixel(x, 180)[0] > 200),
            "rule left"
        );
        assert!(
            (0..600).all(|y| copy.get_pixel(50, y)[0] > 200),
            "margin left"
        );
        // Writing survives where it does not sit on a rule, also in the row
        // right above the rule it touches.
        assert_eq!(copy.get_pixel(100, 100)[0], 15);
        assert_eq!(copy.get_pixel(100, 110)[0], 15);
        assert_eq!(copy.get_pixel(100, 119)[0], 15);
        assert!(copy.get_pixel(100, 120)[0] > 200, "rule under a letter");
        // A strike-through shorter than a third of the page stays.
        assert!((500..700).all(|x| copy.get_pixel(x, 331)[0] == 15));
        // Without the option the copy keeps every pixel.
        let kept = recognition_copy(decode_processed(&path).unwrap(), false).to_luma8();
        assert_eq!(kept, words);

        assert_eq!(std::fs::read(&path).unwrap(), before);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn bucket_padding_maps_at_back_to_content() {
        let mut piece = RgbImage::from_pixel(300, 48, Rgb([240, 235, 230]));
        for x in 10..20 {
            piece.put_pixel(x, 20, Rgb([0, 0, 0]));
        }
        let padded = pad_to_bucket(&piece);
        assert_eq!(padded.dimensions(), (384, 48));
        assert_eq!(*padded.get_pixel(15, 20), Rgb([0, 0, 0]));
        assert_eq!(*padded.get_pixel(350, 10), Rgb([240, 235, 230]));
        assert_eq!(pad_to_bucket(&RgbImage::new(256, 48)).width(), 256);
        assert_eq!(pad_to_bucket(&RgbImage::new(961, 48)).width(), 961);
        assert_eq!(pad_to_bucket(&RgbImage::new(700, 48)).width(), 768);

        let on = at_on_content(0.5, 384, 300).unwrap();
        assert!((on - 0.64).abs() < 1e-6, "{on}");
        assert_eq!(at_on_content(0.9, 384, 300), None);
        assert_eq!(at_on_content(300.0 / 384.0, 384, 300), Some(1.0));
    }

    fn chars(spec: &[(char, f32, f32)]) -> Vec<StripChar> {
        spec.iter()
            .map(|&(ch, at, score)| StripChar { ch, score, at })
            .collect()
    }

    /// Firings spread evenly over a strip, one cell per character.
    fn even(text: &str, score: f32) -> Vec<StripChar> {
        let n = text.chars().count() as f32;
        text.chars()
            .enumerate()
            .map(|(i, ch)| StripChar {
                ch,
                score,
                at: (i as f32 + 0.5) / n,
            })
            .collect()
    }

    fn flat_map(width: u32) -> StripMap {
        StripMap {
            width,
            height: 48,
            src_map: None,
            oriented: OrientedRect::axis_aligned(Rect {
                left: 0,
                top: 100,
                right: width,
                bottom: 148,
            }),
            ink: None,
        }
    }

    #[test]
    fn words_split_on_spaces_with_boxes() {
        let text = "Bugün sabah gittik";
        let words = words_from_chars(&even(text, 0.9), &flat_map(1800), &options(), &no_lexicon);
        let texts: Vec<&str> = words.iter().map(|w| w.text.as_str()).collect();
        assert_eq!(texts, ["Bugün", "sabah", "gittik"]);
        // Eighteen 100 px cells: the words cover cells 0–4, 6–10 and 12–17.
        let spans: Vec<(f32, f32)> = words
            .iter()
            .map(|w| (w.quad.top_left.x, w.quad.top_right.x))
            .collect();
        for ((a, b), (x0, x1)) in
            spans
                .iter()
                .zip([(0.0, 500.0), (600.0, 1100.0), (1200.0, 1800.0)])
        {
            assert!((a - x0).abs() < 0.5 && (b - x1).abs() < 0.5, "{spans:?}");
        }
        assert!(spans.windows(2).all(|p| p[0].1 <= p[1].0));
        assert!(
            words
                .iter()
                .all(|w| (w.quad.top_left.y - 100.0).abs() < 0.01
                    && (w.quad.bottom_left.y - 148.0).abs() < 0.01)
        );
        assert!(words.iter().all(|w| w.level == WordLevel::Ok));
    }

    #[test]
    fn word_box_covers_the_letter_rows() {
        // A 48 px strip over page rows 100–148: the first word's ink fills
        // strip rows 12–35, the second word's rows 8–43 (a descender).
        let mut letters = paper(1000, 48);
        ink(&mut letters, 50, 12, 400, 36);
        ink(&mut letters, 600, 8, 950, 44);
        let mut map = flat_map(1000);
        map.ink = Some(letters);
        let c = chars(&[
            ('a', 0.1, 0.9),
            ('b', 0.3, 0.9),
            (' ', 0.5, 0.9),
            ('c', 0.7, 0.9),
            ('d', 0.9, 0.9),
        ]);
        let words = words_from_chars(&c, &map, &options(), &no_lexicon);
        let rows: Vec<(f32, f32)> = words
            .iter()
            .map(|w| (w.quad.top_left.y, w.quad.bottom_left.y))
            .collect();
        assert_eq!(rows, [(112.0, 136.0), (108.0, 144.0)]);
        // A span without ink keeps the full strip height.
        assert_eq!(map.quad(450.0, 550.0).top_left.y, 100.0);
        assert_eq!(map.quad(450.0, 550.0).bottom_left.y, 148.0);
    }

    #[test]
    fn word_box_follows_the_source_map() {
        // A strip whose source map puts strip pixel (x, y) at page
        // (2x + 1000, y + 500).
        let (w, h) = (100u32, 48u32);
        let map = StripMap {
            width: w,
            height: h,
            src_map: Some(
                (0..h)
                    .flat_map(|y| (0..w).map(move |x| (2.0 * x as f32 + 1000.0, y as f32 + 500.0)))
                    .collect(),
            ),
            oriented: OrientedRect::axis_aligned(Rect::default()),
            ink: None,
        };
        let words = words_from_chars(&even("ab", 0.9), &map, &options(), &no_lexicon);
        let q = &words[0].quad;
        assert_eq!((q.top_left.x, q.top_left.y), (1000.0, 500.0));
        assert_eq!((q.bottom_right.x, q.bottom_right.y), (1198.0, 547.0));
    }

    #[test]
    fn word_confidence_is_lowest_letter_and_wide_gap_is_suspect() {
        // Median gap 0.05; "a…c" has a 0.2 gap inside the word (> 2.5 × 0.05).
        let c = chars(&[
            ('x', 0.05, 0.95),
            ('y', 0.10, 0.70),
            ('z', 0.15, 0.99),
            (' ', 0.20, 0.99),
            ('a', 0.25, 0.95),
            ('b', 0.30, 0.95),
            ('c', 0.50, 0.95),
            ('d', 0.55, 0.95),
        ]);
        let words = words_from_chars(&c, &flat_map(1000), &options(), &no_lexicon);
        assert_eq!(words[0].confidence, 0.70);
        assert_eq!(words[0].level, WordLevel::Check);
        assert_eq!(words[1].confidence, 0.95);
        assert_eq!(words[1].level, WordLevel::Check);
        let hit = |w: &str| (w == "xyz").then_some(true);
        let words = words_from_chars(&c, &flat_map(1000), &options(), &hit);
        assert_eq!(words[0].level, WordLevel::Ok);
    }

    #[test]
    fn word_level_table() {
        let o = options();
        assert_eq!(word_level(0.9, false, None, o), WordLevel::Ok);
        assert_eq!(word_level(0.9, true, None, o), WordLevel::Check);
        assert_eq!(word_level(0.6, false, None, o), WordLevel::Check);
        assert_eq!(word_level(0.3, false, None, o), WordLevel::Unreadable);
        assert_eq!(word_level(0.3, true, None, o), WordLevel::Unreadable);
        assert_eq!(word_level(0.80, false, None, o), WordLevel::Ok);
        assert_eq!(word_level(0.45, false, None, o), WordLevel::Check);
        assert_eq!(word_level(0.75, false, Some(true), o), WordLevel::Ok);
        assert_eq!(word_level(0.95, false, Some(true), o), WordLevel::Ok);
        assert_eq!(
            word_level(0.50, false, Some(false), o),
            WordLevel::Unreadable
        );
        assert_eq!(word_level(0.85, false, Some(false), o), WordLevel::Check);
    }

    #[test]
    fn lexicon_hit_raises_and_lowers_confidence() {
        let o = options();
        assert_eq!(word_level(0.75, false, None, o), WordLevel::Check);
        assert_eq!(word_level(0.75, false, Some(true), o), WordLevel::Ok);
        assert_eq!(word_level(0.50, false, None, o), WordLevel::Check);
        assert_eq!(
            word_level(0.50, false, Some(false), o),
            WordLevel::Unreadable
        );
    }

    #[test]
    fn lexicon_evidence_combines_user_words_and_word_list() {
        let dir = std::env::temp_dir().join(format!("hw-evidence-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("list.fst");
        std::fs::write(
            &path,
            super::super::build_word_list(["gittik", "çarşıya"]).unwrap(),
        )
        .unwrap();
        let list = WordList::open(path.to_string_lossy().into_owned()).unwrap();
        std::fs::remove_dir_all(&dir).ok();
        let known = user_word_set(&["Zeynep".to_string()]);
        let none = std::collections::HashSet::new();

        assert_eq!(lexicon_evidence("Gittik.", &none, Some(&list)), Some(true));
        assert_eq!(lexicon_evidence("ÇARŞIYA", &none, Some(&list)), Some(true));
        assert_eq!(lexicon_evidence("gitdik", &none, Some(&list)), Some(false));
        assert_eq!(lexicon_evidence("zeynep", &known, Some(&list)), Some(true));
        assert_eq!(lexicon_evidence("zeynep", &known, None), Some(true));
        assert_eq!(lexicon_evidence("gitdik", &known, None), None);
        assert_eq!(lexicon_evidence("1290", &none, Some(&list)), None);
        assert_eq!(lexicon_evidence("—", &none, Some(&list)), None);
    }

    #[test]
    fn lexicon_evidence_reads_apostrophe_suffixes_and_circumflex() {
        let dir = std::env::temp_dir().join(format!("hw-apostrophe-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("list.fst");
        let words = [
            "ankara",
            "istanbul",
            "istanbul'dan",
            "kağıt",
            "hala",
            "gittik",
        ];
        std::fs::write(&path, super::super::build_word_list(words).unwrap()).unwrap();
        let list = WordList::open(path.to_string_lossy().into_owned()).unwrap();
        std::fs::remove_dir_all(&dir).ok();
        let known = user_word_set(&["Zeynep".to_string(), "Zeynep'in".to_string()]);
        let none = std::collections::HashSet::new();

        // A listed stem before the apostrophe is neutral: the suffix is unchecked,
        // so a misread suffix is never trusted, and a listed name is never a miss.
        assert_eq!(lexicon_evidence("Ankara'ya", &none, Some(&list)), None);
        assert_eq!(lexicon_evidence("İstanbul'a,", &none, Some(&list)), None);
        assert_eq!(
            lexicon_evidence("İstanbul\u{2019}dan", &none, Some(&list)),
            None
        );
        assert_eq!(lexicon_evidence("İstanbul'dun", &none, Some(&list)), None);
        // The whole word, or the word without its apostrophe, is a hit.
        assert_eq!(
            lexicon_evidence("istanbul'dan", &none, Some(&list)),
            Some(true)
        );
        assert_eq!(lexicon_evidence("git'tik", &none, Some(&list)), Some(true));
        // A name the list lacks is not judged, in either letter case.
        assert_eq!(lexicon_evidence("Ayşe'ye", &none, Some(&list)), None);
        assert_eq!(lexicon_evidence("kayseri'de", &none, Some(&list)), None);
        // The user's own word before the apostrophe is neutral too; the whole
        // word taught as one is known.
        assert_eq!(lexicon_evidence("Zeynep'e", &known, None), None);
        assert_eq!(lexicon_evidence("Zeynep'e", &known, Some(&list)), None);
        assert_eq!(lexicon_evidence("Zeynep'in", &known, None), Some(true));
        // Circumflex spellings match the plain list form.
        assert_eq!(lexicon_evidence("kâğıt", &none, Some(&list)), Some(true));
        assert_eq!(lexicon_evidence("Hâlâ", &none, Some(&list)), Some(true));
        // A misspelt common word is still a miss.
        assert_eq!(
            lexicon_evidence("istanbula", &none, Some(&list)),
            Some(false)
        );
        assert_eq!(lexicon_evidence("gitdik", &none, Some(&list)), Some(false));
    }

    #[test]
    fn user_words_match_with_or_without_circumflex() {
        let known = user_word_set(&["Nâzım".to_string(), "kağıt".to_string()]);
        assert_eq!(lexicon_evidence("Nazım", &known, None), Some(true));
        assert_eq!(lexicon_evidence("NÂZIM,", &known, None), Some(true));
        assert_eq!(lexicon_evidence("kâğıt", &known, None), Some(true));
    }

    #[test]
    fn user_words_fold_turkish_case_and_punctuation() {
        let set = user_word_set(&["İstanbul".to_string(), "Irmak".to_string()]);
        assert!(!set.contains(&fold_word("ISTANBUL")));
        assert!(set.contains(&fold_word("istanbul,")));
        assert!(set.contains(&fold_word("IRMAK.")));
        assert!(!set.contains(&fold_word("irmak")));
        // A decomposed İ (I + U+0307) and a decomposed i̇ fold like the precomposed İ.
        assert_eq!(fold_word("I\u{0307}stanbul"), "istanbul");
        assert_eq!(fold_word("i\u{0307}stanbul"), "istanbul");
        assert_eq!(fold_word("İstanbul"), "istanbul");
    }

    fn strip_of(width: u32) -> Option<DewarpedStrip> {
        Some(DewarpedStrip {
            image: RgbImage::from_pixel(width, 48, Rgb([255, 255, 255])),
            src_map: None,
        })
    }

    #[test]
    fn low_confidence_line_is_kept() {
        let boxes = [rect_box(0, 100, 600, 148), rect_box(0, 200, 600, 248)];
        let lines = recognize_strips(
            &boxes,
            vec![strip_of(600), None],
            &options(),
            &no_lexicon,
            &CancelToken::default(),
            |strip| {
                // The piece is padded to 768: firings on the content only.
                assert_eq!(strip.width(), 768);
                Ok(even("az su", 0.35)
                    .into_iter()
                    .map(|c| StripChar {
                        at: c.at * 600.0 / 768.0,
                        ..c
                    })
                    .collect())
            },
        )
        .unwrap();
        assert_eq!(lines.len(), 2);
        let texts: Vec<&str> = lines[0].words.iter().map(|w| w.text.as_str()).collect();
        assert_eq!(texts, ["az", "su"]);
        assert!(
            lines[0]
                .words
                .iter()
                .all(|w| w.level == WordLevel::Unreadable)
        );
        assert!((lines[0].line_confidence - 0.35).abs() < 1e-6);
        // Firings mapped back to the 600 px content: "su" ends at the strip end.
        assert!((lines[0].words[1].quad.top_right.x - 600.0).abs() < 1.0);
        assert!(lines[1].words.is_empty());
        assert_eq!(lines[1].quad.top_left.y, 200.0);
        assert_eq!(lines[0].script, "latin");
    }

    #[test]
    fn long_strip_is_read_in_pieces_joined_by_a_space() {
        let strip = crate::scan::split::tests::word_strip(&crate::scan::split::tests::UNEVEN_WORDS);
        let boxes = [rect_box(0, 0, 3000, 48)];
        let mut widths = Vec::new();
        let lines = recognize_strips(
            &boxes,
            vec![Some(DewarpedStrip {
                image: strip,
                src_map: None,
            })],
            &options(),
            &no_lexicon,
            &CancelToken::default(),
            |piece| {
                widths.push(piece.width());
                Ok(chars(&[('a', 0.1, 0.9), ('b', 0.3, 0.9)]))
            },
        )
        .unwrap();
        assert_eq!(widths, [768; 5]);
        let texts: Vec<&str> = lines[0].words.iter().map(|w| w.text.as_str()).collect();
        assert_eq!(texts, ["ab"; 5]);
    }

    #[test]
    fn cancel_between_lines() {
        let boxes = [rect_box(0, 0, 300, 48), rect_box(0, 100, 300, 148)];
        let cancel = CancelToken::default();
        let mut calls = 0;
        let result = recognize_strips(
            &boxes,
            vec![strip_of(300), strip_of(300)],
            &options(),
            &no_lexicon,
            &cancel,
            |_| {
                calls += 1;
                cancel.cancel();
                Ok(Vec::new())
            },
        );
        assert!(matches!(result, Err(ScanError::Cancelled)));
        assert_eq!(calls, 1);
    }

    #[test]
    fn cancel_between_pieces_of_one_line() {
        let strip = crate::scan::split::tests::word_strip(&crate::scan::split::tests::UNEVEN_WORDS);
        let cancel = CancelToken::default();
        let mut calls = 0;
        let result = recognize_strips(
            &[rect_box(0, 0, 3000, 48)],
            vec![Some(DewarpedStrip {
                image: strip,
                src_map: None,
            })],
            &options(),
            &no_lexicon,
            &cancel,
            |_| {
                calls += 1;
                cancel.cancel();
                Ok(Vec::new())
            },
        );
        assert!(matches!(result, Err(ScanError::Cancelled)));
        assert_eq!(calls, 1);
    }

    fn tilted(cx: f32, cy: f32, w: f32, h: f32, deg: f32, score: f32) -> DetectedTextBox {
        synthetic_box(
            OrientedRect {
                cx,
                cy,
                width: w,
                height: h,
                angle_radians: deg.to_radians(),
            },
            score,
        )
    }

    /// Letter-like strokes (6 px wide, 14 px apart, 60% of `h` tall) along
    /// the oriented line centred at (`cx`, `cy`).
    fn slanted_writing(img: &mut GrayImage, cx: f32, cy: f32, w: f32, h: f32, deg: f32) {
        let (sin, cos) = deg.to_radians().sin_cos();
        let mut t = -w * 0.5;
        while t < w * 0.5 {
            for k in 0..6 {
                let along = t + k as f32;
                let mut across = -h * 0.3;
                while across < h * 0.3 {
                    let x = cx + along * cos - across * sin;
                    let y = cy + along * sin + across * cos;
                    if x >= 0.0 && y >= 0.0 && (x as u32) < img.width() && (y as u32) < img.height()
                    {
                        img.put_pixel(x as u32, y as u32, Luma([0]));
                    }
                    across += 0.5;
                }
            }
            t += 14.0;
        }
    }

    #[test]
    fn slanted_adjacent_lines_stay_apart() {
        // Six 60 px lines, 90 px apart, drifting 2–5° as on unlined paper.
        // Their axis-aligned boxes overlap the neighbouring lines.
        for (width, deg) in [(2000.0, 2.0), (2000.0, 3.0), (2000.0, 5.0), (1000.0, 4.0)] {
            let mut page = paper(2480, 1200);
            let mut boxes = Vec::new();
            for i in 0..6 {
                let cy = 200.0 + i as f32 * 90.0;
                slanted_writing(&mut page, 1240.0, cy, width, 60.0, deg);
                boxes.push(tilted(1240.0, cy, width, 60.0, deg, 0.9));
            }
            let lines = page_lines(&boxes, &page);
            let found: Vec<(f32, f32)> = lines
                .iter()
                .map(|l| (l.text_box.oriented_box.cy, l.text_box.oriented_box.height))
                .collect();
            assert_eq!(lines.len(), 6, "{width} px at {deg}°: {found:?}");
            for (i, (cy, height)) in found.iter().enumerate() {
                assert!(
                    (cy - (200.0 + i as f32 * 90.0)).abs() < 1.0,
                    "{deg}°: {found:?}"
                );
                assert!((height - 60.0).abs() < 1.0, "{deg}°: {found:?}");
            }
        }
    }

    #[test]
    fn slanted_box_over_two_lines_splits_along_its_slant() {
        // Two lines at 3°, 60 px apart, in one detector box: no pixel row
        // between them is empty, but a row along their slant is.
        let deg = 3.0;
        let mut page = paper(2480, 1200);
        slanted_writing(&mut page, 1240.0, 270.0, 2000.0, 50.0, deg);
        slanted_writing(&mut page, 1240.0, 330.0, 2000.0, 50.0, deg);
        let mut boxes = vec![tilted(1240.0, 300.0, 2000.0, 110.0, deg, 0.9)];
        for i in 0..3 {
            boxes.push(tilted(
                1240.0,
                600.0 + i as f32 * 90.0,
                2000.0,
                50.0,
                deg,
                0.9,
            ));
        }
        let rect = boxes[0].rect;
        assert!(
            (270..330).all(|y| (rect.left..rect.right).any(|x| page.get_pixel(x, y)[0] == 0)),
            "every pixel row between the two lines must hold ink"
        );
        let lines = merge_and_split_lines(&boxes, &page);
        let mut pieces: Vec<OrientedRect> = lines
            .iter()
            .map(|l| l.text_box.oriented_box)
            .filter(|o| o.cy < 500.0)
            .collect();
        pieces.sort_by(|a, b| a.cy.total_cmp(&b.cy));
        assert_eq!(pieces.len(), 2, "{pieces:?}");
        for (piece, line_cy) in pieces.iter().zip([270.0, 330.0]) {
            assert!((piece.angle_radians - deg.to_radians()).abs() < 1e-6);
            assert!((piece.cx - 1240.0).abs() < 4.0, "{pieces:?}");
            assert!((piece.cy - line_cy).abs() < 12.0, "{pieces:?}");
            assert!(piece.height > 40.0 && piece.height < 85.0, "{pieces:?}");
        }
    }

    #[test]
    fn reading_order_is_total_for_a_chain_of_close_rows() {
        // Centres 15 px apart in height with reversed x: a pairwise
        // "same row by x, else by y" rule is not transitive here.
        let chain = |h: f32| {
            vec![
                LineBox {
                    text_box: tilted(100.0, 0.0 + h, 40.0, h, 0.0, 0.9),
                },
                LineBox {
                    text_box: tilted(50.0, 15.0 + h, 40.0, h, 0.0, 0.9),
                },
                LineBox {
                    text_box: tilted(0.0, 30.0 + h, 40.0, h, 0.0, 0.9),
                },
            ]
        };
        let xs = |lines: Vec<LineBox>| -> Vec<f32> {
            reading_order(lines)
                .iter()
                .map(|l| l.text_box.oriented_box.cx)
                .collect()
        };
        // 40 px boxes overlap their neighbours by 25 px: one row, by x.
        assert_eq!(xs(chain(40.0)), [0.0, 50.0, 100.0]);
        // 20 px boxes overlap by 5 px: three rows, top to bottom.
        assert_eq!(xs(chain(20.0)), [100.0, 50.0, 0.0]);
        let mut reversed = chain(40.0);
        reversed.reverse();
        assert_eq!(xs(reversed), [0.0, 50.0, 100.0]);
    }

    #[test]
    fn drifting_word_boxes_keep_their_rows() {
        // Twelve rows of five unmerged word boxes (wide word gaps), each row
        // drifting about 48 px down to the right, 70 px between rows. Boxes
        // carry `row * 10 + word` as their score to be identified.
        for seed in 0..200u32 {
            let mut r = seed.wrapping_mul(2_654_435_761).wrapping_add(1);
            let mut rnd = || {
                r ^= r << 13;
                r ^= r >> 17;
                r ^= r << 5;
                (r % 1000) as f32 / 1000.0
            };
            let mut lines: Vec<LineBox> = Vec::new();
            for row in 0..12 {
                for word in 0..5 {
                    let cx = 150.0 + word as f32 * 450.0 + rnd() * 20.0;
                    let cy = 150.0 + row as f32 * 70.0 + word as f32 * 12.0 + rnd() * 10.0;
                    let id = (row * 10 + word) as f32;
                    lines.push(LineBox {
                        text_box: tilted(cx, cy, 200.0, 50.0, 0.0, id),
                    });
                }
            }
            // Shuffle the input so the order comes from the geometry alone.
            for i in (1..lines.len()).rev() {
                let j = (rnd() * (i + 1) as f32) as usize;
                lines.swap(i, j.min(i));
            }
            let page = paper(2480, 1200);
            let ids: Vec<u32> = page_lines(
                &lines.into_iter().map(|l| l.text_box).collect::<Vec<_>>(),
                &page,
            )
            .iter()
            .map(|l| l.text_box.score as u32)
            .collect();
            let expected: Vec<u32> = (0..12)
                .flat_map(|row| (0..5).map(move |word| row * 10 + word))
                .collect();
            assert_eq!(ids, expected, "seed {seed}");
        }
    }

    #[test]
    fn tilted_rules_are_removed_and_short_strokes_stay() {
        // One rule across a 2480 px page per case, tilted as a corrected
        // phone photo of a ruled notebook often is, with letters standing
        // on it and a short strike-through above it.
        for (deg, thick) in [
            (0.0f32, 1u32),
            (0.2, 1),
            (0.5, 1),
            (0.5, 3),
            (1.0, 1),
            (1.0, 3),
            (1.0, 5),
            (2.0, 3),
        ] {
            let (w, h) = (2480u32, 200u32);
            let mut page = paper(w, h);
            let slope = deg.to_radians().tan();
            let rule_y = |x: u32| 60 + (x as f32 * slope) as u32;
            for x in 0..w {
                ink(&mut page, x, rule_y(x), x + 1, rule_y(x) + thick);
            }
            let rule_only = page.clone();
            // 6 px letter strokes standing on the rule near the left end.
            for x in (100..400).step_by(14) {
                ink(&mut page, x, rule_y(x) - 25, x + 6, rule_y(x));
            }
            ink(&mut page, 1200, 20, 1400, 23);
            let rule = rule_pixels(&page);
            let left = |x: u32, y: u32| page.get_pixel(x, y)[0] == 0 && !rule[(y * w + x) as usize];
            let rule_left = (0..w)
                .filter(|&x| (0..h).any(|y| rule_only.get_pixel(x, y)[0] == 0 && left(x, y)))
                .count();
            assert_eq!(
                rule_left, 0,
                "{deg}° {thick} px: rule left in {rule_left} columns"
            );
            assert!(
                (100..400)
                    .step_by(14)
                    .all(|x| (1..25).all(|d| left(x + 2, rule_y(x) - d))),
                "{deg}° {thick} px: letter stroke removed"
            );
            assert!(
                (1200..1400).all(|x| left(x, 21)),
                "{deg}° {thick} px: strike-through removed"
            );
        }
    }

    #[test]
    fn tall_box_beside_two_lines_keeps_their_order() {
        // Three lines on the left and, to their right, a box as tall as two
        // lines (a drawing, a stamp, two lines without a gap between them)
        // level with the first two. Scores identify the boxes.
        let lines = vec![
            LineBox {
                text_box: tilted(500.0, 200.0, 800.0, 50.0, 0.0, 1.0),
            },
            LineBox {
                text_box: tilted(400.0, 280.0, 600.0, 50.0, 0.0, 2.0),
            },
            LineBox {
                text_box: tilted(500.0, 360.0, 800.0, 50.0, 0.0, 3.0),
            },
            LineBox {
                text_box: tilted(1500.0, 240.0, 400.0, 120.0, 0.0, 9.0),
            },
        ];
        let ids = |lines: Vec<LineBox>| -> Vec<u32> {
            reading_order(lines)
                .iter()
                .map(|l| l.text_box.score as u32)
                .collect()
        };
        assert_eq!(ids(lines.clone()), [1, 9, 2, 3]);
        let mut reversed = lines;
        reversed.reverse();
        assert_eq!(ids(reversed), [1, 9, 2, 3]);
    }

    #[test]
    fn rising_row_with_a_short_word_keeps_its_order() {
        // Two rows rising slightly to the right, 100 px word gaps, with an
        // x-height word ("ve") in the middle that overlaps its left
        // neighbour across the line by less than half a median height.
        // Scores identify the boxes: `row * 5 + word`.
        let row = [
            (250.0f32, 212.0f32, 200.0f32, 60.0f32),
            (650.0, 210.0, 200.0, 60.0),
            (945.0, 196.0, 90.0, 25.0),
            (1240.0, 202.0, 200.0, 60.0),
            (1640.0, 200.0, 200.0, 60.0),
        ];
        let mut boxes = Vec::new();
        for r in 0..2 {
            for (k, &(cx, cy, w, h)) in row.iter().enumerate() {
                let id = (r * 5 + k) as f32;
                boxes.push(tilted(cx, cy + r as f32 * 130.0, w, h, 0.0, id));
            }
        }
        let expected: Vec<u32> = (0..10).collect();
        let page = paper(2480, 800);
        for input in [boxes.clone(), boxes.iter().rev().cloned().collect()] {
            let lines: Vec<LineBox> = input
                .iter()
                .cloned()
                .map(|text_box| LineBox { text_box })
                .collect();
            let ids: Vec<u32> = reading_order(lines)
                .iter()
                .map(|l| l.text_box.score as u32)
                .collect();
            assert_eq!(ids, expected, "reading_order");
            let ids: Vec<u32> = page_lines(&input, &page)
                .iter()
                .map(|l| l.text_box.score as u32)
                .collect();
            assert_eq!(ids, expected, "page_lines");
        }
    }

    /// Scores of `boxes` in the order `reading_order` and `page_lines` give,
    /// for the input order and its reverse; each must be one of `expected`.
    fn assert_order(boxes: &[DetectedTextBox], page: &GrayImage, expected: &[&[u32]]) {
        for input in [boxes.to_vec(), boxes.iter().rev().cloned().collect()] {
            let lines: Vec<LineBox> = input
                .iter()
                .cloned()
                .map(|text_box| LineBox { text_box })
                .collect();
            let ids: Vec<u32> = reading_order(lines)
                .iter()
                .map(|l| l.text_box.score as u32)
                .collect();
            assert!(expected.contains(&ids.as_slice()), "reading_order {ids:?}");
            let ids: Vec<u32> = page_lines(&input, page)
                .iter()
                .map(|l| l.text_box.score as u32)
                .collect();
            assert!(expected.contains(&ids.as_slice()), "page_lines {ids:?}");
        }
    }

    #[test]
    fn small_box_between_touching_rows_keeps_their_order() {
        let page = paper(2480, 900);
        // Three full-width line boxes, neighbours overlapping by 10 px across
        // the line, with a comma-size mark or a small inserted word in the
        // band between the first two rows. The small box ends the row it
        // joins; either row is a fair reading, a mix of the two is not.
        let a = tilted(1245.0, 200.0, 2000.0, 120.0, 0.0, 0.0);
        let b = tilted(1235.0, 310.0, 2000.0, 120.0, 0.0, 2.0);
        let c = tilted(1240.0, 420.0, 2000.0, 120.0, 0.0, 3.0);
        let mark = tilted(2100.0, 255.0, 14.0, 16.0, 0.0, 1.0);
        let insert = tilted(1700.0, 255.0, 120.0, 40.0, 0.0, 1.0);
        let either: &[&[u32]] = &[&[0, 1, 2, 3], &[0, 2, 1, 3]];
        assert_order(&[a.clone(), mark, b.clone(), c.clone()], &page, either);
        assert_order(&[a.clone(), insert, b.clone(), c.clone()], &page, either);
        assert_order(&[a, b, c], &page, &[&[0, 2, 3]]);

        // Word boxes, four per row, rows overlapping by 10 px, a mark between
        // the rows after the last word of the first row.
        let mut words = Vec::new();
        for (k, x) in [200.0f32, 600.0, 1000.0, 1400.0].into_iter().enumerate() {
            words.push(tilted(x, 200.0, 220.0, 110.0, 0.0, k as f32));
            words.push(tilted(x + 20.0, 300.0, 220.0, 110.0, 0.0, 5.0 + k as f32));
        }
        words.push(tilted(1560.0, 250.0, 14.0, 16.0, 0.0, 4.0));
        assert_order(
            &words,
            &page,
            &[&[0, 1, 2, 3, 4, 5, 6, 7, 8], &[0, 1, 2, 3, 5, 6, 7, 8, 4]],
        );
    }

    /// Scores below 1000 (the words) in the order `reading_order` and
    /// `page_lines` give for `boxes`, for the input order and its reverse;
    /// each must equal `expected`.
    fn assert_word_order(boxes: &[DetectedTextBox], page: &GrayImage, expected: &[u32], at: &str) {
        let words = |lines: Vec<LineBox>| -> Vec<u32> {
            lines
                .iter()
                .map(|l| l.text_box.score as u32)
                .filter(|&id| id < 1000)
                .collect()
        };
        for input in [boxes.to_vec(), boxes.iter().rev().cloned().collect()] {
            let lines = input
                .iter()
                .cloned()
                .map(|text_box| LineBox { text_box })
                .collect();
            assert_eq!(words(reading_order(lines)), expected, "reading_order {at}");
            assert_eq!(words(page_lines(&input, page)), expected, "page_lines {at}");
        }
    }

    #[test]
    fn touching_word_rows_with_marks_keep_their_rows() {
        // Ten rows of five word boxes with comma-size marks in the bands
        // between rows. Words carry `row * 10 + word` as their score, marks
        // 1000 and up; the words must come out row by row whatever row the
        // marks join. Two kinds of page: 110 px words with one x-height word
        // (50 px, sitting low on the row) per row and neighbouring rows
        // overlapping by 5-15 px; and words of 55-90 px on rows 70-80 px
        // apart, so tall words reach into the next row.
        for mixed in [false, true] {
            for seed in 0..300u32 {
                let mut r = seed.wrapping_mul(2_654_435_761).wrapping_add(7);
                let mut rnd = || {
                    r ^= r << 13;
                    r ^= r >> 17;
                    r ^= r << 5;
                    (r % 1000) as f32 / 1000.0
                };
                let pitch = 70.0 + rnd() * 10.0;
                let mut boxes = Vec::new();
                let mut row_cy = 120.0;
                for row in 0..10 {
                    let low = (rnd() * 5.0) as usize;
                    for word in 0..5 {
                        let cx = 200.0 + word as f32 * 450.0 + rnd() * 20.0;
                        let id = (row * 10 + word) as f32;
                        let (cy, w, h) = if mixed {
                            (row_cy + (rnd() - 0.5) * 10.0, 220.0, 55.0 + rnd() * 35.0)
                        } else if word == low {
                            (row_cy + 20.0, 100.0, 50.0)
                        } else {
                            (row_cy, 220.0, 110.0)
                        };
                        boxes.push(tilted(cx, cy, w, h, 0.0, id));
                    }
                    if row < 9 {
                        let step = if mixed {
                            pitch
                        } else {
                            110.0 - 5.0 - rnd() * 10.0
                        };
                        for m in 0..(rnd() * 3.0) as usize {
                            let x = 150.0 + rnd() * 2200.0;
                            let y = row_cy + step * 0.5 + (rnd() - 0.5) * 6.0;
                            boxes.push(tilted(x, y, 14.0, 16.0, 0.0, (1000 + row * 10 + m) as f32));
                        }
                        row_cy += step;
                    }
                }
                for i in (1..boxes.len()).rev() {
                    let j = (rnd() * (i + 1) as f32) as usize;
                    boxes.swap(i, j.min(i));
                }
                let expected: Vec<u32> = (0..10)
                    .flat_map(|row| (0..5).map(move |word| row * 10 + word))
                    .collect();
                let at = format!("mixed {mixed} seed {seed}");
                assert_word_order(&boxes, &paper(2480, 1400), &expected, &at);
            }
        }
    }

    #[test]
    fn mark_between_rows_of_tall_and_short_words_keeps_their_rows() {
        // Two rows of five words 80 px apart, heights alternating between
        // 90 px and 60 px so that only some words of the two rows stand one
        // over the other, and one comma-size mark in the band between them
        // at each place along the rows.
        let heights = [90.0f32, 60.0, 90.0, 60.0, 90.0];
        let expected: Vec<u32> = (0..2)
            .flat_map(|row| (0..5).map(move |word| row * 10 + word))
            .collect();
        for step in 0..19 {
            let mark_x = 150.0 + step as f32 * 100.0;
            let mut boxes = Vec::new();
            for row in 0..2 {
                for word in 0..5 {
                    let cx = 200.0 + word as f32 * 400.0;
                    let cy = 100.0 + row as f32 * 80.0;
                    let id = (row * 10 + word) as f32;
                    boxes.push(tilted(cx, cy, 220.0, heights[(word + row) % 5], 0.0, id));
                }
            }
            boxes.push(tilted(mark_x, 140.0, 14.0, 16.0, 0.0, 1000.0));
            let at = format!("mark at x {mark_x}");
            assert_word_order(&boxes, &paper(2480, 400), &expected, &at);
        }
    }

    #[test]
    fn specks_outnumbering_words_between_rows_keep_their_rows() {
        // Two rows of six 104 px words overlapping by 4 px across, with 8-21
        // specks of 10 x 10 px in the band between them: more specks than
        // words, so the plain median height is a speck's.
        let expected: Vec<u32> = (0..2)
            .flat_map(|row| (0..6).map(move |word| row * 10 + word))
            .collect();
        for seed in 1..100u32 {
            let mut r = seed.wrapping_mul(2_654_435_761);
            let mut rnd = || {
                r ^= r << 13;
                r ^= r >> 17;
                r ^= r << 5;
                (r % 1000) as f32 / 1000.0
            };
            let mut boxes = Vec::new();
            for row in 0..2 {
                for word in 0..6 {
                    let cx = 100.0 + word as f32 * 330.0;
                    let cy = 100.0 + row as f32 * 100.0;
                    let id = (row * 10 + word) as f32;
                    boxes.push(tilted(cx, cy, 130.0, 104.0, 0.0, id));
                }
            }
            for m in 0..8 + (rnd() * 14.0) as u32 {
                let x = 60.0 + rnd() * 1800.0;
                boxes.push(tilted(x, 150.0, 10.0, 10.0, 0.0, (1000 + m) as f32));
            }
            let at = format!("seed {seed}");
            assert_word_order(&boxes, &paper(2480, 400), &expected, &at);
        }
    }

    #[test]
    fn large_box_beside_word_rows_keeps_their_rows() {
        // A drawing or photo box at the left, as tall as six rows of two
        // 250 px words standing to its right. Words carry `row * 10 + word`
        // as their score, the drawing 1000.
        let expected: Vec<u32> = (0..6)
            .flat_map(|row| (0..2).map(move |word| row * 10 + word))
            .collect();
        for (w, h) in [(800.0f32, 500.0f32), (1200.0, 600.0)] {
            let mut boxes = vec![tilted(100.0 + w / 2.0, 400.0, w, h, 0.0, 1000.0)];
            for row in 0..6 {
                for word in 0..2 {
                    let cx = 100.0 + w + 225.0 + word as f32 * 400.0;
                    let cy = 175.0 + row as f32 * 90.0;
                    let id = (row * 10 + word) as f32;
                    boxes.push(tilted(cx, cy, 250.0, 60.0, 0.0, id));
                }
            }
            let at = format!("drawing {w} x {h}");
            assert_word_order(&boxes, &paper(2480, 900), &expected, &at);
        }
    }

    #[test]
    fn stamp_beside_line_boxes_keeps_their_rows() {
        // A 700 x 450 px stamp at the left, five line boxes to its right
        // (one per row, 400-1300 px wide, starting at x 900-960, 55-80 px
        // tall, rows 90 px apart with up to 8 px of drift) and two full rows
        // below it. Lines carry their row as the score, the stamp 1000.
        let expected: Vec<u32> = (0..7).collect();
        for seed in 0..200u32 {
            let mut r = seed.wrapping_mul(2_654_435_761).wrapping_add(7);
            let mut rnd = || {
                r ^= r << 13;
                r ^= r >> 17;
                r ^= r << 5;
                (r % 1000) as f32 / 1000.0
            };
            let mut boxes = vec![tilted(400.0, 400.0, 700.0, 450.0, 0.0, 1000.0)];
            for row in 0..7 {
                let cy = 220.0 + row as f32 * 90.0 + (rnd() - 0.5) * 16.0;
                let h = 55.0 + rnd() * 25.0;
                let (left, w) = if row < 5 {
                    (900.0 + rnd() * 60.0, 400.0 + rnd() * 900.0)
                } else {
                    (60.0 + rnd() * 40.0, 2200.0)
                };
                boxes.push(tilted(left + w / 2.0, cy, w, h, 0.0, row as f32));
            }
            let at = format!("seed {seed}");
            assert_word_order(&boxes, &paper(2480, 1000), &expected, &at);
        }
    }

    #[test]
    fn mark_beside_a_stamp_joins_its_own_row() {
        // A comma-size mark after the fourth of five lines that stand to the
        // right of a stamp: the mark ends the fourth row, not the row the
        // stamp joins. Lines score `row * 10`, the mark 31, the stamp 1000.
        let mut boxes = vec![tilted(400.0, 400.0, 700.0, 450.0, 0.0, 1000.0)];
        for row in 0..5 {
            let cy = 220.0 + row as f32 * 90.0;
            boxes.push(tilted(1400.0, cy, 900.0, 70.0, 0.0, (row * 10) as f32));
        }
        boxes.push(tilted(2100.0, 500.0 + 20.0, 14.0, 16.0, 0.0, 31.0));
        assert_word_order(&boxes, &paper(2480, 900), &[0, 10, 20, 30, 31, 40], "mark");
    }

    /// Six rows of three 400 x 60 px words, 80 px apart, above four rows of
    /// three words of large writing starting at centre height 750. Words
    /// score `row * 10 + word` (large rows from 100). `large` gives the
    /// height and the drift down from the row centre of each large word
    /// from its row and word.
    fn notes_above_large_writing(
        spacing: f32,
        large: impl Fn(u32, u32) -> (f32, f32),
    ) -> (Vec<DetectedTextBox>, Vec<u32>) {
        let mut boxes = Vec::new();
        let mut expected = Vec::new();
        for row in 0..6u32 {
            for word in 0..3u32 {
                let cx = 300.0 + word as f32 * 500.0;
                let id = row * 10 + word;
                let cy = 150.0 + row as f32 * 80.0;
                boxes.push(tilted(cx, cy, 400.0, 60.0, 0.0, id as f32));
                expected.push(id);
            }
        }
        for row in 0..4u32 {
            for word in 0..3u32 {
                let cx = 300.0 + word as f32 * 500.0;
                let (h, drift) = large(row, word);
                let cy = 750.0 + row as f32 * spacing + drift;
                let id = 100 + row * 10 + word;
                boxes.push(tilted(cx, cy, 400.0, h, 0.0, id as f32));
                expected.push(id);
            }
        }
        (boxes, expected)
    }

    #[test]
    fn marks_between_touching_rows_of_large_writing_keep_their_rows() {
        // Large words of 150 px on rows 145 px apart: neighbouring rows
        // overlap by 5 px. A 14 x 16 px mark sits in each band where two
        // rows touch; it scores 1000 and up and joins either row.
        let (mut boxes, expected) = notes_above_large_writing(145.0, |_, _| (150.0, 0.0));
        for band in 0..3 {
            let cy = 750.0 + band as f32 * 145.0 + 72.0;
            boxes.push(tilted(560.0, cy, 14.0, 16.0, 0.0, 1000.0 + band as f32));
        }
        assert_word_order(&boxes, &paper(2000, 1400), &expected, "marks in bands");
    }

    #[test]
    fn commas_ending_rows_of_large_writing_keep_their_rows() {
        // Large words of 150 px on rows 140 px apart, each row ended by a
        // 14 x 20 px comma low on the row; the comma scores
        // `100 + row * 10 + 5` and must end its own row.
        let (mut boxes, _) = notes_above_large_writing(140.0, |_, _| (150.0, 0.0));
        for row in 0..4u32 {
            let cy = 750.0 + row as f32 * 140.0 + 70.0;
            let id = 100 + row * 10 + 5;
            boxes.push(tilted(1520.0, cy, 14.0, 20.0, 0.0, id as f32));
        }
        let mut expected: Vec<u32> = (0..6)
            .flat_map(|row| (0..3).map(move |word| row * 10 + word))
            .collect();
        for row in 0..4u32 {
            expected.extend([0, 1, 2, 5].map(|w| 100 + row * 10 + w));
        }
        assert_word_order(&boxes, &paper(2000, 1400), &expected, "commas");
    }

    #[test]
    fn strokes_between_rows_of_large_writing_keep_their_rows() {
        // Large words of 147-178 px, slanted up to 1.8 degrees, on rows
        // about 190 px apart, with two thin strokes of 41-72 px in each
        // band between rows (the tail of one letter, the top of another).
        // The strokes of a band share a row with each other and with words
        // of both rows. Strokes score 1000 and up.
        let (mut boxes, _) = notes_above_large_writing(190.0, |_, _| (150.0, 0.0));
        boxes.truncate(18);
        let large = [
            (305.0, 742.0, 413.0, 152.0, -1.23, 100.0),
            (776.0, 745.0, 419.0, 157.0, -0.75, 101.0),
            (1278.0, 753.0, 436.0, 147.0, -1.78, 102.0),
            (752.0, 831.0, 27.0, 51.0, 0.0, 1000.0),
            (1007.0, 859.0, 21.0, 62.0, 0.0, 1001.0),
            (326.0, 937.0, 416.0, 148.0, 1.63, 110.0),
            (774.0, 944.0, 439.0, 166.0, -0.31, 111.0),
            (1323.0, 938.0, 421.0, 178.0, -0.64, 112.0),
            (844.0, 1025.0, 18.0, 44.0, 0.0, 1002.0),
            (459.0, 1033.0, 22.0, 41.0, 0.0, 1003.0),
            (307.0, 1119.0, 381.0, 151.0, -1.76, 120.0),
            (810.0, 1128.0, 397.0, 178.0, 1.68, 121.0),
            (1310.0, 1133.0, 422.0, 176.0, 1.64, 122.0),
            (996.0, 1228.0, 11.0, 58.0, 0.0, 1004.0),
            (1298.0, 1211.0, 28.0, 72.0, 0.0, 1005.0),
            (280.0, 1318.0, 410.0, 157.0, -1.75, 130.0),
            (796.0, 1311.0, 381.0, 178.0, 1.02, 131.0),
            (1299.0, 1320.0, 405.0, 168.0, -0.33, 132.0),
        ];
        for (cx, cy, w, h, deg, id) in large {
            boxes.push(tilted(cx, cy, w, h, deg, id));
        }
        let expected: Vec<u32> = (0..6)
            .chain(10..14)
            .flat_map(|row| (0..3).map(move |word| row * 10 + word))
            .collect();
        assert_row_order(&boxes, &expected, "strokes in bands");
    }

    /// [`reading_order`] alone, in both input orders, on `boxes` taken as
    /// lines. Line merging would join a mark touching or near a large word
    /// into that word's box, which then carries the larger score.
    fn assert_row_order(boxes: &[DetectedTextBox], expected: &[u32], at: &str) {
        for input in [boxes.to_vec(), boxes.iter().rev().cloned().collect()] {
            let lines = input
                .into_iter()
                .map(|text_box| LineBox { text_box })
                .collect();
            let words: Vec<u32> = reading_order(lines)
                .iter()
                .map(|l| l.text_box.score as u32)
                .filter(|&id| id < 1000)
                .collect();
            assert_eq!(words, expected, "reading_order {at}");
        }
    }

    #[test]
    fn specks_between_rows_of_large_writing_keep_their_rows() {
        // Large words of 150-170 px with up to 5 px of drift on rows 150 px
        // apart, one 14 x 16 px speck anywhere along each band between
        // them, 200 seeds. Specks score 1000 and up.
        for seed in 0..200u32 {
            let mut r = seed.wrapping_mul(2_654_435_761).wrapping_add(11);
            let mut rnd = move || {
                r ^= r << 13;
                r ^= r >> 17;
                r ^= r << 5;
                (r % 1000) as f32 / 1000.0
            };
            let large: Vec<(f32, f32)> = (0..12)
                .map(|_| (150.0 + rnd() * 20.0, (rnd() - 0.5) * 10.0))
                .collect();
            let (mut boxes, expected) =
                notes_above_large_writing(150.0, |row, word| large[(row * 3 + word) as usize]);
            for band in 0..3 {
                let cy = 750.0 + band as f32 * 150.0 + 75.0 + (rnd() - 0.5) * 20.0;
                let cx = 200.0 + rnd() * 1200.0;
                boxes.push(tilted(cx, cy, 14.0, 16.0, 0.0, 1000.0 + band as f32));
            }
            assert_row_order(&boxes, &expected, &format!("seed {seed}"));
        }
    }

    #[test]
    fn heavy_round_letters_on_a_rule_keep_their_bottom_rows() {
        // Felt-tip "o" rings (radius 20 px, stroke 6 px) on a 3 px rule,
        // reaching 2 px below it, on a flat and on a 1° rule. Their
        // bottom stroke rows are long horizontal runs touching the rule.
        for deg in [0.0f32, 1.0] {
            let (w, h) = (2480u32, 260u32);
            let mut page = paper(w, h);
            let slope = deg.to_radians().tan();
            let rule_y = |x: u32| 120 + (x as f32 * slope) as u32;
            for x in 0..w {
                ink(&mut page, x, rule_y(x), x + 1, rule_y(x) + 3);
            }
            // An uneven rule edge: one extra row under the rule for 60 px.
            for x in 2000..2060 {
                ink(&mut page, x, rule_y(x) + 3, x + 1, rule_y(x) + 4);
            }
            let rule_only = page.clone();
            for i in 0..30u32 {
                let cx = 100 + i * 60;
                let cy = rule_y(cx) as f32 - 16.0;
                for y in (cy as u32 - 22)..(cy as u32 + 22) {
                    for x in (cx - 22)..(cx + 22) {
                        let d = ((x as f32 - cx as f32).powi(2) + (y as f32 - cy).powi(2)).sqrt();
                        if (14.0..=20.0).contains(&d) {
                            page.put_pixel(x, y, Luma([0]));
                        }
                    }
                }
            }
            let rule = rule_pixels(&page);
            let mut erased = 0;
            let mut rule_left = vec![0u32; w as usize];
            for y in 0..h {
                for x in 0..w {
                    let marked = rule[(y * w + x) as usize];
                    let on_rule = rule_only.get_pixel(x, y)[0] == 0;
                    if page.get_pixel(x, y)[0] == 0 && !on_rule && marked {
                        erased += 1;
                    }
                    if on_rule && !marked {
                        rule_left[x as usize] += 1;
                    }
                }
            }
            assert_eq!(erased, 0, "{deg}°: letter pixels erased");
            // Under a letter the step of a tilted rule is hidden: at most
            // one rule row stays there; a flat rule goes completely.
            let most = if deg == 0.0 { 0 } else { 1 };
            let worst = rule_left.iter().copied().max().unwrap_or(0);
            assert!(worst <= most, "{deg}°: {worst} rule rows left in a column");
        }
    }

    #[test]
    fn quarter_turned_digit_box_joins_its_line() {
        // A numbered list: each lone `1` comes from the detector as a tall
        // contour reported a quarter turn round (width 70 along 90°, height
        // 22), beside its 0° text box.
        let page = paper(1400, 600);
        let mut boxes = Vec::new();
        for (i, cy) in [200.0f32, 300.0, 400.0].into_iter().enumerate() {
            boxes.push(tilted(
                160.0,
                cy + 3.0,
                70.0,
                22.0,
                90.0,
                0.5 + i as f32 * 0.01,
            ));
            boxes.push(tilted(700.0, cy, 1000.0, 60.0, 0.0, 0.9));
        }
        let lines = page_lines(&boxes, &page);
        let found: Vec<OrientedRect> = lines.iter().map(|l| l.text_box.oriented_box).collect();
        assert_eq!(lines.len(), 3, "{found:?}");
        for (o, cy) in found.iter().zip([200.0f32, 300.0, 400.0]) {
            assert!(o.angle_radians.abs() < 1e-6, "{found:?}");
            assert!((o.cy - cy).abs() < 5.0, "{found:?}");
            let r = o.to_aabb();
            assert!(r.left <= 150 && r.right >= 1195, "{found:?}");
        }
        // Boxes on either side of the ±90° wrap are measured on one axis.
        let up = tilted(100.0, 100.0, 70.0, 22.0, 89.0, 0.9).oriented_box;
        let down = tilted(140.0, 100.0, 70.0, 22.0, -89.0, 0.9).oriented_box;
        let g = pair_geometry(&up, &down);
        assert!((g.along - 40.0).abs() < 2.0 && g.across.abs() < 2.0);
        assert!(g.overlap > 60.0 && g.gap < 20.0);
    }

    /// Writes a one-page PDF with `text` set in the TrueType font `font`.
    /// Turkish letters outside WinAnsi go through a `/Differences` table.
    fn font_line_pdf(font: &[u8], text: &str, size: f32) -> Vec<u8> {
        let diffs = [
            ('ş', 128u8, "scedilla"),
            ('ğ', 129, "gbreve"),
            ('ı', 130, "dotlessi"),
        ];
        let code = |c: char| -> u8 {
            diffs
                .iter()
                .find(|d| d.0 == c)
                .map(|d| d.1)
                .unwrap_or_else(|| u8::try_from(c as u32).expect("WinAnsi letter"))
        };
        let unicode_of = |b: u8| -> u32 {
            diffs
                .iter()
                .find(|d| d.1 == b)
                .map_or(b as u32, |d| d.0 as u32)
        };
        let face = mupdf::Font::from_bytes("Hand", font).expect("font");
        let widths: Vec<String> = (32u8..=255)
            .map(|b| {
                let gid = face.encode_character(unicode_of(b) as i32).unwrap_or(0);
                format!("{:.0}", face.advance_glyph(gid).unwrap_or(0.5) * 1000.0)
            })
            .collect();
        let hex: String = text.chars().map(|c| format!("{:02X}", code(c))).collect();
        let content = format!("BT /F1 {size} Tf 40 400 Td <{hex}> Tj ET");
        let differences: String = diffs.iter().map(|d| format!("{} /{} ", d.1, d.2)).collect();
        let objects = [
            "<< /Type /Catalog /Pages 2 0 R >>".to_string(),
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string(),
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] \
             /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>"
                .to_string(),
            format!(
                "<< /Type /Font /Subtype /TrueType /BaseFont /Hand /FirstChar 32 \
                 /LastChar 255 /Widths [{}] /FontDescriptor 6 0 R \
                 /Encoding << /BaseEncoding /WinAnsiEncoding /Differences [{differences}] >> >>",
                widths.join(" ")
            ),
            format!(
                "<< /Length {} >>\nstream\n{content}\nendstream",
                content.len()
            ),
            "<< /Type /FontDescriptor /FontName /Hand /Flags 32 /FontBBox [-200 -300 1200 1000] \
             /ItalicAngle 0 /Ascent 900 /Descent -250 /CapHeight 700 /StemV 80 \
             /FontFile2 7 0 R >>"
                .to_string(),
        ];
        let mut pdf = b"%PDF-1.4\n".to_vec();
        let mut offsets = Vec::new();
        for (i, body) in objects.iter().enumerate() {
            offsets.push(pdf.len());
            pdf.extend(format!("{} 0 obj\n{body}\nendobj\n", i + 1).bytes());
        }
        offsets.push(pdf.len());
        pdf.extend(format!("7 0 obj\n<< /Length {} >>\nstream\n", font.len()).bytes());
        pdf.extend(font);
        pdf.extend(b"\nendstream\nendobj\n");
        let xref = pdf.len();
        pdf.extend(format!("xref\n0 {}\n0000000000 65535 f \n", offsets.len() + 1).bytes());
        for o in &offsets {
            pdf.extend(format!("{o:010} 00000 n \n").bytes());
        }
        pdf.extend(
            format!(
                "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
                offsets.len() + 1
            )
            .bytes(),
        );
        pdf
    }

    fn iou(a: [f32; 4], b: [f32; 4]) -> f32 {
        let iw = (a[2].min(b[2]) - a[0].max(b[0])).max(0.0);
        let ih = (a[3].min(b[3]) - a[1].max(b[1])).max(0.0);
        let inter = iw * ih;
        let area = |r: [f32; 4]| (r[2] - r[0]) * (r[3] - r[1]);
        inter / (area(a) + area(b) - inter)
    }

    fn quad_bounds(q: &DocumentQuad) -> [f32; 4] {
        let pts = [q.top_left, q.top_right, q.bottom_right, q.bottom_left];
        [
            pts.iter().map(|p| p.x).fold(f32::MAX, f32::min),
            pts.iter().map(|p| p.y).fold(f32::MAX, f32::min),
            pts.iter().map(|p| p.x).fold(f32::MIN, f32::max),
            pts.iter().map(|p| p.y).fold(f32::MIN, f32::max),
        ]
    }

    /// Renders "Bugün sabah çarşıya gittik" in the handwriting-style font
    /// `OKUMAHANE_HTR_FONT` as a 300 dpi processed page, reads it with the
    /// Latin v5 models under `OKUMAHANE_OCR_MODELS`, and checks that at least
    /// three words come back, each box overlapping the font's own box of a
    /// source word with IoU ≥ 0.6.
    #[test]
    #[ignore = "needs local OCR models and a handwriting font"]
    fn recognizes_rendered_handwriting_font_line() {
        use mupdf::text_page::TextPageFlags;
        use mupdf::{Colorspace, Document, Matrix};

        let base = std::path::PathBuf::from(
            std::env::var("OKUMAHANE_OCR_MODELS").expect("OKUMAHANE_OCR_MODELS"),
        );
        let font = std::fs::read(std::env::var("OKUMAHANE_HTR_FONT").expect("OKUMAHANE_HTR_FONT"))
            .expect("read font");
        let path_of = |rel: &str| base.join(rel).to_string_lossy().into_owned();
        let models = LatinV5Models {
            detector_path: path_of("ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn"),
            recognizer_path: path_of("ppocr/PP-OCRv5/latin_PP-OCRv5_mobile_rec_infer_int8.mnn"),
            keys_path: path_of("ppocr/PP-OCRv5/latin_PP-OCRv5_keys.txt"),
        };
        let text = "Bugün sabah çarşıya gittik";
        let pdf_path = std::env::temp_dir().join(format!("htr-font-{}.pdf", std::process::id()));
        std::fs::write(&pdf_path, font_line_pdf(&font, text, 40.0)).unwrap();
        let doc = Document::open(pdf_path.to_str().unwrap()).expect("open pdf");
        let page = doc.load_page(0).expect("page");
        let scale = 3500.0 / 842.0;
        let mut truth: Vec<(String, [f32; 4])> = Vec::new();
        let text_page = page
            .to_text_page(TextPageFlags::ACCURATE_BBOXES)
            .expect("text page");
        for block in text_page.blocks() {
            for l in block.lines() {
                let mut current: Option<(String, [f32; 4])> = None;
                let mut cs: Vec<_> = l.chars().map(|c| (c.char(), c.quad())).collect();
                cs.push((Some(' '), cs[0].1.clone()));
                for (c, q) in cs {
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
        let source: Vec<&str> = truth.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(
            source,
            ["Bugün", "sabah", "çarşıya", "gittik"],
            "font maps the text"
        );
        let pixmap = page
            .to_pixmap(
                &Matrix::new_scale(scale, scale),
                &Colorspace::device_gray(),
                false,
                false,
            )
            .expect("render");
        let (pw, ph, stride) = (pixmap.width(), pixmap.height(), pixmap.stride() as usize);
        let gray = GrayImage::from_fn(pw, ph, |x, y| {
            Luma([pixmap.samples()[y as usize * stride + x as usize]])
        });
        drop(doc);
        let _ = std::fs::remove_file(&pdf_path);
        let png = write_png(&DynamicImage::ImageLuma8(gray));

        let page = recognize_handwriting_page(
            models,
            png.to_string_lossy().into_owned(),
            default_handwriting_options(),
            None,
            Vec::new(),
            CancelToken::new(),
        )
        .expect("recognize");
        let _ = std::fs::remove_file(&png);
        let words: Vec<&RecognizedWord> = page.lines.iter().flat_map(|l| &l.words).collect();
        let best: Vec<(&str, f32)> = words
            .iter()
            .map(|w| {
                truth
                    .iter()
                    .map(|(t, b)| (t.as_str(), iou(quad_bounds(&w.quad), *b)))
                    .max_by(|a, b| a.1.total_cmp(&b.1))
                    .unwrap()
            })
            .collect();
        for (w, (t, overlap)) in words.iter().zip(&best) {
            let truth_box = truth.iter().find(|(s, _)| s == t).map(|(_, b)| *b);
            eprintln!(
                "{:?} conf {:.2} {:?} box {:?} best {t:?} {truth_box:?} IoU {overlap:.2}",
                w.text,
                w.confidence,
                w.level,
                quad_bounds(&w.quad)
            );
        }
        for (w, (_, overlap)) in words.iter().zip(&best) {
            assert!(*overlap >= 0.6, "{:?} box IoU {overlap:.2}", w.text);
        }
        assert!(words.len() >= 3, "{} words", words.len());
        assert_eq!(page.recognizer_id, "handwriting-tr");
    }
}
