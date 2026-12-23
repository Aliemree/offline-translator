//! Synthetic phone photos of printed pages with known page corners.
//!
//! A clean page is a MuPDF render of a generated PDF with Turkish text. It is
//! placed on a textured background under a random perspective, then lit,
//! occluded, blurred, noised and JPEG-compressed the way a hand-held phone
//! photo is. The page's flat corners in photo pixels are the ground truth.
//! Every photo is a pure function of its seed, so evaluation runs repeat
//! exactly. Nothing here reads personal documents or the network.
//!
//! Ground-truth corners use the page warp's pixel-index coordinates: the
//! centre of pixel `(x, y)` is at `(x, y)`.

use std::io::Cursor;

use image::codecs::jpeg::JpegEncoder;
use image::{GrayImage, ImageFormat, Luma, RgbImage};
use mupdf::{Colorspace, Document, Matrix};
use translator::doc_align::{DocumentPoint, DocumentQuad};

use crate::test_pdf::{TestPage, write_test_pdf};

/// Scene family of a synthetic photo. The seed picks one of the eight
/// families in `ROTATION` round-robin, so any run of eight consecutive seeds
/// covers each of them once; `TightFrame` photos are requested explicitly
/// with `synth_scan_photo_as`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum SynthCategory {
    /// Page on a wooden table with grain and straight plank seams.
    Wood,
    /// White page on a near-white table: low page-to-background contrast.
    WhiteTable,
    /// Desk with books, pens, notes and a mug under and over the page.
    Clutter,
    /// A hand holds the page; the thumb covers part of one edge.
    Hand,
    /// One or two page corners lie outside the photo.
    Partial,
    /// Curled-up corners and slightly bowed edges.
    Curled,
    /// An open book: two pages with a dark gutter, truth is the outer spread.
    BookSpread,
    /// Strong in-plane rotation.
    Rotated,
    /// The page fills the frame: every page side lies at or beyond the photo
    /// border, and the page carries a ruled table, a boxed note or a figure
    /// covering a fifth or more of the photo.
    TightFrame,
}

impl SynthCategory {
    /// Families picked by `of_seed`.
    pub const ROTATION: [SynthCategory; 8] = [
        SynthCategory::Wood,
        SynthCategory::WhiteTable,
        SynthCategory::Clutter,
        SynthCategory::Hand,
        SynthCategory::Partial,
        SynthCategory::Curled,
        SynthCategory::BookSpread,
        SynthCategory::Rotated,
    ];

    /// Every family, for reports.
    pub const ALL: [SynthCategory; 9] = [
        SynthCategory::Wood,
        SynthCategory::WhiteTable,
        SynthCategory::Clutter,
        SynthCategory::Hand,
        SynthCategory::Partial,
        SynthCategory::Curled,
        SynthCategory::BookSpread,
        SynthCategory::Rotated,
        SynthCategory::TightFrame,
    ];

    pub fn of_seed(seed: u64) -> Self {
        Self::ROTATION[(seed % Self::ROTATION.len() as u64) as usize]
    }

    pub fn name(self) -> &'static str {
        match self {
            SynthCategory::Wood => "wood",
            SynthCategory::WhiteTable => "white_table",
            SynthCategory::Clutter => "clutter",
            SynthCategory::Hand => "hand",
            SynthCategory::Partial => "partial",
            SynthCategory::Curled => "curled",
            SynthCategory::BookSpread => "book_spread",
            SynthCategory::Rotated => "rotated",
            SynthCategory::TightFrame => "tight_frame",
        }
    }

    /// Small photo size for fast detector tests: portrait for single pages,
    /// landscape for an open book. Detection runs on a copy of at most
    /// 1024 px either way.
    pub fn photo_dims(self) -> (u32, u32) {
        match self {
            SynthCategory::BookSpread => (1600, 1200),
            _ => (1200, 1600),
        }
    }

    /// Phone-camera size after the app's 4000 px cap: what page processing
    /// sees in practice.
    pub fn phone_dims(self) -> (u32, u32) {
        match self {
            SynthCategory::BookSpread => (4000, 3000),
            _ => (3000, 4000),
        }
    }

    /// True when the page lies flat and nothing covers or cuts off its
    /// content, so the processed page can be compared pixel by pixel with
    /// the clean render.
    pub fn flat_and_whole(self) -> bool {
        matches!(
            self,
            SynthCategory::Wood
                | SynthCategory::WhiteTable
                | SynthCategory::Clutter
                | SynthCategory::Rotated
        )
    }
}

pub struct SynthPhoto {
    pub rgb: RgbImage,
    /// Flat page corners in photo pixels: the clean render's top-left,
    /// top-right, bottom-right and bottom-left. Corners may lie outside the
    /// photo.
    pub truth: DocumentQuad,
    /// The page as printed, 8-bit gray, before any photo effect.
    pub clean: GrayImage,
    pub category: SynthCategory,
    /// Printed text in reading order, one line per printed line.
    pub text: String,
    /// True when a soft cast shadow darkens part of the scene.
    pub shadowed: bool,
}

/// Generates the photo for `seed` at `w × h` pixels, in the family the seed
/// selects.
pub fn synth_scan_photo(seed: u64, w: u32, h: u32) -> SynthPhoto {
    synth_scan_photo_as(SynthCategory::of_seed(seed), seed, w, h)
}

/// Generates the photo for `seed` at `w × h` pixels in `category`.
pub fn synth_scan_photo_as(category: SynthCategory, seed: u64, w: u32, h: u32) -> SynthPhoto {
    let mut rng = Rng::new(seed ^ 0x5CA9_0000_0000_0001);
    let (wf, hf) = (w as f32, h as f32);

    // Page geometry in the photo.
    let spread = category == SynthCategory::BookSpread;
    let page_aspect = if spread {
        2.0 * rng.range(0.62, 0.70)
    } else if rng.chance(0.6) {
        595.0 / 842.0
    } else {
        rng.range(0.62, 0.68)
    };
    let tight = category == SynthCategory::TightFrame;
    let corners = if tight {
        place_tight_page(&mut rng, wf, hf, page_aspect)
    } else {
        place_page(&mut rng, category, wf, hf, page_aspect)
    };
    // Geometry below is continuous (pixel (x, y) covers [x, x + 1)); the
    // truth is reported in pixel-index coordinates.
    let truth = DocumentQuad::from_corners(corners.map(|(x, y)| DocumentPoint {
        x: x - 0.5,
        y: y - 0.5,
    }));

    // Clean page rendered at roughly the size it covers in the photo.
    let side = |a: (f32, f32), b: (f32, f32)| ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt();
    let projected_h = side(corners[0], corners[3]).max(side(corners[1], corners[2]));
    let clean_h = projected_h.clamp(500.0, 3600.0).round() as u32;
    let (mut clean, text) = render_clean(&mut rng, clean_h, page_aspect, spread);
    if tight {
        add_page_structures(&mut rng, &mut clean);
    }
    let (cw, ch) = (clean.width() as f32, clean.height() as f32);

    let to_page = homography(
        corners.map(|(x, y)| (x as f64, y as f64)),
        [
            (0.0, 0.0),
            (cw as f64, 0.0),
            (cw as f64, ch as f64),
            (0.0, ch as f64),
        ],
    );

    let scene = Scene::new(&mut rng, category, wf, hf, &corners, cw, ch);
    let light = Lighting::new(&mut rng, wf, hf);
    let shadowed = light.shadow.is_some();

    // Band around the flat outline, in clean pixels, where a pixel may be
    // partly covered: two pixels plus the largest bow displacement.
    let edge_band = 2.0 + scene.bow * ch;
    let mut buf = vec![0f32; (w * h * 3) as usize];
    const SUB: [(f32, f32); 4] = [(0.25, 0.25), (0.75, 0.25), (0.25, 0.75), (0.75, 0.75)];
    for y in 0..h {
        for x in 0..w {
            let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
            // Pixels well inside or well outside the page take one sample;
            // pixels near its outline are supersampled 2 × 2.
            let (u, v) = apply(&to_page, px as f64, py as f64);
            let (u, v) = (u as f32, v as f32);
            let outside = (-u).max(u - cw).max(-v).max(v - ch);
            let near_edge = outside.abs() < edge_band;
            let background = || {
                let mut bg = scene.background(px, py);
                if let Some(drop) = &scene.drop_shadow {
                    // The page lifts slightly off the table and casts a
                    // soft shadow offset away from the light.
                    let (u, v) = apply(&to_page, (px - drop.dx) as f64, (py - drop.dy) as f64);
                    let (u, v) = (u as f32, v as f32);
                    let outside = (-u).max(u - cw).max(-v).max(v - ch);
                    let cover = smoothstep(drop.feather, -drop.feather, outside);
                    bg = bg.map(|c| c * (1.0 - drop.strength * cover));
                }
                bg
            };
            let acc = if near_edge {
                let bg = background();
                let mut acc = [0f32; 3];
                for (sx, sy) in SUB {
                    let (u, v) = apply(&to_page, (x as f32 + sx) as f64, (y as f32 + sy) as f64);
                    let c = scene.page_color(&clean, u as f32, v as f32).unwrap_or(bg);
                    for k in 0..3 {
                        acc[k] += c[k] * 0.25;
                    }
                }
                acc
            } else {
                scene.page_color(&clean, u, v).unwrap_or_else(background)
            };
            let c = scene.overlay(px, py, acc);
            let l = light.at(px, py);
            let i = ((y * w + x) * 3) as usize;
            for k in 0..3 {
                buf[i + k] = c[k] * l * light.tint[k];
            }
        }
    }

    // Sensor noise grows in low light.
    let sigma = 1.5 + 6.0 * (1.0 - light.gain).max(0.0);
    let mut bytes = Vec::with_capacity(buf.len());
    for v in &buf {
        bytes.push((v + rng.normal() * sigma).round().clamp(0.0, 255.0) as u8);
    }
    let mut rgb = RgbImage::from_raw(w, h, bytes).expect("buffer matches size");
    let blur = rng.range(0.4, 1.6);
    rgb = image::imageops::blur(&rgb, blur);
    let rgb = jpeg_round_trip(&rgb, 80);

    SynthPhoto {
        rgb,
        truth,
        clean,
        category,
        text,
        shadowed,
    }
}

/// F-measure of the ink pixels of `processed` against the clean page
/// thresholded at mid-grey. The clean page is resampled to the processed
/// page's size; both are binarized at 128.
pub fn f_measure(clean: &GrayImage, processed: &GrayImage) -> f64 {
    let (w, h) = processed.dimensions();
    let truth = image::imageops::resize(clean, w, h, image::imageops::FilterType::Triangle);
    let (mut tp, mut fp, mut fneg) = (0u64, 0u64, 0u64);
    for (t, p) in truth.as_raw().iter().zip(processed.as_raw()) {
        match (*t < 128, *p < 128) {
            (true, true) => tp += 1,
            (false, true) => fp += 1,
            (true, false) => fneg += 1,
            _ => {}
        }
    }
    if tp == 0 {
        return 0.0;
    }
    let precision = tp as f64 / (tp + fp) as f64;
    let recall = tp as f64 / (tp + fneg) as f64;
    2.0 * precision * recall / (precision + recall)
}

/// Character error rate: edit distance between `found` and `truth` divided
/// by the length of `truth`, both with whitespace removed and lowercased.
pub fn char_error_rate(truth: &str, found: &str) -> f64 {
    let norm = |s: &str| -> Vec<char> {
        s.chars()
            .filter(|c| !c.is_whitespace())
            .flat_map(char::to_lowercase)
            .collect()
    };
    let (t, f) = (norm(truth), norm(found));
    if t.is_empty() {
        return if f.is_empty() { 0.0 } else { 1.0 };
    }
    let mut prev: Vec<usize> = (0..=f.len()).collect();
    let mut cur = vec![0usize; f.len() + 1];
    for (i, tc) in t.iter().enumerate() {
        cur[0] = i + 1;
        for (j, fc) in f.iter().enumerate() {
            let sub = prev[j] + usize::from(tc != fc);
            cur[j + 1] = sub.min(prev[j + 1] + 1).min(cur[j] + 1);
        }
        std::mem::swap(&mut prev, &mut cur);
    }
    prev[f.len()] as f64 / t.len() as f64
}

/// Largest distance between corresponding corners of `truth` and `found`,
/// in pixels. The detector orders corners by their position in the photo,
/// not by the page's reading direction, so the best of the four cyclic
/// pairings is used; orientation is chosen separately by the user.
pub fn corner_error(truth: &DocumentQuad, found: &DocumentQuad) -> f32 {
    let t = truth.corners();
    let f = found.corners();
    (0..4)
        .map(|shift| {
            (0..4)
                .map(|i| {
                    let a = t[i];
                    let b = f[(i + shift) % 4];
                    ((a.x - b.x).powi(2) + (a.y - b.y).powi(2)).sqrt()
                })
                .fold(0f32, f32::max)
        })
        .fold(f32::INFINITY, f32::min)
}

/// Share of the page part visible in a `w × h` photo that lies inside
/// `found`, sampled on a 200 × 200 grid of pixel centres. 1.0 means the
/// detected quad loses nothing of the page that the photo shows.
pub fn kept_fraction(truth: &DocumentQuad, found: &DocumentQuad, w: u32, h: u32) -> f32 {
    let inside = |q: &DocumentQuad, x: f32, y: f32| {
        let c = q.corners();
        let mut sign = 0.0f32;
        for k in 0..4 {
            let (a, b) = (c[k], c[(k + 1) % 4]);
            let cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x);
            if cross != 0.0 {
                if sign != 0.0 && cross.signum() != sign {
                    return false;
                }
                sign = cross.signum();
            }
        }
        true
    };
    let (mut visible, mut kept) = (0u32, 0u32);
    for j in 0..200 {
        for i in 0..200 {
            let x = (i as f32 + 0.5) / 200.0 * w as f32 - 0.5;
            let y = (j as f32 + 0.5) / 200.0 * h as f32 - 0.5;
            if inside(truth, x, y) {
                visible += 1;
                kept += inside(found, x, y) as u32;
            }
        }
    }
    if visible == 0 {
        return 1.0;
    }
    kept as f32 / visible as f32
}

// ---------------------------------------------------------------------------
// Page placement

fn place_page(
    rng: &mut Rng,
    category: SynthCategory,
    w: f32,
    h: f32,
    aspect: f32,
) -> [(f32, f32); 4] {
    let partial = category == SynthCategory::Partial;
    let rotation = match category {
        SynthCategory::Rotated => rng.sign() * rng.range(12.0, 35.0),
        _ => rng.range(-7.0, 7.0),
    }
    .to_radians();
    let mut area = if partial {
        rng.range(0.45, 0.70)
    } else {
        rng.range(0.30, 0.62)
    };
    loop {
        let ph = (area * w * h / aspect).sqrt();
        let pw = aspect * ph;
        let (c, s) = (rotation.cos(), rotation.sin());
        let keystone = rng.range(0.0, 0.08) * pw;
        let jitter = rng.range(0.01, 0.05) * pw.min(ph);
        let local = [
            (-pw / 2.0 + keystone, -ph / 2.0),
            (pw / 2.0 - keystone, -ph / 2.0),
            (pw / 2.0, ph / 2.0),
            (-pw / 2.0, ph / 2.0),
        ];
        let rel: Vec<(f32, f32)> = local
            .iter()
            .map(|&(lx, ly)| {
                let lx = lx + rng.range(-jitter, jitter);
                let ly = ly + rng.range(-jitter, jitter);
                (lx * c - ly * s, lx * s + ly * c)
            })
            .collect();
        let min_x = rel.iter().map(|p| p.0).fold(f32::INFINITY, f32::min);
        let max_x = rel.iter().map(|p| p.0).fold(f32::NEG_INFINITY, f32::max);
        let min_y = rel.iter().map(|p| p.1).fold(f32::INFINITY, f32::min);
        let max_y = rel.iter().map(|p| p.1).fold(f32::NEG_INFINITY, f32::max);
        let margin = 0.025 * w.min(h);
        let fits = max_x - min_x <= w - 2.0 * margin && max_y - min_y <= h - 2.0 * margin;
        if !fits && !partial {
            area *= 0.9;
            continue;
        }
        let (cx, cy) = if partial {
            match partial_center(rng, &rel, w, h) {
                Some(c) => c,
                None => {
                    area *= 0.9;
                    continue;
                }
            }
        } else {
            (
                rng.range(margin - min_x, w - margin - max_x),
                rng.range(margin - min_y, h - margin - max_y),
            )
        };
        let mut out = [(0f32, 0f32); 4];
        for (o, r) in out.iter_mut().zip(&rel) {
            *o = (cx + r.0, cy + r.1);
        }
        return out;
    }
}

/// Corners of a page that fills the frame: the page is a little wider than
/// the photo, slightly rotated and keystoned, and every photo corner lies
/// inside the page at least 0.3 % of the frame from its outline, so no page
/// side is visible.
fn place_tight_page(rng: &mut Rng, w: f32, h: f32, aspect: f32) -> [(f32, f32); 4] {
    let rotation = rng.range(-2.5, 2.5).to_radians();
    let keystone = rng.range(0.0, 0.03);
    let overflow = rng.range(1.005, 1.08);
    let mut pw = (w * overflow).max(h * overflow * aspect);
    let (c, s) = (rotation.cos(), rotation.sin());
    let margin = 0.003 * w.min(h);
    let frame = [(0.0, 0.0), (w, 0.0), (w, h), (0.0, h)];
    loop {
        let ph = pw / aspect;
        let kx = keystone * pw;
        let local = [
            (-pw / 2.0 + kx, -ph / 2.0),
            (pw / 2.0 - kx, -ph / 2.0),
            (pw / 2.0, ph / 2.0),
            (-pw / 2.0, ph / 2.0),
        ];
        let rel = local.map(|(lx, ly)| (lx * c - ly * s, lx * s + ly * c));
        for _ in 0..50 {
            let cx = w / 2.0 + rng.range(-0.04, 0.04) * w;
            let cy = h / 2.0 + rng.range(-0.04, 0.04) * h;
            let pts = rel.map(|r| (cx + r.0, cy + r.1));
            if frame.iter().all(|&p| inside_by(&pts, p, margin)) {
                return pts;
            }
        }
        pw *= 1.02;
    }
}

/// True when `p` lies inside the convex polygon `poly` at least `margin`
/// from every side.
fn inside_by(poly: &[(f32, f32); 4], p: (f32, f32), margin: f32) -> bool {
    let cx = poly.iter().map(|q| q.0).sum::<f32>() / 4.0;
    let cy = poly.iter().map(|q| q.1).sum::<f32>() / 4.0;
    (0..4).all(|k| {
        let (a, b) = (poly[k], poly[(k + 1) % 4]);
        let len = ((b.0 - a.0).powi(2) + (b.1 - a.1).powi(2)).sqrt();
        let dist = |q: (f32, f32)| ((b.0 - a.0) * (q.1 - a.1) - (b.1 - a.1) * (q.0 - a.0)) / len;
        dist(p) * dist((cx, cy)).signum() >= margin
    })
}

/// Draws one or two large page structures over the clean render: a ruled
/// table with grid lines and cell entries, a box drawn around running text,
/// or a halftone-like figure. Each covers 22–45 % of the page, so it is a
/// strong rectangle well above the detector's minimum page area.
fn add_page_structures(rng: &mut Rng, clean: &mut GrayImage) {
    let (cw, ch) = (clean.width() as f32, clean.height() as f32);
    let count = if rng.chance(0.3) { 2 } else { 1 };
    let line = (0.003 * ch).max(1.5);
    for _ in 0..count {
        let area = rng.range(0.22, 0.45);
        let bw = rng.range(0.55, 0.85) * cw;
        let bh = (area * cw * ch / bw).min(0.8 * ch);
        let x0 = rng.range(0.05 * cw, (0.95 * cw - bw).max(0.05 * cw));
        let y0 = rng.range(0.05 * ch, (0.95 * ch - bh).max(0.05 * ch));
        let (x1, y1) = (x0 + bw, y0 + bh);
        match rng.below(3) {
            0 => {
                // Ruled table: blank cells, grid lines, short entries.
                fill_rect(clean, x0, y0, x1, y1, 255);
                let cols = 2 + rng.below(3) as usize;
                let row_h = rng.range(0.035, 0.06) * ch;
                let rows = ((bh / row_h) as usize).max(2);
                for r in 1..rows {
                    let y = y0 + r as f32 * bh / rows as f32;
                    fill_rect(clean, x0, y, x1, y + 0.6 * line, 40);
                }
                for c in 1..cols {
                    let x = x0 + c as f32 * bw / cols as f32;
                    fill_rect(clean, x, y0, x + 0.6 * line, y1, 40);
                }
                let (cell_w, cell_h) = (bw / cols as f32, bh / rows as f32);
                for r in 0..rows {
                    for c in 0..cols {
                        let ex = x0 + c as f32 * cell_w + 0.15 * cell_w;
                        let ey = y0 + r as f32 * cell_h + 0.35 * cell_h;
                        let len = rng.range(0.3, 0.7) * cell_w;
                        fill_rect(clean, ex, ey, ex + len, ey + 0.3 * cell_h, 60);
                    }
                }
                draw_box(clean, (x0, y0, x1, y1), line);
            }
            1 => {
                // A box drawn around the running text.
                draw_box(clean, (x0, y0, x1, y1), line);
            }
            _ => {
                // Figure: smooth mid-tone shading with fine texture.
                let (fx, fy) = (rng.range(0.004, 0.012), rng.range(0.004, 0.012));
                let (xa, xb) = (x0 as u32, (x1 as u32).min(cw as u32));
                let (ya, yb) = (y0 as u32, (y1 as u32).min(ch as u32));
                for y in ya..yb {
                    for x in xa..xb {
                        let v = 120.0
                            + 55.0 * ((x as f32 * fx).sin() * (y as f32 * fy).cos())
                            + 15.0 * ((x as f32 * 0.21).sin() * (y as f32 * 0.17).sin());
                        clean.put_pixel(x, y, Luma([v.clamp(0.0, 255.0) as u8]));
                    }
                }
                if rng.chance(0.5) {
                    draw_box(clean, (x0, y0, x1, y1), line);
                }
            }
        }
    }
}

/// Centre for a page that leaves the frame with one or two corners while
/// every side stays at least 40 % visible, so all four corners can still be
/// found by extending the visible sides.
fn partial_center(rng: &mut Rng, rel: &[(f32, f32)], w: f32, h: f32) -> Option<(f32, f32)> {
    let inside = |x: f32, y: f32| (0.0..w).contains(&x) && (0.0..h).contains(&y);
    for _ in 0..200 {
        let cx = rng.range(-0.1 * w, 1.1 * w);
        let cy = rng.range(-0.1 * h, 1.1 * h);
        let pts: Vec<(f32, f32)> = rel.iter().map(|r| (cx + r.0, cy + r.1)).collect();
        let outside: Vec<usize> = (0..4).filter(|&k| !inside(pts[k].0, pts[k].1)).collect();
        if outside.is_empty() || outside.len() > 2 {
            continue;
        }
        // The outside corner must be clearly outside: 2–12 % of the frame.
        let far = outside.iter().all(|&k| {
            let (x, y) = pts[k];
            let dx = (-x).max(x - w).max(0.0) / w;
            let dy = (-y).max(y - h).max(0.0) / h;
            let d = dx.max(dy);
            (0.02..=0.12).contains(&d)
        });
        let sides_visible = (0..4).all(|k| {
            let (a, b) = (pts[k], pts[(k + 1) % 4]);
            let seen = (0..50)
                .filter(|&i| {
                    let t = (i as f32 + 0.5) / 50.0;
                    inside(a.0 + t * (b.0 - a.0), a.1 + t * (b.1 - a.1))
                })
                .count();
            seen >= 20
        });
        if far && sides_visible {
            return Some((cx, cy));
        }
    }
    None
}

// ---------------------------------------------------------------------------
// Clean page

fn fill_rect(img: &mut GrayImage, xa: f32, ya: f32, xb: f32, yb: f32, v: u8) {
    let (w, h) = (img.width() as f32, img.height() as f32);
    let (xa, xb) = (xa.clamp(0.0, w) as u32, xb.clamp(0.0, w) as u32);
    let (ya, yb) = (ya.clamp(0.0, h) as u32, yb.clamp(0.0, h) as u32);
    for y in ya..yb {
        for x in xa..xb {
            img.put_pixel(x, y, Luma([v]));
        }
    }
}

/// Dark rectangle outline `line` pixels wide.
fn draw_box(img: &mut GrayImage, (x0, y0, x1, y1): (f32, f32, f32, f32), line: f32) {
    fill_rect(img, x0, y0, x1, y0 + line, 20);
    fill_rect(img, x0, y1 - line, x1, y1, 20);
    fill_rect(img, x0, y0, x0 + line, y1, 20);
    fill_rect(img, x1 - line, y0, x1, y1, 20);
}

const SENTENCES: [&str; 16] = [
    "Kışın ilk karı düştüğünde köyün çocukları tepeye koşar, kızaklarını çekerdi.",
    "Eski kitapçının raflarında tozlu ciltler, sararmış haritalar ve mektuplar vardı.",
    "Gemi limana yaklaşırken martılar direklerin çevresinde dönüp duruyordu.",
    "Sabah olunca öğretmen tahtaya büyük harflerle yazdı ve sınıf sustu.",
    "Akşam yemeğinden sonra dedem eski bir türkü söyler, herkes ona eşlik ederdi.",
    "Şehrin dar sokaklarında yürürken taş duvarların serinliği insanı rahatlatır.",
    "Bu bölümde ölçümlerin nasıl yapıldığı ve sonuçların nasıl yorumlandığı anlatılır.",
    "Değirmenin çarkı ağır ağır döner, su kanalın içinden köpüklenerek akardı.",
    "Yolcular istasyonda bekliyor, tren gecikmeli olarak perona giriyordu.",
    "Bahçedeki incir ağacının gölgesinde oturup kitap okumayı çok severdi.",
    "Kütüphanenin okuma salonu sabahın erken saatlerinde neredeyse boştu.",
    "Rüzgar şiddetlenince balıkçılar teknelerini kıyıya çekip ağlarını topladılar.",
    "Yazar bu romanında küçük bir kasabanın değişen hayatını ayrıntılarıyla işler.",
    "Gece yarısı saat kulesinin çanları on iki kez çaldı ve meydan boşaldı.",
    "Pazar yerinde satıcılar sebze ve meyvelerini özenle tezgahlara dizmişti.",
    "Çocuklar ırmağın kıyısında taşları suya atıp halkaların büyümesini izlediler.",
];

const TITLES: [&str; 4] = [
    "Birinci Bölüm",
    "Kasabanın Hikayesi",
    "Giriş ve Amaç",
    "Uzun Bir Kış",
];

/// Longest prefix of `text` that ends on a character boundary and has at most
/// `max_chars` characters, cut back to the last space when possible.
fn prefix(text: &'static str, max_chars: usize) -> &'static str {
    let mut end = text.len();
    for (n, (i, _)) in text.char_indices().enumerate() {
        if n == max_chars {
            end = i;
            break;
        }
    }
    let cut = &text[..end];
    if end < text.len() {
        if let Some(space) = cut.rfind(' ') {
            return &text[..space];
        }
    }
    cut
}

fn page_texts(rng: &mut Rng, media: [f32; 4]) -> Vec<(f32, f32, f32, &'static str)> {
    let (pw, ph) = (media[2], media[3]);
    let margin = rng.range(0.09, 0.14) * pw;
    let size = rng.range(10.0, 13.0);
    let leading = size * rng.range(1.3, 1.5);
    // Helvetica averages about half an em per character in running text.
    let chars_per_line = ((pw - 2.0 * margin) / (0.5 * size)) as usize;
    let mut texts = Vec::new();
    let mut y = ph - margin - 6.0;
    if rng.chance(0.6) {
        let title_size = size * 1.6;
        texts.push((
            margin,
            y - title_size,
            title_size,
            TITLES[rng.below(4) as usize],
        ));
        y -= title_size * 2.2;
    }
    let mut sentence = rng.below(SENTENCES.len() as u64) as usize;
    let mut line_in_para = 0;
    while y - leading > margin + 2.0 * size {
        y -= leading;
        let indent = if line_in_para == 0 { 2.0 * size } else { 0.0 };
        let max_chars = chars_per_line - (indent / (0.5 * size)) as usize;
        let text = prefix(SENTENCES[sentence], max_chars);
        texts.push((margin + indent, y, size, text));
        sentence = (sentence + 1 + rng.below(3) as usize) % SENTENCES.len();
        line_in_para += 1;
        if line_in_para > 3 && rng.chance(0.25) {
            line_in_para = 0;
            y -= leading * 0.6;
        }
    }
    texts.push((pw / 2.0 - size, margin, size * 0.9, "12"));
    texts
}

/// Renders a page (or two side by side for a spread) `px_h` pixels tall.
fn render_clean(rng: &mut Rng, px_h: u32, aspect: f32, spread: bool) -> (GrayImage, String) {
    let page_h = 842.0f32;
    let page_w = if spread { aspect / 2.0 } else { aspect } * page_h;
    let count = if spread { 2 } else { 1 };
    let pages: Vec<TestPage> = (0..count)
        .map(|_| {
            let mut p = TestPage::a4();
            p.media = [0.0, 0.0, page_w, page_h];
            p.texts = page_texts(rng, p.media);
            p
        })
        .collect();
    let text = pages
        .iter()
        .flat_map(|p| p.texts.iter().map(|t| t.3))
        .collect::<Vec<_>>()
        .join("\n");
    let path = write_test_pdf(&pages);
    let doc =
        Document::open(path.to_str().expect("temp path is UTF-8")).expect("open synthetic PDF");
    let scale = px_h as f32 / page_h;
    let mut rendered = Vec::new();
    for i in 0..count {
        let pixmap = doc
            .load_page(i)
            .expect("load page")
            .to_pixmap(
                &Matrix::new_scale(scale, scale),
                &Colorspace::device_gray(),
                false,
                false,
            )
            .expect("render page");
        let (pw, ph, stride) = (pixmap.width(), pixmap.height(), pixmap.stride() as usize);
        let mut img = GrayImage::new(pw, ph);
        for y in 0..ph as usize {
            let row = &pixmap.samples()[y * stride..y * stride + pw as usize];
            for (x, &v) in row.iter().enumerate() {
                img.put_pixel(x as u32, y as u32, Luma([v]));
            }
        }
        rendered.push(img);
    }
    drop(doc);
    let _ = std::fs::remove_file(&path);
    if rendered.len() == 1 {
        return (rendered.pop().expect("one page"), text);
    }
    let (w0, h0) = rendered[0].dimensions();
    let w1 = rendered[1].width();
    let mut out = GrayImage::new(w0 + w1, h0);
    image::imageops::replace(&mut out, &rendered[0], 0, 0);
    image::imageops::replace(&mut out, &rendered[1], w0 as i64, 0);
    (out, text)
}

// ---------------------------------------------------------------------------
// Scene: background, page appearance, occluders

#[derive(Clone, Copy)]
enum Background {
    Wood {
        light: [f32; 3],
        dark: [f32; 3],
        angle: f32,
        period: f32,
        plank: f32,
        seed: u32,
    },
    Flat {
        color: [f32; 3],
        variation: f32,
        seed: u32,
    },
}

#[derive(Clone, Copy)]
enum Shape {
    /// Rotated rectangle: centre, half extents, rotation, colour.
    Rect {
        cx: f32,
        cy: f32,
        hw: f32,
        hh: f32,
        cos: f32,
        sin: f32,
        color: [f32; 3],
    },
    /// Rotated ellipse with a shading gradient across its minor axis.
    Ellipse {
        cx: f32,
        cy: f32,
        a: f32,
        b: f32,
        cos: f32,
        sin: f32,
        color: [f32; 3],
    },
}

impl Shape {
    /// Coverage in `[0, 1]` with a one-pixel anti-aliased rim, and the
    /// shape's colour at that point.
    fn sample(&self, x: f32, y: f32) -> (f32, [f32; 3]) {
        match *self {
            Shape::Rect {
                cx,
                cy,
                hw,
                hh,
                cos,
                sin,
                color,
            } => {
                let (dx, dy) = (x - cx, y - cy);
                let (lx, ly) = (dx * cos + dy * sin, -dx * sin + dy * cos);
                let d = (lx.abs() - hw).max(ly.abs() - hh);
                ((0.5 - d).clamp(0.0, 1.0), color)
            }
            Shape::Ellipse {
                cx,
                cy,
                a,
                b,
                cos,
                sin,
                color,
            } => {
                let (dx, dy) = (x - cx, y - cy);
                let (lx, ly) = (dx * cos + dy * sin, -dx * sin + dy * cos);
                let r = ((lx / a).powi(2) + (ly / b).powi(2)).sqrt();
                let d = (r - 1.0) * a.min(b);
                // Rounded objects are darker towards their rim.
                let shade = 1.0 - 0.25 * r.min(1.0).powi(2) - 0.08 * (ly / b).clamp(-1.0, 1.0);
                ((0.5 - d).clamp(0.0, 1.0), color.map(|c| c * shade))
            }
        }
    }

    fn rect(angle: f32, (cx, cy): (f32, f32), (hw, hh): (f32, f32), color: [f32; 3]) -> Shape {
        Shape::Rect {
            cx,
            cy,
            hw,
            hh,
            cos: angle.cos(),
            sin: angle.sin(),
            color,
        }
    }
}

struct Curl {
    /// Page corner index in clean pixels.
    corner: (f32, f32),
    /// Unit vector from the corner into the page along the diagonal.
    inward: (f32, f32),
    /// Distance of the fold line from the corner along `inward`.
    depth: f32,
}

struct DropShadow {
    /// Offset of the shadow from the page, in photo pixels.
    dx: f32,
    dy: f32,
    /// Softness, in clean-page pixels.
    feather: f32,
    strength: f32,
}

struct Scene {
    background: Background,
    drop_shadow: Option<DropShadow>,
    /// Low-frequency unevenness of the paper's brightness.
    paper_variation: f32,
    paper_seed: u32,
    under: Vec<Shape>,
    over: Vec<Shape>,
    paper: [f32; 3],
    ink: [f32; 3],
    back_side: [f32; 3],
    curls: Vec<Curl>,
    /// Relative outward bulge of the top and bottom edges at mid-width.
    bow: f32,
    gutter: bool,
    cw: f32,
    ch: f32,
}

impl Scene {
    fn new(
        rng: &mut Rng,
        category: SynthCategory,
        w: f32,
        h: f32,
        corners: &[(f32, f32); 4],
        cw: f32,
        ch: f32,
    ) -> Scene {
        let seed = rng.next() as u32;
        let wood = |rng: &mut Rng| {
            let base = rng.range(0.55, 1.0);
            Background::Wood {
                light: [205.0 * base, 150.0 * base, 95.0 * base],
                dark: [120.0 * base, 72.0 * base, 38.0 * base],
                angle: rng.range(-0.3, 0.3)
                    + if rng.chance(0.5) {
                        std::f32::consts::FRAC_PI_2
                    } else {
                        0.0
                    },
                period: rng.range(9.0, 22.0),
                plank: rng.range(0.18, 0.4) * w.max(h),
                seed,
            }
        };
        let flat = |rng: &mut Rng, lo: f32, hi: f32| {
            let v = rng.range(lo, hi);
            let tint = [
                rng.range(0.9, 1.1),
                rng.range(0.9, 1.1),
                rng.range(0.9, 1.1),
            ];
            Background::Flat {
                color: tint.map(|t| (v * t).min(250.0)),
                variation: rng.range(0.03, 0.1),
                seed,
            }
        };
        let mut paper_level = rng.range(228.0, 248.0);
        let background = match category {
            SynthCategory::Wood => wood(rng),
            SynthCategory::WhiteTable => {
                // Table 5–18 grey levels darker than the paper, slightly tinted.
                paper_level = paper_level.max(236.0);
                let table = paper_level - rng.range(5.0, 18.0);
                let tint = [
                    rng.range(0.97, 1.02),
                    rng.range(0.97, 1.02),
                    rng.range(0.96, 1.03),
                ];
                Background::Flat {
                    color: tint.map(|t| table * t),
                    variation: rng.range(0.01, 0.03),
                    seed,
                }
            }
            SynthCategory::Clutter => flat(rng, 60.0, 150.0),
            _ => match rng.below(4) {
                0 | 1 => wood(rng),
                2 => flat(rng, 25.0, 90.0),
                _ => flat(rng, 120.0, 190.0),
            },
        };
        let cream = rng.range(0.0, 0.06);
        let paper = [
            paper_level,
            paper_level * (1.0 - cream * 0.4),
            paper_level * (1.0 - cream),
        ];
        let ink_level = rng.range(15.0, 55.0);
        let ink = [ink_level, ink_level, ink_level * rng.range(1.0, 1.3)];

        let page_center = (
            corners.iter().map(|c| c.0).sum::<f32>() / 4.0,
            corners.iter().map(|c| c.1).sum::<f32>() / 4.0,
        );
        let page_size =
            ((corners[0].0 - corners[2].0).powi(2) + (corners[0].1 - corners[2].1).powi(2)).sqrt();
        let mut under = Vec::new();
        let mut over = Vec::new();
        if matches!(category, SynthCategory::Wood | SynthCategory::WhiteTable) && rng.chance(0.4) {
            // The table ends inside the frame: a long straight edge to a
            // darker floor, away from the page.
            let angle = rng.range(-0.25, 0.25)
                + if rng.chance(0.5) {
                    std::f32::consts::FRAC_PI_2
                } else {
                    0.0
                };
            let (nx, ny) = (angle.cos(), angle.sin());
            let reach = rng.range(0.05, 0.2) * w.min(h);
            // Put the edge on the side of the frame farthest from the page.
            let side = if (page_center.0 - w / 2.0) * nx + (page_center.1 - h / 2.0) * ny > 0.0 {
                -1.0
            } else {
                1.0
            };
            let half = (w * w + h * h).sqrt();
            let edge_dist = side * ((w * nx.abs() + h * ny.abs()) / 2.0 - reach);
            let floor = rng.range(40.0, 120.0);
            under.push(Shape::rect(
                angle,
                (
                    w / 2.0 + nx * (edge_dist + side * half),
                    h / 2.0 + ny * (edge_dist + side * half),
                ),
                (half, half),
                [floor, floor * 0.95, floor * 0.9],
            ));
        }
        if category == SynthCategory::Clutter {
            let palette = [
                [180.0, 40.0, 35.0],
                [30.0, 70.0, 150.0],
                [40.0, 120.0, 60.0],
                [230.0, 200.0, 60.0],
                [235.0, 235.0, 230.0],
                [20.0, 20.0, 25.0],
            ];
            for _ in 0..rng.range(4.0, 9.0) as usize {
                let color = palette[rng.below(palette.len() as u64) as usize];
                let (cx, cy) = (rng.range(0.0, w), rng.range(0.0, h));
                match rng.below(3) {
                    0 => {
                        let size = (rng.range(0.08, 0.25) * w, rng.range(0.06, 0.2) * h);
                        under.push(Shape::rect(
                            rng.range(0.0, std::f32::consts::PI),
                            (cx, cy),
                            size,
                            color,
                        ))
                    }
                    1 => under.push(Shape::Ellipse {
                        cx,
                        cy,
                        a: rng.range(0.05, 0.1) * w,
                        b: rng.range(0.05, 0.1) * w,
                        cos: 1.0,
                        sin: 0.0,
                        color,
                    }),
                    _ => {
                        let size = (rng.range(0.1, 0.2) * w, rng.range(0.004, 0.008) * w);
                        under.push(Shape::rect(
                            rng.range(0.0, std::f32::consts::PI),
                            (cx, cy),
                            size,
                            color,
                        ))
                    }
                }
            }
            if rng.chance(0.6) {
                // Another sheet partly under the page: white against white
                // along part of the page outline.
                let angle = rng.range(-0.3, 0.3);
                let offset = (
                    rng.sign() * rng.range(0.25, 0.5) * page_size * 0.7,
                    rng.sign() * rng.range(0.1, 0.4) * page_size * 0.7,
                );
                let sheet = rng.range(228.0, 246.0);
                under.push(Shape::rect(
                    angle,
                    (page_center.0 + offset.0, page_center.1 + offset.1),
                    (0.25 * page_size, 0.35 * page_size),
                    [sheet, sheet * 0.99, sheet * 0.97],
                ));
            }
            if rng.chance(0.6) {
                // A pen lying across one page edge.
                let k = rng.below(4) as usize;
                let (a, b) = (corners[k], corners[(k + 1) % 4]);
                let t = rng.range(0.25, 0.75);
                let (px, py) = (a.0 + t * (b.0 - a.0), a.1 + t * (b.1 - a.1));
                let size = (rng.range(0.08, 0.13) * w, rng.range(0.004, 0.007) * w);
                over.push(Shape::rect(
                    rng.range(0.0, std::f32::consts::PI),
                    (px, py),
                    size,
                    [20.0, 30.0, 110.0],
                ));
            }
        }
        if category == SynthCategory::Hand {
            let k = rng.below(4) as usize;
            let (a, b) = (corners[k], corners[(k + 1) % 4]);
            let t = rng.range(0.25, 0.75);
            let (ex, ey) = (a.0 + t * (b.0 - a.0), a.1 + t * (b.1 - a.1));
            // Outward normal of the gripped side.
            let (mut nx, mut ny) = (-(b.1 - a.1), b.0 - a.0);
            let len = (nx * nx + ny * ny).sqrt();
            nx /= len;
            ny /= len;
            if (ex - page_center.0) * nx + (ey - page_center.1) * ny < 0.0 {
                nx = -nx;
                ny = -ny;
            }
            let skin_v = rng.range(0.7, 1.05);
            let skin = [225.0 * skin_v, 170.0 * skin_v, 135.0 * skin_v];
            let angle = ny.atan2(nx);
            let thumb_len = rng.range(0.05, 0.08) * page_size;
            over.push(Shape::Ellipse {
                cx: ex - nx * thumb_len * 0.35,
                cy: ey - ny * thumb_len * 0.35,
                a: thumb_len,
                b: thumb_len * 0.33,
                cos: angle.cos(),
                sin: angle.sin(),
                color: skin,
            });
            let palm = 0.18 * page_size;
            over.push(Shape::Ellipse {
                cx: ex + nx * palm * 0.9,
                cy: ey + ny * palm * 0.9,
                a: palm,
                b: palm * 0.7,
                cos: angle.cos(),
                sin: angle.sin(),
                color: skin.map(|c| c * 0.93),
            });
        }

        let mut curls = Vec::new();
        let mut bow = 0.0;
        if category == SynthCategory::Curled {
            let page = [(0.0, 0.0), (cw, 0.0), (cw, ch), (0.0, ch)];
            let first = rng.below(4) as usize;
            let count = if rng.chance(0.4) { 2 } else { 1 };
            for j in 0..count {
                let k = (first + 2 * j) % 4;
                let corner = page[k];
                let to = page[(k + 2) % 4];
                let (dx, dy) = (to.0 - corner.0, to.1 - corner.1);
                let len = (dx * dx + dy * dy).sqrt();
                curls.push(Curl {
                    corner,
                    inward: (dx / len, dy / len),
                    depth: rng.range(0.03, 0.08) * len,
                });
            }
            bow = rng.range(0.0, 0.01);
        }
        if category == SynthCategory::BookSpread {
            bow = rng.range(0.004, 0.014);
        }
        if category == SynthCategory::Hand {
            // A page held in the air sags a little.
            bow = rng.range(0.0, 0.006);
        }
        let drop_shadow = (category != SynthCategory::Hand && rng.chance(0.8)).then(|| {
            let angle = rng.range(0.0, std::f32::consts::TAU);
            let offset = rng.range(0.002, 0.01) * page_size;
            DropShadow {
                dx: offset * angle.cos(),
                dy: offset * angle.sin(),
                feather: rng.range(0.004, 0.015) * ch,
                strength: rng.range(0.1, 0.35),
            }
        });
        Scene {
            background,
            drop_shadow,
            paper_variation: rng.range(0.0, 0.04),
            paper_seed: rng.next() as u32,
            under,
            over,
            paper,
            ink,
            back_side: paper.map(|c| c * 0.78),
            curls,
            bow,
            gutter: category == SynthCategory::BookSpread,
            cw,
            ch,
        }
    }

    fn background(&self, x: f32, y: f32) -> [f32; 3] {
        let mut c = match self.background {
            Background::Wood {
                light,
                dark,
                angle,
                period,
                plank,
                seed,
            } => {
                let (ca, sa) = (angle.cos(), angle.sin());
                let s = x * ca + y * sa;
                let t = -x * sa + y * ca;
                let warp = 18.0 * fbm(s / 260.0, t / 45.0, seed);
                let ring = 0.5 + 0.5 * ((t + warp) * std::f32::consts::TAU / period).sin();
                let tone = 0.65 * ring.powf(1.5) + 0.35 * fbm(s / 90.0, t / 30.0, seed ^ 7);
                let plank_index = (t / plank).floor();
                let plank_tone = 0.9 + 0.2 * hash(plank_index as i32, 3, seed);
                let seam = if t.rem_euclid(plank) < 2.0 { 0.55 } else { 1.0 };
                let mut c = [0f32; 3];
                for k in 0..3 {
                    c[k] = (dark[k] + (light[k] - dark[k]) * tone) * plank_tone * seam;
                }
                c
            }
            Background::Flat {
                color,
                variation,
                seed,
            } => {
                let n = fbm(x / 120.0, y / 120.0, seed) - 0.5;
                let fine = hash(x as i32, y as i32, seed) - 0.5;
                color.map(|v| v * (1.0 + variation * n + 0.02 * fine))
            }
        };
        for shape in &self.under {
            let (cov, sc) = shape.sample(x, y);
            if cov > 0.0 {
                for k in 0..3 {
                    c[k] += (sc[k] - c[k]) * cov;
                }
            }
        }
        c
    }

    /// Colour of the page at clean-render coordinates `(u, v)`, or `None`
    /// where the page does not cover the point.
    fn page_color(&self, clean: &GrayImage, u: f32, v: f32) -> Option<[f32; 3]> {
        let (cw, ch) = (self.cw, self.ch);
        // Bowed top and bottom edges: corners stay fixed, mid-edges bulge out.
        let v = if self.bow > 0.0 {
            let bulge = self.bow * (std::f32::consts::PI * (u / cw).clamp(0.0, 1.0)).sin();
            ch / 2.0 + (v - ch / 2.0) / (1.0 + bulge)
        } else {
            v
        };
        if !(0.0..cw).contains(&u) || !(0.0..ch).contains(&v) {
            return None;
        }
        for curl in &self.curls {
            let along = (u - curl.corner.0) * curl.inward.0 + (v - curl.corner.1) * curl.inward.1;
            if along < curl.depth {
                // Lifted corner: the table shows where the paper was.
                return None;
            }
            if along < 2.0 * curl.depth {
                // The folded flap, seen from its back, lies over the page; its
                // tip is the corner's mirror image across the fold line.
                let mirrored_u = u - 2.0 * (along - curl.depth) * curl.inward.0;
                let mirrored_v = v - 2.0 * (along - curl.depth) * curl.inward.1;
                if (0.0..cw).contains(&mirrored_u) && (0.0..ch).contains(&mirrored_v) {
                    let shade = 0.85 + 0.15 * (along - curl.depth) / curl.depth;
                    return Some(self.back_side.map(|c| c * shade));
                }
            }
        }
        let k = bilinear(clean, u - 0.5, v - 0.5) / 255.0;
        let uneven =
            1.0 + self.paper_variation * (fbm(u / 300.0, v / 300.0, self.paper_seed) - 0.5);
        let mut c = self.ink;
        for (c, paper) in c.iter_mut().zip(self.paper) {
            *c += (paper * uneven - *c) * k;
        }
        if self.gutter {
            let g = (u / cw - 0.5) / 0.025;
            let shade = 1.0 - 0.45 * (-g * g).exp();
            c = c.map(|x| x * shade);
        }
        Some(c)
    }

    fn overlay(&self, x: f32, y: f32, mut c: [f32; 3]) -> [f32; 3] {
        for shape in &self.over {
            let (cov, sc) = shape.sample(x, y);
            if cov > 0.0 {
                for k in 0..3 {
                    c[k] += (sc[k] - c[k]) * cov;
                }
            }
        }
        c
    }
}

// ---------------------------------------------------------------------------
// Lighting

enum Shadow {
    /// Soft elliptical shadow, e.g. a phone or a head between lamp and page.
    Blob {
        cx: f32,
        cy: f32,
        rx: f32,
        ry: f32,
        feather: f32,
        depth: f32,
    },
    /// Soft half-plane shadow, e.g. the photographer's arm.
    Plane {
        nx: f32,
        ny: f32,
        offset: f32,
        feather: f32,
        depth: f32,
    },
}

struct Lighting {
    gain: f32,
    vignette: f32,
    gradient: (f32, f32),
    shadow: Option<Shadow>,
    tint: [f32; 3],
    w: f32,
    h: f32,
}

impl Lighting {
    fn new(rng: &mut Rng, w: f32, h: f32) -> Lighting {
        let gain = if rng.chance(0.3) {
            rng.range(0.45, 0.65)
        } else {
            rng.range(0.75, 1.02)
        };
        let shadow = if rng.chance(0.7) {
            let depth = rng.range(0.55, 0.85);
            let feather = rng.range(0.03, 0.12) * w.max(h);
            Some(if rng.chance(0.5) {
                Shadow::Blob {
                    cx: rng.range(0.0, w),
                    cy: rng.range(0.0, h),
                    rx: rng.range(0.15, 0.45) * w,
                    ry: rng.range(0.15, 0.45) * h,
                    feather,
                    depth,
                }
            } else {
                let a = rng.range(0.0, std::f32::consts::TAU);
                let (nx, ny) = (a.cos(), a.sin());
                let offset = nx * rng.range(0.2, 0.8) * w + ny * rng.range(0.2, 0.8) * h;
                Shadow::Plane {
                    nx,
                    ny,
                    offset,
                    feather,
                    depth,
                }
            })
        } else {
            None
        };
        let warm = rng.range(-1.0, 1.0);
        Lighting {
            gain,
            vignette: rng.range(0.0, 0.35),
            gradient: (rng.range(-0.15, 0.15), rng.range(-0.15, 0.15)),
            shadow,
            tint: [1.0 + 0.04 * warm, 1.0, 1.0 - 0.08 * warm],
            w,
            h,
        }
    }

    fn at(&self, x: f32, y: f32) -> f32 {
        let (u, v) = (x / self.w - 0.5, y / self.h - 0.5);
        let mut l = self.gain
            * (1.0 - self.vignette * (u * u + v * v) * 2.0)
            * (1.0 + self.gradient.0 * u + self.gradient.1 * v);
        if let Some(shadow) = &self.shadow {
            let inside = match *shadow {
                Shadow::Blob {
                    cx,
                    cy,
                    rx,
                    ry,
                    feather,
                    ..
                } => {
                    let r = (((x - cx) / rx).powi(2) + ((y - cy) / ry).powi(2)).sqrt();
                    let d = (r - 1.0) * rx.min(ry);
                    smoothstep(feather, -feather, d)
                }
                Shadow::Plane {
                    nx,
                    ny,
                    offset,
                    feather,
                    ..
                } => smoothstep(-feather, feather, x * nx + y * ny - offset),
            };
            let depth = match *shadow {
                Shadow::Blob { depth, .. } | Shadow::Plane { depth, .. } => depth,
            };
            l *= 1.0 - (1.0 - depth) * inside;
        }
        l
    }
}

// ---------------------------------------------------------------------------
// Helpers

fn smoothstep(e0: f32, e1: f32, x: f32) -> f32 {
    let t = ((x - e0) / (e1 - e0)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn bilinear(img: &GrayImage, x: f32, y: f32) -> f32 {
    let (w, h) = (img.width() as i32, img.height() as i32);
    let x0 = x.floor();
    let y0 = y.floor();
    let (fx, fy) = (x - x0, y - y0);
    let px = |xi: i32, yi: i32| {
        img.get_pixel(xi.clamp(0, w - 1) as u32, yi.clamp(0, h - 1) as u32)[0] as f32
    };
    let (xi, yi) = (x0 as i32, y0 as i32);
    let top = px(xi, yi) * (1.0 - fx) + px(xi + 1, yi) * fx;
    let bottom = px(xi, yi + 1) * (1.0 - fx) + px(xi + 1, yi + 1) * fx;
    top * (1.0 - fy) + bottom * fy
}

fn hash(x: i32, y: i32, seed: u32) -> f32 {
    let mut h = (x as u32).wrapping_mul(0x8DA6_B343)
        ^ (y as u32).wrapping_mul(0xD816_3841)
        ^ seed.wrapping_mul(0xCB1A_B31F);
    h ^= h >> 13;
    h = h.wrapping_mul(0x5BD1_E995);
    h ^= h >> 15;
    (h & 0xFFFF) as f32 / 65535.0
}

fn value_noise(x: f32, y: f32, seed: u32) -> f32 {
    let (x0, y0) = (x.floor(), y.floor());
    let (fx, fy) = (x - x0, y - y0);
    let (sx, sy) = (fx * fx * (3.0 - 2.0 * fx), fy * fy * (3.0 - 2.0 * fy));
    let (xi, yi) = (x0 as i32, y0 as i32);
    let a = hash(xi, yi, seed);
    let b = hash(xi + 1, yi, seed);
    let c = hash(xi, yi + 1, seed);
    let d = hash(xi + 1, yi + 1, seed);
    let top = a + (b - a) * sx;
    let bottom = c + (d - c) * sx;
    top + (bottom - top) * sy
}

fn fbm(x: f32, y: f32, seed: u32) -> f32 {
    0.5 * value_noise(x, y, seed)
        + 0.3 * value_noise(x * 2.03, y * 2.03, seed ^ 0x9E37)
        + 0.2 * value_noise(x * 4.1, y * 4.1, seed ^ 0x7F4A)
}

/// Solves the homography that maps each `from[i]` to `to[i]`.
fn homography(from: [(f64, f64); 4], to: [(f64, f64); 4]) -> [f64; 9] {
    let mut a = [[0.0f64; 9]; 8];
    for i in 0..4 {
        let (x, y) = from[i];
        let (u, v) = to[i];
        a[2 * i] = [x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u];
        a[2 * i + 1] = [0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v];
    }
    for col in 0..8 {
        let pivot = (col..8)
            .max_by(|&p, &q| a[p][col].abs().total_cmp(&a[q][col].abs()))
            .expect("non-empty range");
        a.swap(col, pivot);
        for row in 0..8 {
            if row != col {
                let f = a[row][col] / a[col][col];
                for k in col..9 {
                    a[row][k] -= f * a[col][k];
                }
            }
        }
    }
    let mut h = [1.0f64; 9];
    for i in 0..8 {
        h[i] = a[i][8] / a[i][i];
    }
    h
}

fn apply(h: &[f64; 9], x: f64, y: f64) -> (f64, f64) {
    let d = h[6] * x + h[7] * y + h[8];
    (
        (h[0] * x + h[1] * y + h[2]) / d,
        (h[3] * x + h[4] * y + h[5]) / d,
    )
}

fn jpeg_round_trip(rgb: &RgbImage, quality: u8) -> RgbImage {
    let mut bytes = Vec::new();
    JpegEncoder::new_with_quality(&mut bytes, quality)
        .encode_image(rgb)
        .expect("encode JPEG");
    image::load(Cursor::new(bytes), ImageFormat::Jpeg)
        .expect("decode JPEG")
        .into_rgb8()
}

/// SplitMix64: small, fast and fully determined by its seed.
struct Rng(u64);

impl Rng {
    fn new(seed: u64) -> Self {
        Rng(seed)
    }

    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn unit(&mut self) -> f32 {
        (self.next() >> 40) as f32 / (1u64 << 24) as f32
    }

    fn range(&mut self, lo: f32, hi: f32) -> f32 {
        lo + (hi - lo) * self.unit()
    }

    fn below(&mut self, n: u64) -> u64 {
        self.next() % n
    }

    fn chance(&mut self, p: f32) -> bool {
        self.unit() < p
    }

    fn sign(&mut self) -> f32 {
        if self.chance(0.5) { 1.0 } else { -1.0 }
    }

    fn normal(&mut self) -> f32 {
        let u1 = self.unit().max(1e-7);
        let u2 = self.unit();
        (-2.0 * u1.ln()).sqrt() * (std::f32::consts::TAU * u2).cos()
    }
}
