//! Cutting a long recognition strip into pieces the recognizer reads well.
//!
//! The cut search is a same-behaviour copy of `split_crop_on_whitespace_for_rec_width`
//! and its helpers from translator-ocr (`crates/translator-ocr/src/ppocr.rs`,
//! translator-rs revision 3f0c4d122c6cde8bf5dab99076d9264755166c6f), which is
//! private to that crate. Only the input type (an RGB strip instead of a
//! `DynamicImage` crop) and the result type differ.
//!
//! Copyright 2026 David
//!
//! Permission is hereby granted, free of charge, to any person obtaining a copy
//! of this software and associated documentation files (the "Software"), to
//! deal in the Software without restriction, including without limitation the
//! rights to use, copy, modify, merge, publish, distribute, sublicense, and/or
//! sell copies of the Software, and to permit persons to whom the Software is
//! furnished to do so, subject to the following conditions:
//!
//! The above copyright notice and this permission notice shall be included in
//! all copies or substantial portions of the Software.
//!
//! THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
//! IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
//! FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
//! AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
//! LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
//! FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS
//! IN THE SOFTWARE.

use image::{DynamicImage, GrayImage, RgbImage};

/// Height the recognizer resizes every strip to.
const REC_TARGET_HEIGHT: u32 = 48;

/// One piece of a strip: its pixels, the strip columns `[src_x0, src_x1)` it
/// was cut from, and the text that joins it to the piece before it (empty
/// for the first piece, a space after a whitespace cut).
#[derive(Debug, Clone)]
pub(crate) struct StripChunk {
    pub image: RgbImage,
    pub src_x0: u32,
    pub src_x1: u32,
    pub join_before: &'static str,
}

/// Pieces of `strip` whose recognizer width (after resizing to the 48 px
/// recognizer height) is at most `max_resized_width`, cut only in whitespace
/// valleys. A strip that fits, or that has no usable valley, comes back as
/// one piece; pieces then may still be wider than the limit.
pub(crate) fn split_strip_on_whitespace(
    strip: &RgbImage,
    max_resized_width: u32,
) -> Vec<StripChunk> {
    let (w, h) = strip.dimensions();
    let whole = || {
        vec![StripChunk {
            image: strip.clone(),
            src_x0: 0,
            src_x1: w,
            join_before: "",
        }]
    };
    if w == 0 || h == 0 || max_resized_width == 0 {
        return whole();
    }
    if resized_rec_width(w, h) <= max_resized_width {
        return whole();
    }
    let max_crop_width = ((max_resized_width as f32 * h as f32) / REC_TARGET_HEIGHT as f32)
        .floor()
        .max(1.0) as usize;
    if w as usize <= max_crop_width {
        return whole();
    }

    let gray = DynamicImage::ImageRgb8(strip.clone()).to_luma8();
    let valleys = whitespace_valleys(&gray);
    if valleys.is_empty() {
        return whole();
    }

    let mut cuts = Vec::new();
    collect_whitespace_cuts(0, w as usize, max_crop_width, &valleys, &mut cuts);
    cuts.sort_unstable();
    cuts.dedup();
    if cuts.is_empty() {
        return whole();
    }

    let piece = |x0: u32, x1: u32, first: bool| StripChunk {
        image: image::imageops::crop_imm(strip, x0, 0, x1 - x0, h).to_image(),
        src_x0: x0,
        src_x1: x1,
        join_before: if first { "" } else { " " },
    };
    let mut chunks = Vec::with_capacity(cuts.len() + 1);
    let mut prev_x = 0u32;
    let mut first = true;
    for cut in cuts {
        let x = (cut as u32).clamp(prev_x + 1, w.saturating_sub(1));
        chunks.push(piece(prev_x, x, first));
        first = false;
        prev_x = x;
    }
    if prev_x < w {
        chunks.push(piece(prev_x, w, first));
    }
    chunks
}

fn resized_rec_width(w: u32, h: u32) -> u32 {
    if w == 0 || h == 0 {
        return 0;
    }
    ((w as f32 * REC_TARGET_HEIGHT as f32) / h as f32).ceil() as u32
}

fn collect_whitespace_cuts(
    start: usize,
    end: usize,
    max_width: usize,
    valleys: &[(usize, usize)],
    cuts: &mut Vec<usize>,
) {
    let width = end.saturating_sub(start);
    if width <= max_width {
        return;
    }
    let min_piece = (max_width / 4).max(24).min(max_width.saturating_sub(1));
    if width < min_piece * 2 {
        return;
    }

    let target = if width <= max_width * 2 {
        start + width / 2
    } else {
        start + max_width
    };
    let search_limit = max_width / 2;
    let search_end = (target + search_limit).min(end.saturating_sub(min_piece));
    let search_start = (start + min_piece).max(target.saturating_sub(search_limit));

    let right = find_valley_cut(valleys, target, search_end, target, end);
    let left = find_valley_cut(valleys, search_start, target, target, end);
    let cut = match (right, left) {
        (Some(r), Some(l)) => {
            if r.abs_diff(target) <= l.abs_diff(target) {
                r
            } else {
                l
            }
        }
        (Some(r), None) => r,
        (None, Some(l)) => l,
        (None, None) => return,
    };
    if cut <= start + min_piece || cut + min_piece >= end {
        return;
    }
    cuts.push(cut);
    collect_whitespace_cuts(start, cut, max_width, valleys, cuts);
    collect_whitespace_cuts(cut, end, max_width, valleys, cuts);
}

fn find_valley_cut(
    valleys: &[(usize, usize)],
    lo: usize,
    hi: usize,
    target: usize,
    segment_end: usize,
) -> Option<usize> {
    let mut best = None;
    let mut best_dist = usize::MAX;
    for &(a, b) in valleys {
        if b <= lo || a >= hi {
            continue;
        }
        let cut = (a + b) / 2;
        if cut <= lo || cut >= hi || cut >= segment_end {
            continue;
        }
        let dist = cut.abs_diff(target);
        if dist < best_dist {
            best = Some(cut);
            best_dist = dist;
        }
    }
    best
}

fn whitespace_valleys(gray: &GrayImage) -> Vec<(usize, usize)> {
    let (w, h) = gray.dimensions();
    if w == 0 || h == 0 {
        return Vec::new();
    }
    let mut hist = [0usize; 256];
    for pixel in gray.pixels() {
        hist[pixel[0] as usize] += 1;
    }
    let total = (w * h) as usize;
    let p10 = percentile_from_hist(&hist, total, 10);
    let bg = percentile_from_hist(&hist, total, 50);
    let p90 = percentile_from_hist(&hist, total, 90);
    let contrast = p90.saturating_sub(p10).max(p10.saturating_sub(p90));
    if contrast < 18 {
        return Vec::new();
    }
    let threshold = (contrast / 4).max(12);
    let mut ink = vec![0u16; w as usize];
    for x in 0..w {
        let mut count = 0u16;
        for y in 0..h {
            let v = gray.get_pixel(x, y)[0];
            if v.abs_diff(bg) >= threshold {
                count += 1;
            }
        }
        ink[x as usize] = count;
    }

    let max_ink = ((h as f32) * 0.04).ceil().max(1.0) as u16;
    let min_space_w = ((h as f32) * 0.22).ceil().max(2.0) as usize;
    let mut valleys = Vec::new();
    let mut start = None;
    for x in 0..ink.len() {
        let a = x.saturating_sub(1);
        let b = (x + 2).min(ink.len());
        let smoothed = ink[a..b].iter().copied().map(u32::from).sum::<u32>() / (b - a) as u32;
        if smoothed <= u32::from(max_ink) {
            start.get_or_insert(x);
        } else if let Some(s) = start.take()
            && x.saturating_sub(s) >= min_space_w
        {
            valleys.push((s, x));
        }
    }
    if let Some(s) = start
        && ink.len().saturating_sub(s) >= min_space_w
    {
        valleys.push((s, ink.len()));
    }
    valleys
}

fn percentile_from_hist(hist: &[usize; 256], total: usize, percentile: usize) -> u8 {
    let target = total.saturating_mul(percentile).div_ceil(100);
    let mut seen = 0usize;
    for (value, count) in hist.iter().enumerate() {
        seen += count;
        if seen >= target {
            return value as u8;
        }
    }
    255
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use image::Rgb;

    /// A 3000 × 48 px strip with one word per entry of `widths`: 8 px letter
    /// strokes 6 px apart, words 40 px apart, starting 20 px from the left.
    pub(crate) fn word_strip(widths: &[u32]) -> RgbImage {
        let mut strip = RgbImage::from_pixel(3000, 48, Rgb([250, 250, 250]));
        let mut x0 = 20;
        for &width in widths {
            let mut x = x0;
            while x + 8 <= x0 + width {
                for dx in 0..8 {
                    for y in 10..38 {
                        strip.put_pixel(x + dx, y, Rgb([20, 20, 20]));
                    }
                }
                x += 14;
            }
            x0 += width + 40;
        }
        strip
    }

    /// Five words of uneven width on a 3000 px strip (four spaces).
    pub(crate) const UNEVEN_WORDS: [u32; 5] = [520, 610, 480, 590, 540];

    fn ink_column(strip: &RgbImage, x: u32) -> bool {
        (0..strip.height()).any(|y| strip.get_pixel(x, y)[0] < 128)
    }

    fn ranges(chunks: &[StripChunk]) -> Vec<(u32, u32, &'static str)> {
        chunks
            .iter()
            .map(|c| (c.src_x0, c.src_x1, c.join_before))
            .collect()
    }

    #[test]
    fn split_matches_production_behaviour() {
        let strip = word_strip(&UNEVEN_WORDS);
        let chunks = split_strip_on_whitespace(&strip, 960);
        // Output of translator-ocr's `split_crop_on_whitespace_for_rec_width`
        // for the same strip and limit.
        assert_eq!(
            ranges(&chunks),
            [
                (0, 556, ""),
                (556, 1210, " "),
                (1210, 1725, " "),
                (1725, 2356, " "),
                (2356, 3000, " "),
            ]
        );
        for c in &chunks {
            assert!(resized_rec_width(c.image.width(), c.image.height()) <= 960);
            assert_eq!(c.image.width(), c.src_x1 - c.src_x0);
            if c.src_x0 > 0 {
                assert!(!ink_column(&strip, c.src_x0), "cut at {}", c.src_x0);
                assert!(!ink_column(&strip, c.src_x0 - 1), "cut at {}", c.src_x0);
            }
        }
        assert_eq!(chunks[0].src_x0, 0);
        assert_eq!(chunks.last().unwrap().src_x1, 3000);
        for pair in chunks.windows(2) {
            assert_eq!(pair[0].src_x1, pair[1].src_x0);
        }
    }

    #[test]
    fn valley_centred_on_the_search_target_is_skipped_as_in_production() {
        // Five equal words: the valley between words 3 and 4 is centred
        // exactly on the target of the second split, which the search
        // excludes on both sides, so one piece stays 1200 px wide. Same
        // output as translator-ocr for this strip.
        let chunks = split_strip_on_whitespace(&word_strip(&[560; 5]), 960);
        assert_eq!(
            ranges(&chunks),
            [
                (0, 597, ""),
                (597, 1197, " "),
                (1197, 2397, " "),
                (2397, 3000, " "),
            ]
        );
    }

    #[test]
    fn short_or_blank_strip_stays_whole() {
        let short = RgbImage::from_pixel(900, 48, Rgb([255, 255, 255]));
        let chunks = split_strip_on_whitespace(&short, 960);
        assert_eq!(chunks.len(), 1);
        assert_eq!((chunks[0].src_x0, chunks[0].src_x1), (0, 900));
        let blank = RgbImage::from_pixel(3000, 48, Rgb([255, 255, 255]));
        assert_eq!(split_strip_on_whitespace(&blank, 960).len(), 1);
    }
}
