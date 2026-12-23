//! Page corner detection for scanned photos.
//!
//! `detect_page_quad` tries, in order: the DocAligner model (only when the
//! caller asks for it and its pack is installed), the classic edge detector,
//! and a fixed 5 % inset. The classic detector is the default path: it needs
//! no model and runs on a copy whose long side is at most 640 px.
//!
//! Coordinates follow the page warp and the DocAligner model: pixel-index
//! coordinates of the image the caller passed, with the centre of pixel
//! `(x, y)` at `(x, y)`.

use std::path::Path;
use std::sync::Arc;

use image::GrayImage;
use translator::doc_align::{DocumentPoint, DocumentQuad};
use translator::doc_align_refine::{QuadQuality, refine_quad_with_quality};

use super::ScanError;
use super::enhance::{decode_capped, downscale_area};
use crate::uniffi_catalog::CatalogHandle;

/// Long side of the copy every detector looks at.
pub const DETECT_LONG_SIDE: u32 = 1024;
/// Long side of the copy the classic detector works on.
const CLASSIC_LONG_SIDE: u32 = 640;
/// Fraction of each side the fallback quad is moved inwards.
const INSET_FRACTION: f32 = 0.05;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum QuadSource {
    /// DocAligner model, refined to image edges.
    Model,
    /// Classic edge and line detector.
    Classic,
    /// Nothing was found; the quad is the image inset by 5 %.
    Fallback,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct QuadDetection {
    /// Page corners in pixels of the image the caller passed.
    pub quad: DocumentQuad,
    pub source: QuadSource,
    /// Edge support of the quad as graded by `refine_quad_with_quality`;
    /// always `Bad` for `Fallback`.
    pub quality: QuadQuality,
}

/// Finds the page in the image at `image_path`. The image is decoded to a
/// copy whose long side is at most 1024 px; the returned quad is in pixels of
/// the full image. With `use_model` and a catalog whose doc-detect pack is
/// installed the model runs first; a missing pack, a model error or a quad
/// without edge support falls through to the classic detector.
#[uniffi::export]
pub fn detect_page_quad(
    catalog: Option<Arc<CatalogHandle>>,
    image_path: String,
    use_model: bool,
) -> Result<QuadDetection, ScanError> {
    crate::init_logging();
    let (rgb, ratio) = decode_capped(Path::new(&image_path), DETECT_LONG_SIDE)?;
    let (w, h) = rgb.dimensions();
    let model = catalog.as_deref().filter(|_| use_model);
    let detection = detect_rgb(rgb.as_raw(), w, h, model);
    Ok(scale_detection(detection, ratio))
}

/// Classic detector on an RGBA frame, for the live camera preview. A buffer
/// whose length does not match `width × height × 4` yields the fallback quad.
#[uniffi::export]
pub fn detect_quad_rgba(rgba: Vec<u8>, width: u32, height: u32) -> QuadDetection {
    let n = width as usize * height as usize;
    if n == 0 || rgba.len() != n * 4 {
        return fallback(width, height);
    }
    let gray: Vec<u8> = rgba
        .chunks_exact(4)
        .map(|p| luma(p[0], p[1], p[2]))
        .collect();
    let gray = GrayImage::from_raw(width, height, gray).expect("length checked");
    classic_detection(&gray).unwrap_or_else(|| fallback(width, height))
}

/// Model, then classic, then inset on an RGB buffer.
fn detect_rgb(rgb: &[u8], w: u32, h: u32, model: Option<&CatalogHandle>) -> QuadDetection {
    if let Some(catalog) = model {
        let mut rgba = Vec::with_capacity(rgb.len() / 3 * 4);
        for p in rgb.chunks_exact(3) {
            rgba.extend_from_slice(&[p[0], p[1], p[2], 255]);
        }
        if let Some(found) = model_detection(catalog, &rgba, w, h) {
            return found;
        }
    }
    let gray: Vec<u8> = rgb
        .chunks_exact(3)
        .map(|p| luma(p[0], p[1], p[2]))
        .collect();
    let gray = GrayImage::from_raw(w, h, gray).expect("RGB buffer matches size");
    classic_detection(&gray).unwrap_or_else(|| fallback(w, h))
}

/// DocAligner through the session, which already drops quads graded `Bad`;
/// the quad is graded once more here to report its quality.
fn model_detection(catalog: &CatalogHandle, rgba: &[u8], w: u32, h: u32) -> Option<QuadDetection> {
    match catalog.session.detect_document_quad(rgba, w, h) {
        Ok(Some(found)) => {
            let quality = refine_quad_with_quality(rgba, w, h, &found.quad).quality;
            (quality != QuadQuality::Bad).then_some(QuadDetection {
                quad: found.quad,
                source: QuadSource::Model,
                quality,
            })
        }
        Ok(None) => None,
        Err(err) => {
            log::info!("doc-align model unavailable: {:?}", err.kind);
            None
        }
    }
}

fn classic_detection(gray: &GrayImage) -> Option<QuadDetection> {
    classic_detect(gray).map(|found| QuadDetection {
        quad: found.quad,
        source: QuadSource::Classic,
        quality: found.quality,
    })
}

fn fallback(w: u32, h: u32) -> QuadDetection {
    QuadDetection {
        quad: inset_quad(w, h),
        source: QuadSource::Fallback,
        quality: QuadQuality::Bad,
    }
}

/// The image rectangle moved 5 % of each side inwards.
pub(crate) fn inset_quad(w: u32, h: u32) -> DocumentQuad {
    let (w, h) = (w as f32, h as f32);
    let (x0, x1) = (w * INSET_FRACTION, w * (1.0 - INSET_FRACTION));
    let (y0, y1) = (h * INSET_FRACTION, h * (1.0 - INSET_FRACTION));
    DocumentQuad::from_corners([
        DocumentPoint { x: x0, y: y0 },
        DocumentPoint { x: x1, y: y0 },
        DocumentPoint { x: x1, y: y1 },
        DocumentPoint { x: x0, y: y1 },
    ])
}

/// Classic detector: the page quad in pixel-index coordinates of `gray`, with
/// corners clockwise from the one nearest the origin, and a
/// confidence in `[0, 1]` (the share of the quad's visible outline that lies
/// on image edges). `None` when no quad covering at least 20 % of the image
/// has edge support graded better than `Bad`.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn classic_quad(gray: &GrayImage) -> Option<(DocumentQuad, f32)> {
    classic_detect(gray).map(|found| (found.quad, found.score))
}

struct ClassicFound {
    quad: DocumentQuad,
    /// Share of the visible outline lying on edges.
    score: f32,
    quality: QuadQuality,
}

fn classic_detect(gray: &GrayImage) -> Option<ClassicFound> {
    let (w, h) = gray.dimensions();
    if w < 16 || h < 16 {
        return None;
    }
    let small = if w.max(h) > CLASSIC_LONG_SIDE {
        let ratio = CLASSIC_LONG_SIDE as f64 / w.max(h) as f64;
        let sw = ((w as f64 * ratio).round() as u32).max(1);
        let sh = ((h as f64 * ratio).round() as u32).max(1);
        GrayImage::from_raw(sw, sh, downscale_area(gray.as_raw(), w, h, 1, sw, sh))
            .expect("downscaled buffer matches size")
    } else {
        gray.clone()
    };
    let (sw, sh) = small.dimensions();
    let edges = EdgeMap::new(&small);
    let lines = hough_lines(&edges);
    let best = best_quad(&edges, &lines)?;
    let corners = best.corners.map(|c| (c.0 as f32, c.1 as f32));
    let refined = refine_sides(&edges, &corners, &best.lines).unwrap_or(corners);

    let quality = grade(&edges, &refined);
    if quality == QuadQuality::Bad {
        return None;
    }
    let (fx, fy) = (w as f32 / sw as f32, h as f32 / sh as f32);
    let quad = DocumentQuad::from_corners(order_clockwise(refined).map(|(x, y)| DocumentPoint {
        x: (x + 0.5) * fx - 0.5,
        y: (y + 0.5) * fy - 0.5,
    }));
    Some(ClassicFound {
        quad,
        score: best.confidence,
        quality,
    })
}

/// Gaussian blur before differentiation; at 640 px it merges text lines into
/// texture while a page edge stays a single step.
const BLUR_SIGMA: f32 = 1.3;
/// Hough angle resolution: 720 bins over 180°.
const THETA_BINS: usize = 720;
/// Each edge pixel votes for line normals within ±3° of its gradient.
const VOTE_SPREAD_BINS: i32 = 12;
/// Lines kept per orientation family when forming quads.
const LINES_PER_FAMILY: usize = 24;
const MAX_LINES: usize = 80;
/// A page must cover at least this fraction of the photo.
const MIN_AREA_FRACTION: f64 = 0.20;
/// Each visible side needs edges along at least this fraction of its length.
const MIN_SIDE_SUPPORT: f64 = 0.3;
/// Cost of one pixel of visible side without an edge, relative to the gain
/// of one supported pixel.
const UNSUPPORTED_PENALTY: f64 = 1.0;
/// Edge pixels count for a line only when their gradient is within ~25° of
/// the line normal.
const EDGE_ALIGN_COS: f32 = 0.9;

/// Sobel gradients of the blurred image and its thinned edge pixels.
struct EdgeMap {
    w: usize,
    h: usize,
    gx: Vec<f32>,
    gy: Vec<f32>,
    edge: Vec<bool>,
    threshold: f32,
    /// The blurred log-intensity image the gradients come from.
    smooth: Vec<f32>,
}

impl EdgeMap {
    fn new(gray: &GrayImage) -> EdgeMap {
        let (w, h) = (gray.width() as usize, gray.height() as usize);
        // Logarithmic intensity: a cast shadow scales brightness, so in the
        // log domain a page edge inside a shadow has the same step as in
        // full light. The scale keeps steps near paper white close to their
        // 8-bit size.
        let lut: Vec<f32> = (0..256).map(|v| 200.0 * ((v as f32 + 8.0).ln())).collect();
        let log: Vec<f32> = gray.as_raw().iter().map(|&v| lut[v as usize]).collect();
        let px = gaussian_blur(&log, w, h, BLUR_SIGMA);
        let mut gx = vec![0f32; w * h];
        let mut gy = vec![0f32; w * h];
        let mut mag = vec![0f32; w * h];
        for y in 1..h - 1 {
            for x in 1..w - 1 {
                let at = |dx: isize, dy: isize| {
                    px[(y as isize + dy) as usize * w + (x as isize + dx) as usize]
                };
                let sx = at(1, -1) + 2.0 * at(1, 0) + at(1, 1)
                    - at(-1, -1)
                    - 2.0 * at(-1, 0)
                    - at(-1, 1);
                let sy = at(-1, 1) + 2.0 * at(0, 1) + at(1, 1)
                    - at(-1, -1)
                    - 2.0 * at(0, -1)
                    - at(1, -1);
                let i = y * w + x;
                gx[i] = sx;
                gy[i] = sy;
                mag[i] = (sx * sx + sy * sy).sqrt();
            }
        }
        // Noise floor from the median gradient: most of a photo is flat
        // paper or table, so the median tracks sensor and texture noise.
        let mut sorted: Vec<f32> = mag.iter().copied().step_by(7).collect();
        sorted.sort_by(f32::total_cmp);
        let median = sorted[sorted.len() / 2];
        let threshold = (2.5 * median).max(6.0);
        let mut edge = vec![false; w * h];
        for y in 2..h - 2 {
            for x in 2..w - 2 {
                let i = y * w + x;
                let m = mag[i];
                if m < threshold {
                    continue;
                }
                // Non-maximum suppression along the quantized gradient.
                let (ax, ay) = (gx[i].abs(), gy[i].abs());
                let (a, b) = if ax > 2.414 * ay {
                    (mag[i - 1], mag[i + 1])
                } else if ay > 2.414 * ax {
                    (mag[i - w], mag[i + w])
                } else if (gx[i] > 0.0) == (gy[i] > 0.0) {
                    (mag[i - w - 1], mag[i + w + 1])
                } else {
                    (mag[i - w + 1], mag[i + w - 1])
                };
                edge[i] = m >= a && m > b;
            }
        }
        EdgeMap {
            w,
            h,
            gx,
            gy,
            edge,
            threshold,
            smooth: px,
        }
    }

    /// True when an edge pixel within two pixels of `(x, y)` across the line
    /// with unit normal `n` has its gradient along `n`.
    fn supports(&self, x: f32, y: f32, n: (f32, f32)) -> bool {
        for o in [0.0f32, -1.0, 1.0, -2.0, 2.0] {
            let xi = (x + o * n.0).round();
            let yi = (y + o * n.1).round();
            if xi < 0.0 || yi < 0.0 || xi >= self.w as f32 || yi >= self.h as f32 {
                continue;
            }
            let i = yi as usize * self.w + xi as usize;
            if !self.edge[i] {
                continue;
            }
            let (gx, gy) = (self.gx[i], self.gy[i]);
            let dot = (gx * n.0 + gy * n.1).abs();
            if dot >= EDGE_ALIGN_COS * (gx * gx + gy * gy).sqrt() {
                return true;
            }
        }
        false
    }

    /// Gradient projected on `n` at a sub-pixel position (bilinear).
    fn projected(&self, x: f32, y: f32, n: (f32, f32)) -> f32 {
        if x < 1.0 || y < 1.0 || x >= (self.w - 2) as f32 || y >= (self.h - 2) as f32 {
            return 0.0;
        }
        let (x0, y0) = (x.floor() as usize, y.floor() as usize);
        let (fx, fy) = (x - x0 as f32, y - y0 as f32);
        let sample = |v: &[f32]| {
            let i = y0 * self.w + x0;
            let top = v[i] * (1.0 - fx) + v[i + 1] * fx;
            let bottom = v[i + self.w] * (1.0 - fx) + v[i + self.w + 1] * fx;
            top * (1.0 - fy) + bottom * fy
        };
        (sample(&self.gx) * n.0 + sample(&self.gy) * n.1).abs()
    }
}

/// Gradient magnitude that `refine_quad_with_quality` requires of an edge
/// candidate (its `GRAD_MIN_MAGNITUDE`).
const REFINE_MIN_GRADIENT: f32 = 30.0;

/// Scale, in pixels of the classic copy, of the lighting removed before
/// grading; much wider than an edge, narrower than a cast shadow.
const GRADE_BACKGROUND_SIGMA: f32 = 10.0;

/// Grades `corners` with `refine_quad_with_quality`, the rule the model path
/// uses. That rule needs a fixed gradient strength, which a white page on a
/// white table or a page in deep shadow never reaches in raw pixels. It is
/// therefore applied to the detector's log-intensity image with slow
/// lighting changes removed (so shadowed and lit parts share one range) and
/// contrast scaled until this photo's noise-adaptive edge threshold meets
/// the rule's fixed one. The grade still counts real edges along each side;
/// only the unit of edge strength follows the photo.
fn grade(edges: &EdgeMap, corners: &[(f32, f32); 4]) -> QuadQuality {
    let (w, h) = (edges.w, edges.h);
    let background = gaussian_blur(&edges.smooth, w, h, GRADE_BACKGROUND_SIGMA);
    let gain = (REFINE_MIN_GRADIENT / edges.threshold).clamp(0.25, 8.0);
    let rgba: Vec<u8> = edges
        .smooth
        .iter()
        .zip(&background)
        .flat_map(|(&v, &b)| {
            let g = (128.0 + gain * (v - b)).round().clamp(0.0, 255.0) as u8;
            [g, g, g, 255]
        })
        .collect();
    let quad = DocumentQuad::from_corners(corners.map(|(x, y)| DocumentPoint { x, y }));
    refine_quad_with_quality(&rgba, w as u32, h as u32, &quad).quality
}

/// Separable Gaussian blur with borders clamped.
fn gaussian_blur(src: &[f32], w: usize, h: usize, sigma: f32) -> Vec<f32> {
    let r = (3.0 * sigma).ceil() as isize;
    let mut kernel: Vec<f32> = (-r..=r)
        .map(|i| (-(i * i) as f32 / (2.0 * sigma * sigma)).exp())
        .collect();
    let sum: f32 = kernel.iter().sum();
    kernel.iter_mut().for_each(|k| *k /= sum);
    let mut tmp = vec![0f32; w * h];
    for y in 0..h {
        for x in 0..w {
            let mut acc = 0.0;
            for (k, i) in kernel.iter().zip(-r..=r) {
                let xx = (x as isize + i).clamp(0, w as isize - 1) as usize;
                acc += k * src[y * w + xx];
            }
            tmp[y * w + x] = acc;
        }
    }
    let mut out = vec![0f32; w * h];
    for y in 0..h {
        for x in 0..w {
            let mut acc = 0.0;
            for (k, i) in kernel.iter().zip(-r..=r) {
                let yy = (y as isize + i).clamp(0, h as isize - 1) as usize;
                acc += k * tmp[yy * w + x];
            }
            out[y * w + x] = acc;
        }
    }
    out
}

/// A Hough line `x·cos θ + y·sin θ = ρ` with its edge-support profile.
struct Line {
    theta: f64,
    rho: f64,
    n: (f64, f64),
    /// Parameter range of the line inside the image, along `(−sin θ, cos θ)`.
    t_min: f64,
    /// `prefix[k]` = supported samples among the first `k` unit steps from `t_min`.
    prefix: Vec<u32>,
}

impl Line {
    fn new(theta: f64, rho: f64, edges: &EdgeMap) -> Line {
        let n = (theta.cos(), theta.sin());
        let d = (-n.1, n.0);
        let (w, h) = ((edges.w - 1) as f64, (edges.h - 1) as f64);
        // Clip p(t) = ρn + t·d to the image rectangle.
        let (mut lo, mut hi) = (f64::NEG_INFINITY, f64::INFINITY);
        for (p0, dp, max) in [(rho * n.0, d.0, w), (rho * n.1, d.1, h)] {
            if dp.abs() < 1e-9 {
                if p0 < 0.0 || p0 > max {
                    lo = 1.0;
                    hi = 0.0;
                }
            } else {
                let (a, b) = ((0.0 - p0) / dp, (max - p0) / dp);
                lo = lo.max(a.min(b));
                hi = hi.min(a.max(b));
            }
        }
        let mut prefix = vec![0u32];
        if hi > lo {
            let nf = (n.0 as f32, n.1 as f32);
            let steps = (hi - lo).floor() as usize;
            prefix.reserve(steps + 1);
            let mut acc = 0;
            for k in 0..=steps {
                let t = lo + k as f64;
                let (x, y) = (rho * n.0 + t * d.0, rho * n.1 + t * d.1);
                if edges.supports(x as f32, y as f32, nf) {
                    acc += 1;
                }
                prefix.push(acc);
            }
        }
        Line {
            theta,
            rho,
            n,
            t_min: lo,
            prefix,
        }
    }

    fn t_of(&self, p: (f64, f64)) -> f64 {
        -p.0 * self.n.1 + p.1 * self.n.0
    }

    /// `(supported, visible)` pixel counts of the segment between parameters
    /// `a` and `b`.
    fn support(&self, a: f64, b: f64) -> (f64, f64) {
        let steps = self.prefix.len() - 1;
        if steps == 0 {
            return (0.0, 0.0);
        }
        let lo = (a.min(b) - self.t_min).ceil().max(0.0) as usize;
        let hi = ((a.max(b) - self.t_min).floor().max(-1.0) as isize).min(steps as isize - 1);
        if hi < lo as isize {
            return (0.0, 0.0);
        }
        let hi = hi as usize;
        let sup = self.prefix[hi + 1] - self.prefix[lo];
        (sup as f64, (hi + 1 - lo) as f64)
    }

    fn intersect(&self, other: &Line) -> Option<(f64, f64)> {
        let det = self.n.0 * other.n.1 - self.n.1 * other.n.0;
        if det.abs() < 1e-6 {
            return None;
        }
        Some((
            (self.rho * other.n.1 - other.rho * self.n.1) / det,
            (other.rho * self.n.0 - self.rho * other.n.0) / det,
        ))
    }
}

/// Angle between two line normals as undirected lines, in `[0, π/2]`.
fn angle_between(a: f64, b: f64) -> f64 {
    let d = (a - b).rem_euclid(std::f64::consts::PI);
    d.min(std::f64::consts::PI - d)
}

/// Orientation-guided Hough transform; returns the strongest distinct lines.
fn hough_lines(edges: &EdgeMap) -> Vec<Line> {
    let (w, h) = (edges.w, edges.h);
    let diag = ((w * w + h * h) as f64).sqrt().ceil() as i32;
    let rho_bins = (2 * diag + 1) as usize;
    let pi = std::f64::consts::PI;
    let trig: Vec<(f32, f32)> = (0..THETA_BINS)
        .map(|b| {
            let t = b as f64 * pi / THETA_BINS as f64;
            (t.cos() as f32, t.sin() as f32)
        })
        .collect();
    let mut acc = vec![0u32; THETA_BINS * rho_bins];
    for y in 0..h {
        for x in 0..w {
            let i = y * w + x;
            if !edges.edge[i] {
                continue;
            }
            let theta = (edges.gy[i] as f64)
                .atan2(edges.gx[i] as f64)
                .rem_euclid(pi);
            let center = (theta / pi * THETA_BINS as f64).round() as i32;
            for db in -VOTE_SPREAD_BINS..=VOTE_SPREAD_BINS {
                let b = (center + db).rem_euclid(THETA_BINS as i32) as usize;
                let (c, s) = trig[b];
                let rho = (x as f32 * c + y as f32 * s).round() as i32 + diag;
                acc[b * rho_bins + rho as usize] += 1;
            }
        }
    }
    let min_votes = (0.08 * w.min(h) as f64) as u32;
    let mut peaks: Vec<(u32, usize, usize)> = Vec::new();
    for b in 0..THETA_BINS {
        for r in 2..rho_bins - 2 {
            let v = acc[b * rho_bins + r];
            if v < min_votes {
                continue;
            }
            let mut is_max = true;
            'win: for db in -2i32..=2 {
                let bb = (b as i32 + db).rem_euclid(THETA_BINS as i32) as usize;
                for dr in -2i32..=2 {
                    if db == 0 && dr == 0 {
                        continue;
                    }
                    let o = acc[bb * rho_bins + (r as i32 + dr) as usize];
                    if o > v || (o == v && (db, dr) < (0, 0)) {
                        is_max = false;
                        break 'win;
                    }
                }
            }
            if is_max {
                peaks.push((v, b, r));
            }
        }
    }
    peaks.sort_by(|a, b| b.0.cmp(&a.0));
    let mut kept: Vec<(f64, f64)> = Vec::new();
    for (_, b, r) in peaks {
        let theta = b as f64 * pi / THETA_BINS as f64;
        let rho = r as f64 - diag as f64;
        let close = kept.iter().any(|&(t, p)| {
            if angle_between(t, theta) > 2.0f64.to_radians() {
                return false;
            }
            // Near θ = 0/π the same line appears with the opposite ρ.
            let same_dir = (t - theta).abs() < pi / 2.0;
            let dr = if same_dir {
                (p - rho).abs()
            } else {
                (p + rho).abs()
            };
            dr < 6.0
        });
        if !close {
            kept.push((theta, rho));
            if kept.len() == MAX_LINES {
                break;
            }
        }
    }
    kept.into_iter()
        .map(|(theta, rho)| Line::new(theta, rho, edges))
        .collect()
}

struct QuadCandidate {
    /// Corners in pixel-index coordinates of the edge map, in polygon order.
    corners: [(f64, f64); 4],
    /// Supporting lines of the sides corner0→1, 1→2, 2→3, 3→0.
    lines: [(f64, f64); 4],
    score: f64,
    confidence: f32,
}

/// Scores every quad formed by two lines of each orientation family and
/// returns the best one.
fn best_quad(edges: &EdgeMap, lines: &[Line]) -> Option<QuadCandidate> {
    if lines.len() < 4 {
        return None;
    }
    let (w, h) = (edges.w as f64, edges.h as f64);
    let quarter = std::f64::consts::FRAC_PI_4;
    let mut anchors = vec![0.0];
    anchors.push(lines[0].theta);
    let mut candidates: Vec<QuadCandidate> = Vec::new();
    for anchor in anchors {
        let (a_fam, b_fam): (Vec<&Line>, Vec<&Line>) = lines
            .iter()
            .partition(|l| angle_between(l.theta, anchor) < quarter);
        let a_fam: Vec<&Line> = a_fam.into_iter().take(LINES_PER_FAMILY).collect();
        let b_fam: Vec<&Line> = b_fam.into_iter().take(LINES_PER_FAMILY).collect();
        let pairs = |fam: &[&Line]| {
            let mut out = Vec::new();
            for i in 0..fam.len() {
                for j in i + 1..fam.len() {
                    if angle_between(fam[i].theta, fam[j].theta) <= 30f64.to_radians() {
                        out.push((i, j));
                    }
                }
            }
            out
        };
        let a_pairs = pairs(&a_fam);
        let b_pairs = pairs(&b_fam);
        for &(i, j) in &a_pairs {
            for &(k, l) in &b_pairs {
                let sides = [a_fam[i], b_fam[l], a_fam[j], b_fam[k]];
                if let Some(c) = score_quad(&sides, w, h) {
                    candidates.push(c);
                }
            }
        }
    }
    candidates
        .into_iter()
        .max_by(|a, b| a.score.total_cmp(&b.score))
}

/// Sides in polygon order: `sides[0]` and `sides[2]` are opposite, as are
/// `sides[1]` and `sides[3]`.
fn score_quad(sides: &[&Line; 4], w: f64, h: f64) -> Option<QuadCandidate> {
    let mut corners = [(0.0, 0.0); 4];
    for k in 0..4 {
        // Corner k joins side k−1 and side k.
        corners[k] = sides[(k + 3) % 4].intersect(sides[k])?;
        let (x, y) = corners[k];
        if x < -0.3 * w || x > 1.3 * w || y < -0.3 * h || y > 1.3 * h {
            return None;
        }
    }
    // Convex, with every interior angle between 40° and 140°.
    let mut sign = 0.0;
    for k in 0..4 {
        let p = corners[k];
        let a = corners[(k + 3) % 4];
        let b = corners[(k + 1) % 4];
        let (ux, uy) = (a.0 - p.0, a.1 - p.1);
        let (vx, vy) = (b.0 - p.0, b.1 - p.1);
        let cross = ux * vy - uy * vx;
        if cross.abs() < 1e-6 || (sign != 0.0 && cross.signum() != sign) {
            return None;
        }
        sign = cross.signum();
        let cos = (ux * vx + uy * vy) / ((ux * ux + uy * uy).sqrt() * (vx * vx + vy * vy).sqrt());
        if cos.abs() > 40f64.to_radians().cos() {
            return None;
        }
    }
    let area = 0.5
        * (0..4)
            .map(|k| {
                let (a, b) = (corners[k], corners[(k + 1) % 4]);
                a.0 * b.1 - b.0 * a.1
            })
            .sum::<f64>()
            .abs();
    if area < MIN_AREA_FRACTION * w * h {
        return None;
    }
    let (mut score, mut sup_total, mut vis_total, mut perimeter) = (0.0, 0.0, 0.0, 0.0);
    for k in 0..4 {
        let (p, q) = (corners[k], corners[(k + 1) % 4]);
        let line = sides[k];
        let (sup, vis) = line.support(line.t_of(p), line.t_of(q));
        let len = ((p.0 - q.0).powi(2) + (p.1 - q.1).powi(2)).sqrt();
        perimeter += len;
        if vis >= 20.0 && sup / vis < MIN_SIDE_SUPPORT {
            return None;
        }
        score += sup - UNSUPPORTED_PENALTY * (vis - sup);
        sup_total += sup;
        vis_total += vis;
    }
    if vis_total < 0.5 * perimeter {
        return None;
    }
    Some(QuadCandidate {
        corners,
        lines: sides.map(|l| (l.theta, l.rho)),
        score,
        confidence: (sup_total / vis_total.max(1.0)) as f32,
    })
}

/// Fits each side to sub-pixel edge positions near it and intersects the
/// fitted lines. Returns `None` when a fitted side moves a corner further
/// than a few pixels, which means the fit locked onto another edge.
fn refine_sides(
    edges: &EdgeMap,
    corners: &[(f32, f32); 4],
    lines: &[(f64, f64); 4],
) -> Option<[(f32, f32); 4]> {
    let mut fitted = [(0f32, 0f32, 0f32); 4];
    for k in 0..4 {
        let (p, q) = (corners[k], corners[(k + 1) % 4]);
        let (theta, rho) = lines[k];
        let n = (theta.cos() as f32, theta.sin() as f32);
        let len = ((q.0 - p.0).powi(2) + (q.1 - p.1).powi(2)).sqrt();
        let mut pts = Vec::new();
        let steps = len as usize;
        for s in 0..steps {
            let t = s as f32 / steps as f32;
            // Corners curl and get covered by fingers; fit the middle.
            if !(0.06..=0.94).contains(&t) {
                continue;
            }
            let (cx, cy) = (p.0 + t * (q.0 - p.0), p.1 + t * (q.1 - p.1));
            let profile: Vec<f32> = (-4..=4)
                .map(|o| edges.projected(cx + o as f32 * n.0, cy + o as f32 * n.1, n))
                .collect();
            let (imax, &vmax) = profile
                .iter()
                .enumerate()
                .max_by(|a, b| a.1.total_cmp(b.1))
                .expect("nine samples");
            if vmax < edges.threshold || imax == 0 || imax == profile.len() - 1 {
                continue;
            }
            let (a, b, c) = (profile[imax - 1], vmax, profile[imax + 1]);
            let denom = a - 2.0 * b + c;
            let sub = if denom.abs() > 1e-6 {
                0.5 * (a - c) / denom
            } else {
                0.0
            };
            let o = imax as f32 - 4.0 + sub.clamp(-0.5, 0.5);
            pts.push((cx + o * n.0, cy + o * n.1));
        }
        fitted[k] = fit_line(&pts).unwrap_or((n.0, n.1, rho as f32));
    }
    let mut out = [(0f32, 0f32); 4];
    for k in 0..4 {
        let (a, b) = (fitted[(k + 3) % 4], fitted[k]);
        let det = a.0 * b.1 - a.1 * b.0;
        if det.abs() < 1e-6 {
            return None;
        }
        let x = (a.2 * b.1 - b.2 * a.1) / det;
        let y = (b.2 * a.0 - a.2 * b.0) / det;
        let moved = ((x - corners[k].0).powi(2) + (y - corners[k].1).powi(2)).sqrt();
        if moved > 6.0 {
            return None;
        }
        out[k] = (x, y);
    }
    Some(out)
}

/// Total least squares line `(nx, ny, c)` with `nx·x + ny·y = c`, refitted
/// twice without points further than 1.5 px from the previous fit.
fn fit_line(pts: &[(f32, f32)]) -> Option<(f32, f32, f32)> {
    let mut current: Vec<(f32, f32)> = pts.to_vec();
    let mut line = None;
    for _ in 0..3 {
        if current.len() < 8 {
            return line;
        }
        let n = current.len() as f32;
        let mx = current.iter().map(|p| p.0).sum::<f32>() / n;
        let my = current.iter().map(|p| p.1).sum::<f32>() / n;
        let (mut sxx, mut syy, mut sxy) = (0f32, 0f32, 0f32);
        for p in &current {
            let (dx, dy) = (p.0 - mx, p.1 - my);
            sxx += dx * dx;
            syy += dy * dy;
            sxy += dx * dy;
        }
        // Normal = eigenvector of the smaller eigenvalue of the scatter matrix.
        let angle = 0.5 * (2.0 * sxy).atan2(sxx - syy);
        let (nx, ny) = (-angle.sin(), angle.cos());
        let c = nx * mx + ny * my;
        line = Some((nx, ny, c));
        let kept: Vec<(f32, f32)> = current
            .iter()
            .copied()
            .filter(|p| (nx * p.0 + ny * p.1 - c).abs() <= 1.5)
            .collect();
        if kept.len() == current.len() {
            break;
        }
        current = kept;
    }
    line
}

/// Orders four corners clockwise (in image coordinates, y down) starting
/// with the one nearest the image's top-left.
fn order_clockwise(c: [(f32, f32); 4]) -> [(f32, f32); 4] {
    let cx = c.iter().map(|p| p.0).sum::<f32>() / 4.0;
    let cy = c.iter().map(|p| p.1).sum::<f32>() / 4.0;
    let mut v = c.to_vec();
    v.sort_by(|a, b| {
        (a.1 - cy)
            .atan2(a.0 - cx)
            .total_cmp(&(b.1 - cy).atan2(b.0 - cx))
    });
    let start = (0..4)
        .min_by(|&i, &j| (v[i].0 + v[i].1).total_cmp(&(v[j].0 + v[j].1)))
        .expect("four corners");
    [
        v[start],
        v[(start + 1) % 4],
        v[(start + 2) % 4],
        v[(start + 3) % 4],
    ]
}

/// Maps a detection on a copy downscaled by `ratio` back to the full image.
fn scale_detection(mut d: QuadDetection, ratio: f32) -> QuadDetection {
    if ratio == 1.0 {
        return d;
    }
    d.quad = DocumentQuad::from_corners(d.quad.corners().map(|p| DocumentPoint {
        x: (p.x + 0.5) / ratio - 0.5,
        y: (p.y + 0.5) / ratio - 0.5,
    }));
    d
}

#[inline]
fn luma(r: u8, g: u8, b: u8) -> u8 {
    ((77 * r as u32 + 150 * g as u32 + 29 * b as u32 + 128) >> 8) as u8
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scan::synth::{
        SynthCategory, SynthPhoto, char_error_rate, corner_error, f_measure, synth_scan_photo,
    };
    use crate::scan::{CancelToken, ColorMode, FilterParams, ProcessRequest, process_page};
    use std::path::PathBuf;

    fn test_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir()
            .join("okumahane-detect-tests")
            .join(format!("{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn photo(seed: u64) -> SynthPhoto {
        let (w, h) = SynthCategory::of_seed(seed).photo_dims();
        synth_scan_photo(seed, w, h)
    }

    fn save(dir: &Path, name: &str, img: &image::RgbImage) -> String {
        let path = dir.join(name);
        img.save_with_format(&path, image::ImageFormat::Jpeg)
            .unwrap();
        path.to_string_lossy().into_owned()
    }

    fn diag(w: u32, h: u32) -> f32 {
        ((w as f32).powi(2) + (h as f32).powi(2)).sqrt()
    }

    fn percentile(sorted: &[f32], q: f32) -> f32 {
        let idx = ((sorted.len() - 1) as f32 * q).round() as usize;
        sorted[idx]
    }

    #[test]
    fn classic_detector_meets_corner_targets_on_synthetic_set() {
        let dir = test_dir("corner-targets");
        let mut errors = Vec::new();
        let mut fallbacks = 0;
        let mut log = Vec::new();
        for seed in 1..=40u64 {
            let p = photo(seed);
            let path = save(&dir, &format!("{seed}.jpg"), &p.rgb);
            let found = detect_page_quad(None, path, false).unwrap();
            let err = corner_error(&p.truth, &found.quad) / diag(p.rgb.width(), p.rgb.height());
            if found.source == QuadSource::Fallback {
                fallbacks += 1;
            }
            log.push(format!(
                "seed {seed} {}: {:.2}% {:?} {:?}",
                p.category.name(),
                err * 100.0,
                found.source,
                found.quality
            ));
            errors.push(err * 100.0);
        }
        errors.sort_by(f32::total_cmp);
        let median = percentile(&errors, 0.5);
        let p95 = percentile(&errors, 0.95);
        eprintln!(
            "{}\nmedian {median:.2}% p95 {p95:.2}% fallbacks {fallbacks}",
            log.join("\n")
        );
        assert!(
            median <= 1.5,
            "median corner error {median:.2}% of diagonal"
        );
        assert!(
            p95 <= 4.0,
            "95th percentile corner error {p95:.2}% of diagonal"
        );
        assert!(
            fallbacks <= 2,
            "{fallbacks} photos fell back to the inset quad"
        );
    }

    #[test]
    fn no_document_falls_back_to_inset() {
        // Fine random texture without any straight page edge.
        let (w, h) = (900u32, 1200u32);
        let mut state = 0x1234_5678u32;
        let img = image::RgbImage::from_fn(w, h, |x, y| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            let n = (state % 30) as f32;
            let wave = 20.0 * ((x as f32 / 37.0).sin() * (y as f32 / 53.0).cos());
            let v = (120.0 + n + wave) as u8;
            image::Rgb([v, (v as f32 * 0.9) as u8, (v as f32 * 0.8) as u8])
        });
        let dir = test_dir("no-document");
        let found = detect_page_quad(None, save(&dir, "plain.jpg", &img), false).unwrap();
        assert_eq!(found.source, QuadSource::Fallback);
        assert_eq!(found.quality, QuadQuality::Bad);
        let c = found.quad.corners();
        let expect = [(45.0, 60.0), (855.0, 60.0), (855.0, 1140.0), (45.0, 1140.0)];
        for (p, (ex, ey)) in c.iter().zip(expect) {
            assert!((p.x - ex).abs() < 1.0 && (p.y - ey).abs() < 1.0, "{c:?}");
        }
        let live = detect_quad_rgba(vec![0; 10], 4, 4);
        assert_eq!(live.source, QuadSource::Fallback);
    }

    #[test]
    fn model_missing_uses_classic() {
        let p = photo(8);
        assert_eq!(p.category, SynthCategory::Wood);
        let dir = test_dir("model-missing");
        let path = save(&dir, "page.jpg", &p.rgb);
        let found = detect_page_quad(None, path.clone(), true).unwrap();
        assert_eq!(found.source, QuadSource::Classic);
        let catalog = crate::book_translate::test_support::catalog_handle(
            &crate::book_translate::test_support::empty_base_dir(),
        );
        let found = detect_page_quad(Some(catalog), path, true).unwrap();
        assert_eq!(found.source, QuadSource::Classic);
        let d = diag(p.rgb.width(), p.rgb.height());
        assert!(corner_error(&p.truth, &found.quad) / d < 0.02);
    }

    #[test]
    fn quad_is_in_original_pixels() {
        let p = photo(6);
        assert_eq!(p.category, SynthCategory::BookSpread);
        let big =
            image::imageops::resize(&p.rgb, 4000, 3000, image::imageops::FilterType::Triangle);
        let sx = 4000.0 / p.rgb.width() as f32;
        let sy = 3000.0 / p.rgb.height() as f32;
        let truth = DocumentQuad::from_corners(p.truth.corners().map(|c| DocumentPoint {
            x: c.x * sx,
            y: c.y * sy,
        }));
        let dir = test_dir("original-pixels");
        let found = detect_page_quad(None, save(&dir, "big.jpg", &big), false).unwrap();
        assert_eq!(found.source, QuadSource::Classic);
        let err = corner_error(&truth, &found.quad);
        assert!(
            err / diag(4000, 3000) < 0.02,
            "corner error {err} px at 4000x3000"
        );
        let live = detect_quad_rgba(
            p.rgb
                .pixels()
                .flat_map(|q| [q[0], q[1], q[2], 255])
                .collect(),
            p.rgb.width(),
            p.rgb.height(),
        );
        assert_eq!(live.source, QuadSource::Classic);
        assert!(corner_error(&p.truth, &live.quad) / diag(p.rgb.width(), p.rgb.height()) < 0.02);
    }

    #[test]
    fn classic_quad_reports_pixels_of_its_input_and_support() {
        let p = photo(16);
        let gray = image::DynamicImage::ImageRgb8(p.rgb.clone()).into_luma8();
        let (quad, score) = classic_quad(&gray).expect("page found");
        let d = diag(p.rgb.width(), p.rgb.height());
        assert!(corner_error(&p.truth, &quad) / d < 0.01);
        assert!((0.5..=1.0).contains(&score), "score {score}");
        // Clockwise from the corner nearest the image origin.
        let c = quad.corners();
        assert!(
            c[0].x + c[0].y <= c.iter().map(|q| q.x + q.y).fold(f32::INFINITY, f32::min) + 1e-3
        );
        let cross = (c[1].x - c[0].x) * (c[2].y - c[0].y) - (c[1].y - c[0].y) * (c[2].x - c[0].x);
        assert!(cross > 0.0, "corners are not clockwise: {c:?}");
    }

    fn process(
        p: &SynthPhoto,
        quad: &DocumentQuad,
        mode: ColorMode,
        dir: &Path,
        name: &str,
    ) -> GrayImage {
        let input = save(dir, &format!("{name}.jpg"), &p.rgb);
        let output = dir
            .join(format!("{name}.out"))
            .to_string_lossy()
            .into_owned();
        process_page(
            ProcessRequest {
                original_path: input,
                quad: quad.clone(),
                rotation_quarters: 0,
                mode,
                params: FilterParams {
                    brightness: 0.0,
                    contrast: 1.0,
                    sharpness: 0.5,
                    shadow_removal: true,
                    denoise: true,
                    deskew: true,
                },
                output_path: output.clone(),
            },
            CancelToken::new(),
        )
        .unwrap();
        image::ImageReader::open(&output)
            .unwrap()
            .with_guessed_format()
            .unwrap()
            .decode()
            .unwrap()
            .into_luma8()
    }

    #[test]
    fn bw_f_measure_on_shadowed_synthetic() {
        // Shadowed photos whose page content is fully visible, processed with
        // the true quad so the score measures shadow removal and
        // binarization rather than corner placement.
        let dir = test_dir("bw-f");
        let mut scores = Vec::new();
        let mut seed = 0u64;
        while scores.len() < 10 {
            seed += 1;
            if !SynthCategory::of_seed(seed).flat_and_whole() {
                continue;
            }
            let (w, h) = SynthCategory::of_seed(seed).phone_dims();
            let p = synth_scan_photo(seed, w, h);
            if !p.shadowed {
                continue;
            }
            let out = process(
                &p,
                &p.truth,
                ColorMode::BlackWhite,
                &dir,
                &format!("{seed}"),
            );
            let f = f_measure(&p.clean, &out);
            eprintln!("seed {seed} {}: F {f:.3}", p.category.name());
            scores.push(f);
        }
        // Dataset F-measure is the mean over pages. A defocused photo blurs
        // strokes wider than they were printed, which no threshold undoes,
        // so single pages may score lower; the floor catches a page whose
        // binarization collapsed.
        let mean = scores.iter().sum::<f64>() / scores.len() as f64;
        let worst = scores.iter().cloned().fold(f64::INFINITY, f64::min);
        assert!(mean >= 0.90, "mean F-measure {mean:.3} in {scores:?}");
        assert!(worst >= 0.80, "lowest F-measure {worst:.3} in {scores:?}");
    }

    /// Reads synthetic photos with the Latin v5 recognizer found under
    /// `OKUMAHANE_OCR_MODELS`, once as photographed and once after detection
    /// and gray processing, and compares character error rates. The photos
    /// are 1200 × 1600, a page shot from some distance, where perspective and
    /// small text make the raw photo hard to read.
    #[test]
    #[ignore = "needs local OCR models"]
    fn printed_ocr_cer_drops_after_processing() {
        use crate::book_ocr::{LatinV5Models, ocr_page_lines};
        let base =
            PathBuf::from(std::env::var("OKUMAHANE_OCR_MODELS").expect("OKUMAHANE_OCR_MODELS"));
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
        let catalog = crate::book_translate::test_support::catalog_handle(
            &crate::book_translate::test_support::empty_base_dir(),
        );
        let read = |img: &image::RgbImage| -> String {
            let rgba: Vec<u8> = img.pixels().flat_map(|q| [q[0], q[1], q[2], 255]).collect();
            let mut lines = ocr_page_lines(
                catalog.clone(),
                rgba.as_ptr() as u64,
                img.width(),
                img.height(),
                Some("tr".into()),
                Some(models.clone()),
            )
            .expect("ocr");
            lines.sort_by(|a, b| (a.y0 + a.y1).total_cmp(&(b.y0 + b.y1)));
            lines
                .iter()
                .map(|l| l.text.as_str())
                .collect::<Vec<_>>()
                .join("\n")
        };
        let dir = test_dir("ocr-cer");
        let (mut raw_total, mut processed_total) = (0.0, 0.0);
        let seeds = [1u64, 2, 3, 9, 10, 11];
        for seed in seeds {
            let p = photo(seed);
            let path = save(&dir, &format!("{seed}-in.jpg"), &p.rgb);
            let found = detect_page_quad(None, path, false).unwrap();
            let out = process(&p, &found.quad, ColorMode::Gray, &dir, &format!("{seed}"));
            let out = image::DynamicImage::ImageLuma8(out).into_rgb8();
            let (raw_text, processed_text) = (read(&p.rgb), read(&out));
            let raw = char_error_rate(&p.text, &raw_text);
            let processed = char_error_rate(&p.text, &processed_text);
            eprintln!(
                "seed {seed} {}: CER raw {raw:.3} processed {processed:.3} (chars truth {}, raw {}, processed {})",
                p.category.name(),
                p.text.chars().count(),
                raw_text.chars().count(),
                processed_text.chars().count()
            );
            raw_total += raw;
            processed_total += processed;
        }
        let n = seeds.len() as f64;
        eprintln!(
            "mean CER raw {:.3} processed {:.3}",
            raw_total / n,
            processed_total / n
        );
        assert!(processed_total < raw_total);
    }
}
