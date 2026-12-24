//! Page corner detection for scanned photos.
//!
//! `detect_page_quad` tries, in order: the DocAligner model (only when the
//! caller asks for it and its pack is installed), the classic edge detector,
//! and the whole photo. The classic detector is the default path: it needs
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
use super::enhance::{decode_capped_sized, downscale_area};
use crate::uniffi_catalog::CatalogHandle;

/// Long side of the copy every detector looks at.
pub const DETECT_LONG_SIDE: u32 = 1024;
/// Long side of the copy the classic detector works on.
const CLASSIC_LONG_SIDE: u32 = 640;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum QuadSource {
    /// DocAligner model, refined to image edges.
    Model,
    /// Classic edge and line detector.
    Classic,
    /// No page outline was found; the quad is the whole photo, so nothing
    /// is cropped until the user moves the corners.
    Fallback,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct QuadDetection {
    /// Page corners in pixels of the image the caller passed.
    pub quad: DocumentQuad,
    pub source: QuadSource,
    /// Edge support of the quad as graded by `refine_quad_with_quality`;
    /// always `Bad` for `Fallback`. For `Classic` the grade says that image
    /// edges run along every side, not that the quad is the page: a sheet
    /// under the page or a line next to a curled corner can give a wrong
    /// quad graded `Good`. A quad with a side that has paper-like brightness
    /// on its outer side (a printed box, a table or a figure on a page that
    /// fills the frame) is never graded better than `Weak`. Callers show
    /// the quad to the user for every capture and never accept it unseen.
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
    let (rgb, ratio, (full_w, full_h)) =
        decode_capped_sized(Path::new(&image_path), DETECT_LONG_SIDE)?;
    let (w, h) = rgb.dimensions();
    let model = catalog.as_deref().filter(|_| use_model);
    let detection = detect_rgb(rgb.as_raw(), w, h, model);
    // The fallback is built on the full image so its corners are exactly
    // the outermost pixels, free of the rounding of the capped copy.
    if detection.source == QuadSource::Fallback {
        return Ok(fallback(full_w, full_h));
    }
    Ok(scale_detection(detection, ratio))
}

/// Classic detector on an RGBA frame, for the live camera preview. A buffer
/// whose length does not match `width × height × 4`, or a frame too small to
/// hold a page, yields the fallback quad.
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

/// Model, then classic, then the whole frame on an RGB buffer.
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
    match catalog.session().detect_document_quad(rgba, w, h) {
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
        quad: frame_quad(w, h),
        source: QuadSource::Fallback,
        quality: QuadQuality::Bad,
    }
}

/// The whole image: its outermost pixel centres in pixel-index
/// coordinates, so every corner lies inside `[0, w-1] x [0, h-1]`. A page
/// that fills the frame shows no outline, and any inset would cut off text
/// running close to the photo border, so the fallback keeps everything and
/// leaves the crop to the user.
pub(crate) fn frame_quad(w: u32, h: u32) -> DocumentQuad {
    let (x1, y1) = (w.saturating_sub(1) as f32, h.saturating_sub(1) as f32);
    DocumentQuad::from_corners([
        DocumentPoint { x: 0.0, y: 0.0 },
        DocumentPoint { x: x1, y: 0.0 },
        DocumentPoint { x: x1, y: y1 },
        DocumentPoint { x: 0.0, y: y1 },
    ])
}

/// Classic detector: the page quad in pixel-index coordinates of `gray`, with
/// corners clockwise from the one nearest the origin, and a
/// confidence in `[0, 1]` (the share of the quad's visible outline that lies
/// on image edges). `None` when no quad covering at least 20 % of the image
/// has edge support graded better than `Bad` and fewer than two sides drawn
/// on the paper (printed lines or figure edges).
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
    // A very elongated frame shrinks to a few pixels across, too thin for
    // the gradient and edge windows and for any page.
    if sw < 16 || sh < 16 {
        return None;
    }
    let edges = EdgeMap::new(&small);
    let lines = hough_lines(&edges);
    let best = best_quad(&edges, &lines)?;
    let corners = best.corners.map(|c| (c.0 as f32, c.1 as f32));
    let refined = refine_sides(&edges, &corners, &best.lines).unwrap_or(corners);

    let mut quality = grade(&edges, &refined);
    if quality == QuadQuality::Bad {
        return None;
    }
    // A side with paper outside, an open edge or a line on even paper may be
    // a cut through the page, so such a quad is never auto-accepted.
    let doubtful =
        best.paper_sides > 0 || best.open_edge || best.faint_lines > 0 || best.even_lines > 0;
    if doubtful && quality == QuadQuality::Good {
        quality = QuadQuality::Weak;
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
        let median = sorted.get(sorted.len() / 2).copied().unwrap_or(0.0);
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
    /// Visible sides with paper-like brightness on their outer side.
    paper_sides: usize,
    /// See `SideCheck::open_edge`.
    open_edge: bool,
    /// See `SideCheck::faint_lines`.
    faint_lines: usize,
    /// See `SideCheck::even_lines`.
    even_lines: usize,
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
    // The strongest outline is not always the page: on a page that fills
    // the frame, a printed table, box or figure is the strongest rectangle.
    // A candidate with two or more sides drawn on the paper (printed lines,
    // text block outlines, or figure edges inside a printed page) is not
    // the page.
    candidates.sort_by(|a, b| b.score.total_cmp(&a.score));
    let mut checked = candidates
        .into_iter()
        .take(MAX_CHECKED_CANDIDATES)
        .filter_map(|mut c| {
            let check = paper_outside_sides(edges, &c.corners)?;
            c.paper_sides = check.paper_sides;
            c.open_edge = check.open_edge;
            c.faint_lines = check.faint_lines;
            c.even_lines = check.even_lines;
            (c.paper_sides < 2).then_some(c)
        });
    let best = checked.next()?;
    if best.paper_sides == 0 && best.faint_lines == 0 {
        return Some(best);
    }
    // A side drawn on paper suggests a figure or text block inside the
    // page, and a faint line with the same paper on both sides may be a
    // thin printed rule; an outline around it with no such side and nearly
    // the same edge support is the page. An outline with clearly weaker
    // support (the page together with a sheet under it) is not preferred.
    let enclosing = checked.find(|c| {
        c.paper_sides == 0
            && c.faint_lines == 0
            && c.confidence >= best.confidence - ENCLOSING_SUPPORT_MARGIN
            && encloses(&c.corners, &best.corners)
    });
    Some(enclosing.unwrap_or(best))
}

/// True when every corner of `inner` lies inside the convex quad `outer`
/// or within a pixel of it.
fn encloses(outer: &[(f64, f64); 4], inner: &[(f64, f64); 4]) -> bool {
    let area2 = (0..4)
        .map(|k| {
            let (a, b) = (outer[k], outer[(k + 1) % 4]);
            a.0 * b.1 - b.0 * a.1
        })
        .sum::<f64>();
    let orient = area2.signum();
    inner.iter().all(|&(x, y)| {
        (0..4).all(|k| {
            let (a, b) = (outer[k], outer[(k + 1) % 4]);
            let len = ((b.0 - a.0).powi(2) + (b.1 - a.1).powi(2)).sqrt().max(1e-9);
            let cross = (b.0 - a.0) * (y - a.1) - (b.1 - a.1) * (x - a.0);
            orient * cross / len >= -1.0
        })
    })
}

/// Largest drop in edge support (share of the outline on edges) accepted
/// for an outline enclosing a candidate that has a side drawn on paper.
const ENCLOSING_SUPPORT_MARGIN: f32 = 0.1;
/// Candidates, strongest first, that are checked for paper on their outer
/// side before the detector gives up.
const MAX_CHECKED_CANDIDATES: usize = 400;
/// Distances, in pixels of the classic copy, across a quad side at which
/// the surface on each side is sampled. The brightest sample stands for
/// the surface, so text or a figure crossing the band does not darken it,
/// and the band reaches past a text line into the paper beyond.
const SURFACE_OFFSETS: [f64; 15] = [
    2.5, 4.0, 5.5, 7.0, 8.5, 10.0, 11.5, 13.0, 14.5, 16.0, 17.5, 19.0, 20.5, 22.0, 23.5,
];
/// Log-intensity units (about 0.83 per grey level near paper white) by
/// which the surfaces on the two sides of a page edge differ at least.
/// Sides with less difference have the same paper on both sides.
const SURFACE_STEP: f32 = 8.0;
/// Log-intensity units by which a printed stroke is darker than the paper
/// around it.
const STROKE_DEPTH: f32 = 20.0;
/// Log-intensity units by which ink is darker than the paper around it,
/// even in shadow: about a third darker. Wood grain, fabric and paper
/// texture stay well above this.
const INK_DEPTH: f32 = 80.0;
/// Log-intensity units by which a printed rule or box line is darker than
/// the paper right beside it. The thin shadow along the edge of a page
/// lying on paper of the same brightness stays below this depth.
const PRINTED_LINE_DEPTH: f32 = 40.0;
/// A faint line: same paper on both sides to within this share of
/// `SURFACE_STEP`, and at least `FAINT_LINE_DEPTH` darker than the paper
/// beside it. A page lying on a slightly darker desk shows a small step at
/// its edge instead; a 1-2 px printed line shrinks to about this depth at
/// the classic copy's scale.
const FAINT_LINE_EVEN: f32 = 0.3;
const FAINT_LINE_DEPTH: f32 = 20.0;
/// Least depth of a line along a side with even paper on both sides that
/// keeps the quad from a Good grade. Plain paper along a side stays below
/// it; a pale 2-3 px printed rule at the classic copy's scale reaches it.
const EVEN_LINE_DEPTH: f32 = 8.0;
/// Distances across a quad side, in pixels of the classic copy, at which
/// a printed line along the side is looked for (the darkest sample), and
/// at which the paper right beside it is sampled (the brightest sample).
/// A printed line has paper right next to it; the soft shadow a page
/// casts along its edge is wider than the flank distance.
const SIDE_CORE_OFFSETS: [f64; 5] = [-1.5, -0.75, 0.0, 0.75, 1.5];
const SIDE_FLANK_OFFSETS: [f64; 4] = [2.5, 3.5, 4.5, 5.5];
/// Band outside a quad side, in pixels of the classic copy, searched for
/// printed text, sampled every `OUTER_BAND_STEP` px from `OUTER_BAND_START`.
/// It reaches at least `OUTER_BAND_MIN_REACH` (a text line and the gap
/// before the next one) and otherwise `OUTER_BAND_REACH` of the quad's
/// shortest side: a figure or a text block on a page is set apart from
/// the body text by whitespace that grows with its size.
const OUTER_BAND_START: f64 = 6.5;
const OUTER_BAND_STEP: f64 = 1.5;
const OUTER_BAND_MIN_REACH: f64 = 42.5;
const OUTER_BAND_REACH: f64 = 0.5;

/// Samples of the outer band up to `OUTER_BAND_MIN_REACH`.
fn band_offsets_near() -> usize {
    ((OUTER_BAND_MIN_REACH - OUTER_BAND_START) / OUTER_BAND_STEP).floor() as usize + 1
}
/// Shortest part of the band, in samples, that must lie inside the photo.
const OUTER_BAND_MIN_SAMPLES: usize = 13;
/// Half-width, in pixels of the classic copy, of the profile across a side
/// that shows how its brightness changes.
const STEP_PROFILE_REACH: i32 = 20;
/// Share of the step, and least log-intensity units, by which the profile
/// across a side must dip below its darker level to show the shadow line a
/// page casts along its own edge.
const CAST_SHADOW_DIP: f32 = 0.15;
const CAST_SHADOW_MIN_DIP: f32 = 3.0;
/// Share of a side's positions where print lies right beside the side on
/// both of its sides, so the side cuts through printed lines. A page edge
/// has the page's margin on its inner side.
const PRINT_CROSSING_SHARE: f64 = 0.05;
/// Share of a side's positions with no edge and the same paper-bright
/// surface on both sides above which the side runs across blank paper. A
/// page edge separates the page from another surface all along, apart
/// from fingers and curled corners, which are not paper-bright on both
/// sides.
const BLANK_RUN_SHARE: f64 = 0.25;
/// Share of a side's positions whose outer band spans at least `INK_DEPTH`
/// from its darkest to its brightest sample for the surface beyond the side
/// to count as varied as a printed picture. Desks, cloth and shadows vary
/// less over that distance.
const TEXTURED_OUTSIDE_SHARE: f64 = 0.5;
/// Share of a side's positions whose outer band crosses a printed stroke
/// for the outside of that side to count as printed paper.
const PRINTED_OUTSIDE_SHARE: f64 = 0.05;

/// Counts the visible sides of `corners` that are drawn on a printed page
/// rather than cut out of the scene. A page edge separates the paper from
/// another surface; a side with paper inside and a darker surface outside
/// is one, whatever lies beyond it. A printed rule or box line is a dark
/// line with the same paper on both sides, and always counts. A side with
/// the same paper on both sides (the outline of a block of text) or with
/// the darker surface inside (a figure) counts only when one such side has
/// printed text in the band beyond it, which places the quad inside a
/// printed page. A side with print right beside it on both of its sides
/// cuts through printed lines and always counts. Without print around it,
/// a quad with a darker inside is a cream, grey or shadowed page on a
/// brighter surface. Each side is sampled along its middle 80 % and
/// compared by medians. Sides with too few samples inside the photo are
/// not counted. `None` when a side has different surfaces on its two
/// sides, print on both of them, the same brightness step continuing past
/// the quad's corners and no shadow line along it: that side is a lighting
/// boundary across one printed page, so the quad is not a page.
fn paper_outside_sides(edges: &EdgeMap, corners: &[(f64, f64); 4]) -> Option<SideCheck> {
    let (w, h) = (edges.w as f64, edges.h as f64);
    let at = |x: f64, y: f64| -> Option<f32> {
        let (xi, yi) = (x.round(), y.round());
        (xi >= 0.0 && yi >= 0.0 && xi < w && yi < h)
            .then(|| edges.smooth[yi as usize * edges.w + xi as usize])
    };
    let cx = corners.iter().map(|c| c.0).sum::<f64>() / 4.0;
    let cy = corners.iter().map(|c| c.1).sum::<f64>() / 4.0;
    let median = |v: &mut Vec<f32>| {
        v.sort_by(f32::total_cmp);
        v[v.len() / 2]
    };
    let (mut printed_lines, mut same_paper, mut darker_inside) = (0, 0, 0);
    let (mut faint_lines, mut even_lines) = (0, 0);
    let (mut printed_outside, mut printed_far) = (false, false);
    let mut open_edge = false;
    let near_samples = band_offsets_near();
    let shortest = (0..4)
        .map(|k| {
            let (p, q) = (corners[k], corners[(k + 1) % 4]);
            ((q.0 - p.0).powi(2) + (q.1 - p.1).powi(2)).sqrt()
        })
        .fold(f64::INFINITY, f64::min);
    let reach = (OUTER_BAND_REACH * shortest).max(OUTER_BAND_MIN_REACH);
    let band_offsets: Vec<f64> = (0..)
        .map(|j| OUTER_BAND_START + j as f64 * OUTER_BAND_STEP)
        .take_while(|&o| o <= reach)
        .collect();
    let reach_steps = 2 * STEP_PROFILE_REACH as usize + 1;
    for k in 0..4 {
        let (p, q) = (corners[k], corners[(k + 1) % 4]);
        let len = ((q.0 - p.0).powi(2) + (q.1 - p.1).powi(2)).sqrt();
        if len < 1.0 {
            continue;
        }
        let mut n = (-(q.1 - p.1) / len, (q.0 - p.0) / len);
        let mid = ((p.0 + q.0) / 2.0, (p.1 + q.1) / 2.0);
        if n.0 * (cx - mid.0) + n.1 * (cy - mid.1) < 0.0 {
            n = (-n.0, -n.1);
        }
        let (mut core, mut inner, mut outer) = (Vec::new(), Vec::new(), Vec::new());
        let mut beside = Vec::new();
        // Samples across the side at each whole-pixel offset, inner side
        // positive, for the sharpness of its brightness step.
        let mut across: Vec<Vec<f32>> = vec![Vec::new(); reach_steps];
        let (mut band_seen, mut band_printed) = (0usize, 0usize);
        let (mut band_printed_far, mut band_textured) = (0usize, 0usize);
        // Bands on both sides with ink much darker than the surface around
        // it: print, as opposed to wood grain or fabric texture.
        let (mut ink_out, mut ink_in, mut ink_seen) = (0usize, 0usize, 0usize);
        let (mut crossed, mut cross_seen) = (0usize, 0usize);
        // Positions with the same paper-bright surface on both sides and no
        // edge on the side: (inner surface, outer surface, supported).
        let mut blank: Vec<(f32, f32, bool)> = Vec::new();
        let flank_ink = |bx: f64, by: f64, sign: f64| {
            SIDE_FLANK_OFFSETS
                .iter()
                .filter_map(|&o| at(bx + sign * o * n.0, by + sign * o * n.1))
                .reduce(f32::min)
        };
        let surface_at = |bx: f64, by: f64, sign: f64| {
            SURFACE_OFFSETS
                .iter()
                .filter_map(|&o| at(bx + sign * o * n.0, by + sign * o * n.1))
                .reduce(f32::max)
        };
        // Print crossing the side is looked for along its whole length:
        // the rows a text block outline cuts may lie near its ends.
        let full_steps = (len / 2.0) as usize;
        for s in 0..full_steps {
            let t = 0.02 + 0.96 * s as f64 / full_steps.max(1) as f64;
            let (bx, by) = (p.0 + t * (q.0 - p.0), p.1 + t * (q.1 - p.1));
            if let (Some(i), Some(o), Some(ki), Some(ko)) = (
                surface_at(bx, by, 1.0),
                surface_at(bx, by, -1.0),
                flank_ink(bx, by, 1.0),
                flank_ink(bx, by, -1.0),
            ) {
                cross_seen += 1;
                crossed += (i - ki >= STROKE_DEPTH && o - ko >= STROKE_DEPTH) as usize;
            }
        }
        let steps = (len / 2.0) as usize;
        for s in 0..steps {
            let t = 0.1 + 0.8 * s as f64 / steps.max(1) as f64;
            let (bx, by) = (p.0 + t * (q.0 - p.0), p.1 + t * (q.1 - p.1));
            let sample = |o: f64| at(bx + o * n.0, by + o * n.1);
            let surface = |sign: f64| {
                SURFACE_OFFSETS
                    .iter()
                    .filter_map(|&o| sample(sign * o))
                    .reduce(f32::max)
            };
            let line = SIDE_CORE_OFFSETS
                .iter()
                .filter_map(|&o| sample(o))
                .reduce(f32::min);
            let flank = |sign: f64| {
                SIDE_FLANK_OFFSETS
                    .iter()
                    .filter_map(|&o| sample(sign * o))
                    .reduce(f32::max)
            };
            if let (Some(c), Some(i), Some(o), Some(fi), Some(fo)) =
                (line, surface(1.0), surface(-1.0), flank(1.0), flank(-1.0))
            {
                core.push(c);
                inner.push(i);
                outer.push(o);
                beside.push(fi.min(fo));
                let normal = (n.0 as f32, n.1 as f32);
                blank.push((i, o, edges.supports(bx as f32, by as f32, normal)));
            }
            if s % 2 == 0 {
                let profile: Option<Vec<f32>> = (-STEP_PROFILE_REACH..=STEP_PROFILE_REACH)
                    .map(|o| sample(o as f64))
                    .collect();
                if let Some(profile) = profile {
                    for (column, v) in across.iter_mut().zip(profile) {
                        column.push(v);
                    }
                }
            }
            let band: Vec<f32> = band_offsets.iter().map_while(|&o| sample(-o)).collect();
            if band.len() >= OUTER_BAND_MIN_SAMPLES {
                band_seen += 1;
                let lo = band.iter().copied().fold(f32::MAX, f32::min);
                let hi = band.iter().copied().fold(f32::MIN, f32::max);
                band_textured += (hi - lo >= INK_DEPTH) as usize;
                if has_stroke(&band[..band.len().min(near_samples)]) {
                    band_printed += 1;
                }
                if has_stroke(&band) {
                    band_printed_far += 1;
                }
                let inward: Vec<f32> = band_offsets.iter().map_while(|&o| sample(o)).collect();
                if inward.len() >= OUTER_BAND_MIN_SAMPLES {
                    ink_seen += 1;
                    ink_out += has_dip(&band, INK_DEPTH) as usize;
                    ink_in += has_dip(&inward, INK_DEPTH) as usize;
                }
            }
        }
        if inner.len() < 10 {
            continue;
        }
        let (c, i, o) = (median(&mut core), median(&mut inner), median(&mut outer));
        let paper_beside = median(&mut beside);
        let printed = |seen: usize, hits: usize| {
            seen >= 10 && hits as f64 >= PRINTED_OUTSIDE_SHARE * seen as f64
        };
        let outside_printed = printed(band_seen, band_printed);
        if (o - i).abs() >= SURFACE_STEP
            && printed(ink_seen, ink_out)
            && printed(ink_seen, ink_in)
            && across[0].len() >= 10
        {
            // A high percentile at each offset is the paper level there:
            // a text line parallel to the side darkens most positions at
            // its offsets, which a median would take for the surface.
            let profile: Vec<f32> = across
                .iter_mut()
                .map(|column| {
                    column.sort_by(f32::total_cmp);
                    column[column.len() * 9 / 10]
                })
                .collect();
            // The same brightness step running on past an end of the side
            // crosses the desk too: a lighting boundary, not an outline.
            let continues = [(-0.15, -0.03), (1.03, 1.15)].iter().any(|&(t0, t1)| {
                let mut steps_beyond: Vec<f32> = Vec::new();
                let count = ((t1 - t0) * len / 2.0).max(1.0) as usize;
                for s in 0..=count {
                    let t = t0 + (t1 - t0) * s as f64 / count as f64;
                    let (bx, by) = (p.0 + t * (q.0 - p.0), p.1 + t * (q.1 - p.1));
                    if let (Some(bi), Some(bo)) =
                        (surface_at(bx, by, 1.0), surface_at(bx, by, -1.0))
                    {
                        steps_beyond.push(bo - bi);
                    }
                }
                steps_beyond.len() >= 5 && {
                    let step = median(&mut steps_beyond);
                    step.signum() == (o - i).signum() && step.abs() >= SURFACE_STEP
                }
            });
            if continues && !dips_below_darker_side(&profile) {
                // Print on both sides, no shadow line along the side, and
                // the step continues beyond the quad: one printed page, lit
                // differently on the two sides.
                return None;
            }
        }
        if o - i <= -SURFACE_STEP {
            // Paper inside, a darker surface outside: a page edge, unless
            // the same printed page continues beyond it (checked above) or
            // the page's own edges run on past both of its ends, as they
            // do along a picture printed to the edge of the page.
            let before = corners[(k + 3) % 4];
            let after = corners[(k + 2) % 4];
            if band_seen >= 10
                && band_textured as f64 >= TEXTURED_OUTSIDE_SHARE * band_seen as f64
                && (edge_continues(edges, before, p) || edge_continues(edges, after, q))
            {
                open_edge = true;
            }
            continue;
        }
        // Paper level of the quad's inside along this side.
        let paper = {
            let mut v: Vec<f32> = blank.iter().map(|b| b.0).collect();
            v.sort_by(f32::total_cmp);
            v[v.len() * 9 / 10]
        };
        let blank_run = blank
            .iter()
            .filter(|&&(bi, bo, supported)| {
                !supported && (bo - bi).abs() < SURFACE_STEP && bi.min(bo) >= paper - SURFACE_STEP
            })
            .count();
        if crossed as f64 >= PRINT_CROSSING_SHARE * cross_seen as f64 {
            // Print runs on across the side: the outline of a text block
            // or a figure drawn through the lines beside it.
            printed_lines += 1;
        } else if blank_run as f64 >= BLANK_RUN_SHARE * blank.len() as f64 {
            // A stretch of the side has no edge and the same paper on both
            // sides: the side extends a figure's outline across blank paper.
            printed_lines += 1;
        } else if o - i < SURFACE_STEP {
            if paper_beside - c >= PRINTED_LINE_DEPTH {
                printed_lines += 1;
            } else {
                same_paper += 1;
                let even = (o - i).abs() < FAINT_LINE_EVEN * SURFACE_STEP;
                if even && paper_beside - c >= FAINT_LINE_DEPTH {
                    faint_lines += 1;
                }
                if even && paper_beside - c >= EVEN_LINE_DEPTH {
                    even_lines += 1;
                }
            }
        } else {
            darker_inside += 1;
        }
        printed_outside |= outside_printed;
        printed_far |= printed(band_seen, band_printed_far);
    }
    // Print close beyond a side places the quad inside a printed page.
    // Print further out only does so for a darker inside (a figure set
    // apart by whitespace): the outline of a page lying on a printed sheet
    // has that sheet's text further out.
    let paper_sides = if printed_outside {
        printed_lines + same_paper + darker_inside
    } else if printed_far {
        printed_lines + darker_inside
    } else {
        printed_lines
    };
    Some(SideCheck {
        paper_sides,
        faint_lines,
        even_lines,
        open_edge,
    })
}

/// Outcome of `paper_outside_sides` for a quad that may be a page.
struct SideCheck {
    /// Visible sides drawn on a printed page.
    paper_sides: usize,
    /// Sides with the same paper level on both sides and a line along them
    /// that is darker than the paper beside it but not dark enough for a
    /// printed rule at the classic copy's scale: a thin printed line such
    /// as a notebook's margin rule, or the shadow line of a page on paper
    /// of the same brightness.
    faint_lines: usize,
    /// Sides with the same paper level on both sides and a line along them
    /// at least `EVEN_LINE_DEPTH` darker than the paper beside it. This
    /// includes the faint lines and also pale printed lines, such as a
    /// pink margin rule, that shrink below `FAINT_LINE_DEPTH`. Such a side
    /// may lie on the page, so the quad is graded no better than Weak.
    even_lines: usize,
    /// A side looks like a page edge (paper inside, a darker surface
    /// outside), but the surface beyond it is as varied as a printed picture
    /// and a neighbouring side's edge runs on past its corner. A picture
    /// printed to the edge of the page has exactly this outline, so the
    /// quad may cut the page short.
    open_edge: bool,
}

/// Length, as a share of a side, over which the side's line is followed
/// past its end, and the least visible length (pixels of the classic copy)
/// that gives evidence either way.
const CONTINUATION_REACH: f64 = 0.25;
const CONTINUATION_MIN_VISIBLE: usize = 20;

/// True when the line from `from` through `to` keeps edge support past `to`
/// along at least `MIN_SIDE_SUPPORT` of the next `CONTINUATION_REACH` of its
/// length inside the photo: the outline goes on beyond the corner at `to`.
/// A page edge ends at the page's corner, where the desk begins.
fn edge_continues(edges: &EdgeMap, from: (f64, f64), to: (f64, f64)) -> bool {
    let len = ((to.0 - from.0).powi(2) + (to.1 - from.1).powi(2)).sqrt();
    if len < 1.0 {
        return false;
    }
    let d = ((to.0 - from.0) / len, (to.1 - from.1) / len);
    let normal = (-d.1 as f32, d.0 as f32);
    let (w, h) = ((edges.w - 2) as f64, (edges.h - 2) as f64);
    let (mut visible, mut supported) = (0usize, 0usize);
    // The first pixels past the corner still lie on the other side's edge.
    for s in 3..(CONTINUATION_REACH * len) as usize {
        let (x, y) = (to.0 + s as f64 * d.0, to.1 + s as f64 * d.1);
        if x < 2.0 || y < 2.0 || x >= w || y >= h {
            break;
        }
        visible += 1;
        supported += edges.supports(x as f32, y as f32, normal) as usize;
    }
    visible >= CONTINUATION_MIN_VISIBLE && supported as f64 >= MIN_SIDE_SUPPORT * visible as f64
}

/// True when a profile sampled every pixel across a side dips below the
/// level of its darker side: the shadow line a page lifted off the desk
/// casts along its own edge. The levels of the two sides are the brightest
/// samples of the profile's outer quarters, so print crossing them does
/// not lower them. The boundary of a shadow falling across one page
/// changes brightness without such a dip.
fn dips_below_darker_side(profile: &[f32]) -> bool {
    let n = profile.len();
    let quarter = n / 4;
    let level = |part: &[f32]| part.iter().copied().fold(f32::MIN, f32::max);
    let (first, last) = (level(&profile[..quarter]), level(&profile[n - quarter..]));
    let (lo, hi) = (first.min(last), first.max(last));
    let dip = (CAST_SHADOW_DIP * (hi - lo)).max(CAST_SHADOW_MIN_DIP);
    profile.iter().any(|&v| v < lo - dip)
}

/// True when the profile dips by at least `STROKE_DEPTH` below
/// brighter samples on both sides: a printed stroke crossed by the
/// profile, as opposed to a flat surface or a single brightness step.
fn has_stroke(profile: &[f32]) -> bool {
    has_dip(profile, STROKE_DEPTH)
}

/// True when the profile dips by at least `depth` below brighter samples
/// on both sides.
fn has_dip(profile: &[f32], depth: f32) -> bool {
    let n = profile.len();
    let mut before = vec![f32::MIN; n];
    let mut after = vec![f32::MIN; n];
    for k in 1..n {
        before[k] = before[k - 1].max(profile[k - 1]);
    }
    for k in (0..n - 1).rev() {
        after[k] = after[k + 1].max(profile[k + 1]);
    }
    (1..n - 1).any(|k| before[k].min(after[k]) - profile[k] >= depth)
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
        paper_sides: 0,
        open_edge: false,
        faint_lines: 0,
        even_lines: 0,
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
        SynthCategory, SynthPhoto, char_error_rate, corner_error, f_measure, kept_fraction,
        synth_scan_photo, synth_scan_photo_as,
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
            "{fallbacks} photos fell back to the whole frame"
        );
    }

    #[test]
    fn no_document_falls_back_to_the_whole_frame() {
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
        // The outermost pixels of the photo: nothing is cropped by default.
        let c = found.quad.corners();
        let expect = [(0.0, 0.0), (899.0, 0.0), (899.0, 1199.0), (0.0, 1199.0)];
        for (p, (ex, ey)) in c.iter().zip(expect) {
            assert!((p.x - ex).abs() < 0.01 && (p.y - ey).abs() < 0.01, "{c:?}");
        }
        let live = detect_quad_rgba(vec![0; 10], 4, 4);
        assert_eq!(live.source, QuadSource::Fallback);
    }

    #[test]
    fn extreme_aspect_frames_fall_back_without_panicking() {
        for (w, h) in [
            (16u32, 8000u32),
            (8000, 16),
            (16, 4000),
            (20, 20),
            (7000, 40),
        ] {
            let rgba: Vec<u8> = (0..w * h)
                .flat_map(|i| {
                    let v = ((i % w) * 7 + (i / w) * 3) as u8;
                    [v, v, v, 255]
                })
                .collect();
            let found = detect_quad_rgba(rgba, w, h);
            assert_eq!(found.source, QuadSource::Fallback, "{w}x{h}");
        }
        let dir = test_dir("extreme-aspect");
        let img = image::RgbImage::from_fn(7000, 16, |x, _| image::Rgb([(x % 251) as u8; 3]));
        let found = detect_page_quad(None, save(&dir, "strip.jpg", &img), false).unwrap();
        assert_eq!(found.source, QuadSource::Fallback);
    }

    /// A page that fills the frame shows no page outline, only rectangles
    /// printed on the page. The detector must not crop the page to one of
    /// them: the returned quad keeps the whole visible page.
    #[test]
    fn page_filling_the_frame_is_not_cropped_to_a_printed_box() {
        let dir = test_dir("tight-frame");
        let mut failures = Vec::new();
        let small = SynthCategory::TightFrame.photo_dims();
        let phone = SynthCategory::TightFrame.phone_dims();
        let runs = (1..=16u64)
            .map(|seed| (seed, small))
            .chain([(32, phone), (33, phone)]);
        for (seed, (w, h)) in runs {
            let p = synth_scan_photo_as(SynthCategory::TightFrame, seed, w, h);
            let found =
                detect_page_quad(None, save(&dir, &format!("{seed}.jpg"), &p.rgb), false).unwrap();
            let kept = kept_fraction(&p.truth, &found.quad, w, h);
            eprintln!(
                "seed {seed}: kept {:.1}% {:?} {:?}",
                kept * 100.0,
                found.source,
                found.quality
            );
            if kept < 0.98 {
                failures.push((seed, kept, found.source, found.quality));
            }
        }

        // Ruled box on a page of text lines, paper on both sides of it.
        let (w, h) = (900u32, 1200u32);
        let mut img = image::RgbImage::from_pixel(w, h, image::Rgb([232, 230, 225]));
        for y in (60..1150).step_by(28) {
            for yy in y..y + 10 {
                for x in 50..850 {
                    if (x / 7) % 5 != 0 {
                        img.put_pixel(x, yy, image::Rgb([40, 40, 40]));
                    }
                }
            }
        }
        for y in 400..1003 {
            for x in 200..703 {
                let edge = !(203..700).contains(&x) || !(403..1000).contains(&y);
                let v = if edge { 20 } else { 232 };
                img.put_pixel(x, y, image::Rgb([v, v, v]));
            }
        }
        let frame = DocumentQuad::from_corners([
            DocumentPoint { x: -0.5, y: -0.5 },
            DocumentPoint { x: 899.5, y: -0.5 },
            DocumentPoint {
                x: 899.5,
                y: 1199.5,
            },
            DocumentPoint { x: -0.5, y: 1199.5 },
        ]);
        let found = detect_page_quad(None, save(&dir, "ruled-box.jpg", &img), false).unwrap();
        let kept = kept_fraction(&frame, &found.quad, w, h);
        eprintln!(
            "ruled box: kept {:.1}% {:?} {:?}",
            kept * 100.0,
            found.source,
            found.quality
        );
        if kept < 0.98 {
            failures.push((0, kept, found.source, found.quality));
        }
        assert!(
            failures.is_empty(),
            "cropped pages (seed, kept, source, quality): {failures:?}"
        );
    }

    /// Page photographed on a surface brighter than its paper, with the
    /// true corners in pixel-index coordinates.
    fn page_on_brighter_surface(
        surface: [u8; 3],
        paper: [u8; 3],
        page_shadow: i32,
    ) -> (image::RgbImage, [(f32, f32); 4]) {
        let (w, h) = (1200u32, 1600u32);
        let (wf, hf) = (w as f32, h as f32);
        let c = [
            (0.18 * wf, 0.12 * hf),
            (0.84 * wf, 0.15 * hf),
            (0.80 * wf, 0.88 * hf),
            (0.15 * wf, 0.85 * hf),
        ];
        let inside = |x: f32, y: f32| {
            (0..4).all(|k| {
                let (p, q) = (c[k], c[(k + 1) % 4]);
                (q.0 - p.0) * (y - p.1) - (q.1 - p.1) * (x - p.0) >= 0.0
            })
        };
        let mut state = 99u32;
        let img = image::RgbImage::from_fn(w, h, |x, y| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            let noise = (state % 7) as i32 - 3;
            let (xf, yf) = (x as f32, y as f32);
            let v = if inside(xf, yf) {
                let text = (yf - 0.2 * hf) as i32 % 30 < 9
                    && yf > 0.2 * hf
                    && xf > 0.25 * wf
                    && xf < 0.75 * wf
                    && (x / 6) % 4 != 0;
                if text {
                    [40; 3]
                } else {
                    paper.map(|p| (p as i32 - page_shadow + noise).clamp(0, 255) as u8)
                }
            } else {
                surface.map(|p| (p as i32 + noise).clamp(0, 255) as u8)
            };
            image::Rgb(v)
        });
        (image::imageops::blur(&img, 1.0), c)
    }

    /// A page edge is a brightness step in either direction: a cream,
    /// shadowed or grey page on a whiter surface is still found.
    #[test]
    fn page_on_a_brighter_surface_is_found() {
        let dir = test_dir("bright-surface");
        let cases = [
            ("cream-on-white", [238u8, 238, 236], [214u8, 204, 180], 0),
            (
                "white-in-shadow-on-white",
                [236, 236, 234],
                [236, 234, 230],
                25,
            ),
            ("grey-on-white-sheet", [245, 245, 245], [205, 205, 200], 0),
            ("white-on-wood", [110, 80, 50], [236, 234, 230], 0),
        ];
        let mut failures = Vec::new();
        for (name, surface, paper, shadow) in cases {
            let (img, truth) = page_on_brighter_surface(surface, paper, shadow);
            let found =
                detect_page_quad(None, save(&dir, &format!("{name}.jpg"), &img), false).unwrap();
            let corners = found.quad.corners();
            let worst = truth
                .iter()
                .map(|t| {
                    corners
                        .iter()
                        .map(|c| ((c.x - t.0).powi(2) + (c.y - t.1).powi(2)).sqrt())
                        .fold(f32::MAX, f32::min)
                })
                .fold(0f32, f32::max);
            eprintln!(
                "{name}: {:?} {:?} worst corner {worst:.1} px",
                found.source, found.quality
            );
            if found.source != QuadSource::Classic || worst > 8.0 {
                failures.push((name, found.source, worst));
            }
        }
        assert!(failures.is_empty(), "missed pages: {failures:?}");
    }

    /// Text-like strokes: 9 px lines every 30 px, glyphs 18 px wide with
    /// 6 px gaps, starting at `y0` and ending before `y1`.
    fn text_rows(x0: u32, x1: u32, y0: u32, y1: u32) -> impl Fn(u32, u32) -> bool {
        move |x, y| {
            x >= x0 && x < x1 && y >= y0 && y + 9 < y1 && (y - y0) % 30 < 9 && (x / 6) % 4 != 0
        }
    }

    /// A page with a dark 900 × 700 photo and body text `gap` px above and
    /// below it (only a caption when `caption_only`) in a 1200 × 1600 frame.
    /// The page is the frame inset by `margin` px and turned by `angle`
    /// degrees about the frame centre; wood shows wherever the page does not
    /// cover the frame. Returns the photo and the page outline.
    fn figure_page(
        gap: u32,
        caption_only: bool,
        margin: u32,
        angle: f32,
    ) -> (image::RgbImage, DocumentQuad) {
        let (w, h) = (1200u32, 1600u32);
        let m = margin;
        let (px0, py0, px1, py1) = (150u32, 450u32, 1050u32, 1150u32);
        let above = text_rows(90, 1110, m + 50, py0 - gap);
        let below = text_rows(90, 1110, py1 + gap, h - m - 40);
        let caption = text_rows(150, 700, py1 + 100, py1 + 112);
        let (sin, cos) = angle.to_radians().sin_cos();
        let (cx, cy) = (w as f32 / 2.0, h as f32 / 2.0);
        // Page coordinates of a frame pixel (inverse rotation).
        let to_page = |x: f32, y: f32| {
            let (dx, dy) = (x - cx, y - cy);
            (cx + cos * dx + sin * dy, cy - sin * dx + cos * dy)
        };
        let to_frame = |u: f32, v: f32| {
            let (du, dv) = (u - cx, v - cy);
            (cx + cos * du - sin * dv, cy + sin * du + cos * dv)
        };
        let mut state = 7u32;
        let img = image::RgbImage::from_fn(w, h, |x, y| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            let noise = (state % 7) as i32 - 3;
            let (uf, vf) = to_page(x as f32, y as f32);
            let on_page =
                uf >= m as f32 && uf < (w - m) as f32 && vf >= m as f32 && vf < (h - m) as f32;
            let (u, v) = (uf.max(0.0) as u32, vf.max(0.0) as u32);
            let base: [i32; 3] = if !on_page {
                let grain =
                    (8.0 * ((y as f32 / 9.0) + (x as f32 / 140.0).sin() * 3.0).sin()) as i32;
                [110 + grain, 80 + grain, 50 + grain]
            } else if (px0..px1).contains(&u) && (py0..py1).contains(&v) {
                let t = (20.0 * ((uf / 41.0).sin() + (vf / 67.0).cos())) as i32;
                [60 + t, 70 + t, 85 + t]
            } else if (!caption_only && (above(u, v) || below(u, v))) || caption(u, v) {
                [40; 3]
            } else {
                [236, 234, 230]
            };
            image::Rgb(base.map(|v| (v + noise).clamp(0, 255) as u8))
        });
        let (x0, y0) = (m as f32, m as f32);
        let (x1, y1) = ((w - m) as f32, (h - m) as f32);
        let page =
            DocumentQuad::from_corners([(x0, y0), (x1, y0), (x1, y1), (x0, y1)].map(|(u, v)| {
                let (x, y) = to_frame(u, v);
                DocumentPoint {
                    x: x - 0.5,
                    y: y - 0.5,
                }
            }));
        (image::imageops::blur(&img, 1.0), page)
    }

    /// A figure with ordinary whitespace around it is not a page on a
    /// brighter surface: the quad keeps the whole page, whether the page
    /// shows a strip of wood around it or fills the frame.
    #[test]
    fn figure_on_a_page_is_not_taken_for_the_page() {
        let dir = test_dir("figure-page");
        let mut cases = Vec::new();
        for (margin, angle) in [(30u32, 0f32), (12, 0.0), (20, 1.5), (5, -1.0), (0, 0.0)] {
            for (gap, caption_only) in [(150u32, false), (250, false), (80, false), (0, true)] {
                cases.push((
                    format!("m{margin}-a{angle}-g{gap}-c{caption_only}"),
                    gap,
                    caption_only,
                    margin,
                    angle,
                ));
            }
        }
        let mut failures = Vec::new();
        for (name, gap, caption_only, margin, angle) in cases {
            let (img, page) = figure_page(gap, caption_only, margin, angle);
            let (w, h) = img.dimensions();
            let found =
                detect_page_quad(None, save(&dir, &format!("{name}.jpg"), &img), false).unwrap();
            let kept = kept_fraction(&page, &found.quad, w, h);
            eprintln!(
                "{name}: kept {:.1}% {:?} {:?} {:?}",
                kept * 100.0,
                found.source,
                found.quality,
                found.quad.corners()
            );
            if kept < 0.98 {
                failures.push((name, kept, found.source));
            }
        }
        assert!(failures.is_empty(), "cropped pages: {failures:?}");
    }

    /// A white page on a light desk with a soft shadow (40 px ramp) over the
    /// top 45 % of the frame, as cast by someone leaning over the page.
    /// `corners` are fractions of the frame size.
    fn page_under_soft_shadow(
        desk: u8,
        darken: f32,
        corners: [(f32, f32); 4],
    ) -> (image::RgbImage, DocumentQuad) {
        let (w, h) = (1200u32, 1600u32);
        let (wf, hf) = (w as f32, h as f32);
        let c = corners.map(|(x, y)| (x * wf, y * hf));
        let inside = |x: f32, y: f32| {
            (0..4).all(|k| {
                let (p, q) = (c[k], c[(k + 1) % 4]);
                (q.0 - p.0) * (y - p.1) - (q.1 - p.1) * (x - p.0) >= 0.0
            })
        };
        let text = text_rows(300, 900, 230, 1300);
        let edge = 0.45 * hf;
        let mut state = 31u32;
        let img = image::RgbImage::from_fn(w, h, |x, y| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            let noise = (state % 7) as f32 - 3.0;
            let (xf, yf) = (x as f32, y as f32);
            let on_page = inside(xf, yf);
            let v = if on_page && text(x, y) {
                40.0
            } else if on_page {
                236.0
            } else {
                desk as f32
            };
            let shade = ((edge + 20.0 - yf) / 40.0).clamp(0.0, 1.0);
            let v = v * (1.0 - darken * shade) + noise;
            let g = v.round().clamp(0.0, 255.0) as u8;
            image::Rgb([g, g, g.saturating_sub(3)])
        });
        let page = DocumentQuad::from_corners(c.map(|(x, y)| DocumentPoint {
            x: x - 0.5,
            y: y - 0.5,
        }));
        (image::imageops::blur(&img, 1.0), page)
    }

    /// The boundary of a soft shadow is a lighting change, not a page
    /// edge: the quad never cuts the page along it.
    #[test]
    fn soft_shadow_boundary_is_not_a_page_edge() {
        let dir = test_dir("soft-shadow");
        let layouts = [
            (
                "whole",
                [(0.10, 0.105), (0.90, 0.105), (0.90, 0.92), (0.10, 0.92)],
            ),
            (
                "skewed",
                [(0.18, 0.105), (0.84, 0.125), (0.80, 0.88), (0.15, 0.85)],
            ),
            // The top edge lies beyond the frame; only the shadow boundary
            // crosses the page there.
            (
                "top-off-frame",
                [(0.12, -0.05), (0.88, -0.05), (0.88, 0.82), (0.12, 0.82)],
            ),
        ];
        let mut failures = Vec::new();
        for (layout, corners) in layouts {
            for desk in [225u8, 248] {
                for darken in [0.25f32, 0.40] {
                    let (img, page) = page_under_soft_shadow(desk, darken, corners);
                    let (w, h) = img.dimensions();
                    let name = format!("{layout}-desk{desk}-dark{:.0}", darken * 100.0);
                    let found =
                        detect_page_quad(None, save(&dir, &format!("{name}.jpg"), &img), false)
                            .unwrap();
                    let kept = kept_fraction(&page, &found.quad, w, h);
                    eprintln!(
                        "{name}: kept {:.1}% {:?} {:?} {:?}",
                        kept * 100.0,
                        found.source,
                        found.quality,
                        found.quad.corners()
                    );
                    if kept < 0.98 {
                        failures.push((name, kept, found.source));
                    }
                }
            }
        }
        assert!(failures.is_empty(), "pages cut at a shadow: {failures:?}");
    }

    /// Pages on printed sheets and cluttered desks at phone resolution: print
    /// beyond a page edge and a sheet lit differently from the page do not
    /// make the page look like a figure or a shadowed part of one page.
    #[test]
    fn page_among_printed_clutter_is_found() {
        let dir = test_dir("printed-clutter");
        let mut failures = Vec::new();
        for seed in [82u64, 106, 122, 130, 146, 162] {
            let (w, h) = SynthCategory::of_seed(seed).phone_dims();
            let p = synth_scan_photo(seed, w, h);
            let found =
                detect_page_quad(None, save(&dir, &format!("{seed}.jpg"), &p.rgb), false).unwrap();
            let err = corner_error(&p.truth, &found.quad) / diag(w, h) * 100.0;
            eprintln!(
                "seed {seed}: {err:.2}% {:?} {:?}",
                found.source, found.quality
            );
            if err > 2.0 {
                failures.push((seed, err));
            }
        }
        assert!(
            failures.is_empty(),
            "missed pages (seed, error %): {failures:?}"
        );
    }

    /// A `w` × `h` photo of a page `(u0, v0)`–`(u1, v1)` in page coordinates,
    /// turned by `angle` degrees about the frame centre. `paper(u, v)` paints
    /// the page and `desk(x, y)` the frame around it. Returns the photo and
    /// the page outline in pixel-index coordinates.
    fn page_scene(
        (w, h): (u32, u32),
        (u0, v0, u1, v1): (f32, f32, f32, f32),
        angle: f32,
        desk: impl Fn(u32, u32) -> [i32; 3],
        paper: impl Fn(f32, f32) -> [i32; 3],
    ) -> (image::RgbImage, DocumentQuad) {
        let (sin, cos) = angle.to_radians().sin_cos();
        let (cx, cy) = (w as f32 / 2.0, h as f32 / 2.0);
        let mut state = 17u32;
        let img = image::RgbImage::from_fn(w, h, |x, y| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            let noise = (state % 7) as i32 - 3;
            let (dx, dy) = (x as f32 - cx, y as f32 - cy);
            let (u, v) = (cx + cos * dx + sin * dy, cy - sin * dx + cos * dy);
            let base = if u >= u0 && u < u1 && v >= v0 && v < v1 {
                paper(u, v)
            } else {
                desk(x, y)
            };
            image::Rgb(base.map(|c| (c + noise).clamp(0, 255) as u8))
        });
        let page =
            DocumentQuad::from_corners([(u0, v0), (u1, v0), (u1, v1), (u0, v1)].map(|(u, v)| {
                let (du, dv) = (u - cx, v - cy);
                DocumentPoint {
                    x: cx + cos * du - sin * dv - 0.5,
                    y: cy + sin * du + cos * dv - 0.5,
                }
            }));
        (image::imageops::blur(&img, 1.0), page)
    }

    /// Wood grain around `level` grey.
    fn wood(level: i32) -> impl Fn(u32, u32) -> [i32; 3] {
        move |x, y| {
            let grain = (8.0 * ((y as f32 / 9.0) + (x as f32 / 140.0).sin() * 3.0).sin()) as i32;
            [level + 12 + grain, level + grain, level - 12 + grain]
        }
    }

    /// The lower boundary of a full-bleed picture has paper inside and a
    /// darker surface outside, like a page edge, but the page continues
    /// beyond it. A quad cut at that boundary may be returned, but it is
    /// never graded Good, so the user always confirms its corners.
    #[test]
    fn full_bleed_picture_cut_is_never_good() {
        let dir = test_dir("full-bleed");
        let mut failures = Vec::new();
        for (desk, picture, share) in [
            (80, 70, 0.45f32),
            (80, 70, 0.30),
            (45, 70, 0.45),
            (128, 70, 0.45),
            (80, 130, 0.45),
        ] {
            let (u0, v0, u1, v1) = (140.0, 120.0, 1045.0, 1450.0);
            let bottom = v0 + share * (v1 - v0);
            let text = text_rows(200, 990, bottom as u32 + 60, v1 as u32 - 60);
            let (img, page) =
                page_scene((1200, 1600), (u0, v0, u1, v1), 0.8, wood(desk), |u, v| {
                    if v < bottom {
                        let t = (25.0
                            * ((u / 23.0).sin() * (v / 31.0).cos()
                                + 0.4 * (u / 7.0 + v / 11.0).sin()))
                            as i32;
                        let p = picture + t;
                        [p + 6, p, p - 8]
                    } else if text(u as u32, v as u32) {
                        [40; 3]
                    } else {
                        [238, 236, 230]
                    }
                });
            let name = format!("desk{desk}-pic{picture}-top{:.0}", share * 100.0);
            let found =
                detect_page_quad(None, save(&dir, &format!("{name}.jpg"), &img), false).unwrap();
            let kept = kept_fraction(&page, &found.quad, 1200, 1600);
            eprintln!(
                "{name}: kept {:.1}% {:?} {:?} {:?}",
                kept * 100.0,
                found.source,
                found.quality,
                found.quad.corners()
            );
            if kept < 0.98 && found.quality == QuadQuality::Good {
                failures.push((name, kept, found.source));
            }
        }
        assert!(failures.is_empty(), "pages cut at a picture: {failures:?}");
    }

    /// Lined notebook page: blue rules every 40 px, a margin line, pencil
    /// writing and notes left of the margin, on a light desk. The margin line
    /// and the rules are printed lines, not page edges.
    ///
    /// In the first scenes the page must be found. In the second set the
    /// margin is 13.6 % of the page width from its left side, red or pale, on
    /// a desk of 232 or 238: a quad that cuts the page there may be returned,
    /// but it is never graded Good, so the user always confirms its corners.
    #[test]
    fn ruled_notebook_page_is_found() {
        let dir = test_dir("notebook");
        let mut failures = Vec::new();
        for (scale, notes) in [(1.0f32, false), (1.0, true), (2.5, false)] {
            let s = scale;
            let (w, h) = ((1200.0 * s) as u32, (1600.0 * s) as u32);
            let (u0, v0, u1, v1) = (70.0 * s, 60.0 * s, 1130.0 * s, 1540.0 * s);
            let (img, page) = page_scene(
                (w, h),
                (u0, v0, u1, v1),
                1.2,
                |_, _| [232, 232, 228],
                |u, v| {
                    let (pu, pv) = (u / s, v / s);
                    let rule = pv > 130.0 && (pv as u32 - 130) % 40 < 2;
                    let margin = (279.0..281.0).contains(&(pu - u0 / s + 70.0));
                    // Pencil writing sits on every other rule.
                    let on_row = pv > 130.0 && pv < 1450.0 && (pv as u32 - 130) % 80 >= 30;
                    let on_row = on_row && (pv as u32 - 130) % 80 < 38;
                    let in_text = (300.0..950.0).contains(&pu)
                        || (notes && (110.0..250.0).contains(&pu) && pv < 700.0);
                    let pencil = on_row && in_text && (pu as u32 / 5) % 3 != 0;
                    if margin {
                        [220, 80, 80]
                    } else if pencil {
                        [140, 140, 145]
                    } else if rule {
                        [150, 180, 230]
                    } else {
                        [244, 244, 240]
                    }
                },
            );
            let name = format!("x{scale}-notes{notes}");
            let found =
                detect_page_quad(None, save(&dir, &format!("{name}.jpg"), &img), false).unwrap();
            let kept = kept_fraction(&page, &found.quad, w, h);
            let err = corner_error(&page, &found.quad) / diag(w, h) * 100.0;
            eprintln!(
                "{name}: kept {:.1}% err {err:.2}% {:?} {:?} {:?}",
                kept * 100.0,
                found.source,
                found.quality,
                found.quad.corners()
            );
            if kept < 0.98 || (found.source == QuadSource::Classic && err > 1.0) {
                failures.push((name, kept, found.source, found.quality));
            }
        }
        let (u0, v0, u1, v1) = (160.0f32, 150.0, 1040.0, 1450.0);
        let margin_at = u0 + 0.136 * (u1 - u0);
        for (ink, margin_ink) in [("pale", [235, 160, 160]), ("red", [220, 80, 80])] {
            for desk in [232, 238] {
                for pencil_level in [100, 150] {
                    let (img, page) = page_scene(
                        (1200, 1600),
                        (u0, v0, u1, v1),
                        1.0,
                        |_, _| [desk, desk, desk - 2],
                        |u, v| {
                            let rule = v > 260.0 && (v as u32 - 150) % 40 < 2;
                            let margin = (u - margin_at).abs() < 1.5;
                            let row = (270.0..1341.0).contains(&v) && (v as u32 - 270) % 30 < 9;
                            let pencil = row
                                && (300.0..950.0).contains(&u)
                                && (u as u32 / 6) % 4 != 0
                                && v as u32 % 40 > 25;
                            if pencil {
                                [pencil_level, pencil_level, pencil_level + 5]
                            } else if margin {
                                margin_ink
                            } else if rule {
                                [160, 185, 230]
                            } else {
                                [244, 244, 240]
                            }
                        },
                    );
                    let name = format!("margin13-{ink}-desk{desk}-pencil{pencil_level}");
                    let found =
                        detect_page_quad(None, save(&dir, &format!("{name}.jpg"), &img), false)
                            .unwrap();
                    let kept = kept_fraction(&page, &found.quad, 1200, 1600);
                    eprintln!(
                        "{name}: kept {:.1}% {:?} {:?} {:?}",
                        kept * 100.0,
                        found.source,
                        found.quality,
                        found.quad.corners()
                    );
                    if kept < 0.98 && found.quality == QuadQuality::Good {
                        failures.push((name, kept, found.source, found.quality));
                    }
                }
            }
        }
        assert!(failures.is_empty(), "notebook pages cut: {failures:?}");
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

    /// Reads an RGB page with the Latin v5 recognizer found under
    /// `OKUMAHANE_OCR_MODELS`; lines are joined top to bottom.
    fn latin_reader() -> impl Fn(&image::RgbImage) -> String {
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
        move |img: &image::RgbImage| -> String {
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
        }
    }

    /// Share of the Turkish letters with marks (ç, ğ, ı, ö, ş, ü, any case)
    /// in `truth` that `found` also contains, counted per letter.
    fn diacritic_recall(truth: &str, found: &str) -> (usize, usize) {
        let count = |s: &str, c: char| {
            s.chars()
                .flat_map(char::to_lowercase)
                .filter(|&x| x == c)
                .count()
        };
        let (mut kept, mut total) = (0, 0);
        for c in ['ç', 'ğ', 'ı', 'ö', 'ş', 'ü'] {
            let t = count(truth, c);
            kept += t.min(count(found, c));
            total += t;
        }
        (kept, total)
    }

    /// Black-and-white output must keep the small marks of Turkish letters
    /// (the breve of ğ, the cedillas of ş and ç, the dots of ö and ü) that
    /// lie a few pixels from a letter's stem: losing them turns ğ into g and
    /// ş into s in the recognized text. Flat phone-resolution photos are
    /// processed with the true quad in Gray and in Black and White and read
    /// with the Latin v5 recognizer; B&W must keep nearly every marked
    /// letter that Gray keeps. The photos are 3000 × 4000; on a page much
    /// smaller in the photo (about 100 dpi) B&W fills in small letters as a
    /// whole and Gray is the readable mode.
    #[test]
    #[ignore = "needs local OCR models"]
    fn bw_keeps_turkish_letter_marks_for_ocr() {
        let read = latin_reader();
        let dir = test_dir("ocr-marks");
        let (mut gray_kept, mut bw_kept, mut total) = (0, 0, 0);
        let mut pages = 0;
        let mut seed = 0u64;
        while pages < 4 {
            seed += 1;
            let category = SynthCategory::of_seed(seed);
            if !category.flat_and_whole() {
                continue;
            }
            pages += 1;
            let (w, h) = category.phone_dims();
            let p = synth_scan_photo(seed, w, h);
            let mut kept = [0usize; 2];
            for (k, mode) in [ColorMode::Gray, ColorMode::BlackWhite]
                .into_iter()
                .enumerate()
            {
                let out = process(&p, &p.truth, mode, &dir, &format!("{seed}-{mode:?}"));
                let text = read(&image::DynamicImage::ImageLuma8(out).into_rgb8());
                let (got, all) = diacritic_recall(&p.text, &text);
                kept[k] = got;
                if k == 0 {
                    total += all;
                }
            }
            eprintln!(
                "seed {seed} {}: marked letters gray {} bw {} of {}",
                category.name(),
                kept[0],
                kept[1],
                diacritic_recall(&p.text, &p.text).1
            );
            gray_kept += kept[0];
            bw_kept += kept[1];
        }
        let (gray, bw) = (
            gray_kept as f64 / total as f64,
            bw_kept as f64 / total as f64,
        );
        eprintln!("marked-letter recall gray {gray:.3} bw {bw:.3} ({total} letters)");
        assert!(bw >= 0.95, "B&W keeps {bw:.3} of marked letters");
        assert!(bw >= gray - 0.02, "B&W {bw:.3} below Gray {gray:.3}");
    }

    /// Reads synthetic photos with the Latin v5 recognizer found under
    /// `OKUMAHANE_OCR_MODELS`, once as photographed and once after detection
    /// and gray processing, and compares character error rates. The photos
    /// are 1200 × 1600, a page shot from some distance, where perspective and
    /// small text make the raw photo hard to read. The assertion is on the
    /// total: on photos the recognizer already reads well, gray processing
    /// (CLAHE and sharpening) raises the error rate slightly, and at phone
    /// resolution both rates are near zero; the per-page rates are printed.
    #[test]
    #[ignore = "needs local OCR models"]
    fn printed_ocr_cer_drops_after_processing() {
        let read = latin_reader();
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
