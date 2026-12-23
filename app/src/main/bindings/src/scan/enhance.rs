//! Page processing for scanned documents.
//!
//! One page goes through a fixed order of stages: decode (long side capped),
//! perspective warp by the page quad, quarter turns, fine deskew, illumination
//! normalization, denoise, brightness/contrast/sharpness, CLAHE (colour and
//! gray) and Sauvola binarization followed by a stroke-width cap and
//! isolated-speck removal (black and white). The order follows the
//! dependency between stages: contrast equalization and thresholding must see
//! a page whose lighting is already flat.
//!
//! Memory: every buffer is 8-bit at the capped resolution. Filters that need
//! integrals or float intermediates (guided filter, unsharp mask, Sauvola)
//! work on row strips or row rings, so no full-resolution float buffer exists.

use std::fs::File;
use std::io::BufWriter;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use image::codecs::jpeg::JpegEncoder;
use image::codecs::png::PngEncoder;
use image::metadata::Orientation;
use image::{
    DynamicImage, ExtendedColorType, GrayImage, ImageDecoder, ImageEncoder, ImageError,
    ImageReader, RgbImage,
};
#[cfg(test)]
use image::{ImageBuffer, Pixel};
use translator::doc_align::{DocumentPoint, DocumentQuad, suggested_output_dims, warp};

use super::{CancelToken, ScanError};

/// Longest side, in pixels, of every image this module decodes or writes
/// (A4 at 300 dpi).
pub const MAX_LONG_SIDE: u32 = 3508;

/// CLAHE clip limit, as a multiple of the mean bin height of a tile.
pub(crate) const DEFAULT_CLAHE_CLIP: f32 = 4.0;
/// CLAHE tile grid per side.
pub(crate) const DEFAULT_CLAHE_TILES: u32 = 8;
/// Sauvola sensitivity `k` in `T = m · (1 + k · (s / R − 1))`. 0.15 keeps
/// light pencil (about 40 levels below the paper) while clean paper with
/// sensor noise stays white.
pub(crate) const DEFAULT_SAUVOLA_K: f32 = 0.15;
/// Smallest Sauvola window; larger pages use 1/40 of the short side.
pub(crate) const DEFAULT_SAUVOLA_WINDOW_MIN: u32 = 31;
/// Output rows per Sauvola strip.
pub(crate) const DEFAULT_SAUVOLA_STRIP_ROWS: u32 = 64;
/// Gaussian sigma of the unsharp mask, in pixels.
pub(crate) const DEFAULT_UNSHARP_SIGMA: f32 = 1.0;

/// Sauvola dynamic range of the standard deviation for 8-bit input.
const SAUVOLA_R: f64 = 128.0;
const JPEG_QUALITY: u8 = 92;
const GUIDED_RADIUS: u32 = 2;
/// Guided filter regularization in 8-bit units squared: local variance well
/// below this (sensor noise) is smoothed, text edges far above it are kept.
const GUIDED_EPS: f32 = 100.0;
const GUIDED_STRIP_ROWS: u32 = 32;
const DESKEW_MAX_DEGREES: f32 = 3.0;
const DESKEW_STEP_DEGREES: f32 = 0.25;
/// The best deskew angle must beat 0° by this projection score ratio; text
/// lines skewed by one step already score about 1.4×, while textures without
/// lines stay within a few percent.
const DESKEW_MIN_GAIN: f64 = 1.10;
/// Rows between cancellation polls inside per-row loops.
const CANCEL_POLL_ROWS: u32 = 64;
/// Lower bound of the estimated background, so dark regions are not
/// amplified into noise by the division.
const MIN_BACKGROUND: f32 = 8.0;
/// Box blur radius, in quarter-scale pixels, applied after the background
/// closing; small so the background follows soft shadow edges.
const ILLUMINATION_BLUR_RADIUS: usize = 2;
/// Percentile of the quarter-scale background taken as the page paper level.
const PAPER_PERCENTILE: f32 = 0.95;
/// Background below this fraction of the paper level (in any channel) is a
/// dark region: a shadow or a picture.
const DARK_REGION_RATIO: f32 = 0.92;
/// A dark-region boundary pixel is sharp when the background changes by at
/// least this fraction of the paper level within its 3×3 quarter-scale
/// neighbourhood. Shadow penumbras of 30 px or wider stay below 0.1; printed
/// pictures, even light skin tones, exceed 0.3.
const PICTURE_EDGE_JUMP: f32 = 0.2;
/// Shadows are divided by at least this fraction of the paper level, which
/// bounds the gain in very dark corners.
const SHADOW_MIN_RATIO: f32 = 0.25;
/// CLAHE leaves luma at or above `paper − CLAHE_PAPER_MARGIN` unchanged, where
/// `paper` is the 75th luma percentile, and fades the full mapping in over
/// `CLAHE_PAPER_RAMP` levels below it.
const CLAHE_PAPER_MARGIN: i32 = 12;
const CLAHE_PAPER_RAMP: f32 = 64.0;
/// Black components up to this many pixels are specks when isolated.
pub(crate) const SPECK_MAX_AREA: usize = 9;
/// A speck is isolated when no other black pixel lies within this many
/// pixels of its bounding box; dots of i, ç, ş and Arabic letters are closer.
pub(crate) const SPECK_ISOLATION: u32 = 12;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ColorMode {
    Color,
    Gray,
    BlackWhite,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PageEncoding {
    /// Baseline JPEG, quality 92; RGB for colour pages, 8-bit gray otherwise.
    Jpeg,
    /// 8-bit gray PNG holding only the values 0 and 255.
    Bilevel,
}

/// User adjustments. Out-of-range values are clamped; non-finite values are
/// rejected.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FilterParams {
    /// −1..1, neutral 0.
    pub brightness: f32,
    /// 0.5..2, neutral 1.
    pub contrast: f32,
    /// Unsharp amount 0..2, default 0.5; 0 disables sharpening.
    pub sharpness: f32,
    pub shadow_removal: bool,
    pub denoise: bool,
    pub deskew: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ProcessRequest {
    /// Upright image without metadata, as written by the app's metadata
    /// cleaner. An EXIF orientation tag is still honoured as a guard.
    pub original_path: String,
    /// Page corners in pixels of the upright original.
    pub quad: DocumentQuad,
    /// Clockwise quarter turns applied after the warp (taken modulo 4).
    pub rotation_quarters: u8,
    pub mode: ColorMode,
    pub params: FilterParams,
    pub output_path: String,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ProcessedPageInfo {
    pub width: u32,
    pub height: u32,
    pub encoding: PageEncoding,
    /// Correction applied by the fine deskew, in degrees; 0 when disabled.
    pub deskew_degrees: f32,
}

/// Pipeline stages, reported in order to the timing hook.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Stage {
    Decode,
    Warp,
    Rotate,
    Deskew,
    Illumination,
    Denoise,
    Adjust,
    Clahe,
    Binarize,
    Encode,
}

/// Processes one page into `output_path`. The file is written to
/// `output_path + ".part"`, synced and renamed, so `output_path` either holds
/// a complete page or is left untouched. On error or cancellation the
/// `.part` file is removed.
#[uniffi::export]
pub fn process_page(
    request: ProcessRequest,
    cancel: Arc<CancelToken>,
) -> Result<ProcessedPageInfo, ScanError> {
    crate::init_logging();
    process_page_with_hook(&request, &cancel, &mut |stage, elapsed| {
        log::debug!("scan stage {stage:?}: {} ms", elapsed.as_millis());
    })
}

/// `process_page` with a hook that receives each finished stage and its
/// duration. Cancellation is checked right after every hook call.
pub(crate) fn process_page_with_hook(
    request: &ProcessRequest,
    cancel: &CancelToken,
    hook: &mut dyn FnMut(Stage, Duration),
) -> Result<ProcessedPageInfo, ScanError> {
    let output = PathBuf::from(&request.output_path);
    let part = part_path(&output);
    let result = run_pipeline(request, cancel, hook, &output, &part);
    if result.is_err() {
        let _ = std::fs::remove_file(&part);
    }
    result
}

pub(crate) fn part_path(output: &Path) -> PathBuf {
    let mut name = output.as_os_str().to_owned();
    name.push(".part");
    PathBuf::from(name)
}

struct Adjustments {
    brightness: f32,
    contrast: f32,
    sharpness: f32,
}

fn validated(params: &FilterParams) -> Result<Adjustments, ScanError> {
    if !(params.brightness.is_finite()
        && params.contrast.is_finite()
        && params.sharpness.is_finite())
    {
        return Err(ScanError::invalid("filter parameter is not finite"));
    }
    Ok(Adjustments {
        brightness: params.brightness.clamp(-1.0, 1.0),
        contrast: params.contrast.clamp(0.5, 2.0),
        sharpness: params.sharpness.clamp(0.0, 2.0),
    })
}

fn run_pipeline(
    request: &ProcessRequest,
    cancel: &CancelToken,
    hook: &mut dyn FnMut(Stage, Duration),
    output: &Path,
    part: &Path,
) -> Result<ProcessedPageInfo, ScanError> {
    if request.original_path.is_empty() || request.output_path.is_empty() {
        return Err(ScanError::invalid("empty path"));
    }
    let adjust = validated(&request.params)?;
    cancel.check()?;
    let mut started = Instant::now();
    let mut mark = |stage: Stage| -> Result<(), ScanError> {
        hook(stage, started.elapsed());
        started = Instant::now();
        cancel.check()
    };

    let (decoded, scale) = decode_capped(Path::new(&request.original_path), MAX_LONG_SIDE)?;
    mark(Stage::Decode)?;
    let quad = scaled_quad(&request.quad, scale)?;
    let warped = warp_page(decoded, &quad, MAX_LONG_SIDE, cancel)?;
    mark(Stage::Warp)?;
    let rotated = rotate_quarters(warped, request.rotation_quarters);
    mark(Stage::Rotate)?;

    let mode = request.mode;
    let (w, h) = rotated.dimensions();
    let (mut data, ch) = if mode == ColorMode::Color {
        (rotated.into_raw(), 3usize)
    } else {
        (rgb_to_luma(rotated.as_raw()), 1usize)
    };

    let mut deskew_degrees = 0.0;
    if request.params.deskew {
        let binary = skew_binary_quarter(&data, w, h, ch);
        let angle = estimate_skew_degrees(&binary);
        if angle.abs() >= DESKEW_STEP_DEGREES / 2.0 {
            let paper = estimate_paper_color(&data, w, h, ch);
            data = rotate_small_raw(&data, w, h, ch, angle, &paper[..ch]);
            deskew_degrees = angle;
        }
    }
    mark(Stage::Deskew)?;

    if request.params.shadow_removal {
        normalize_illumination_raw(&mut data, w, h, ch, cancel)?;
    }
    mark(Stage::Illumination)?;

    if request.params.denoise {
        data = guided_denoise(&data, w, h, ch, GUIDED_RADIUS, GUIDED_EPS, cancel)?;
    }
    mark(Stage::Denoise)?;

    adjust_levels(&mut data, adjust.brightness, adjust.contrast);
    if adjust.sharpness > 0.0 {
        unsharp_raw(
            &mut data,
            w,
            h,
            ch,
            DEFAULT_UNSHARP_SIGMA,
            adjust.sharpness,
            cancel,
        )?;
    }
    mark(Stage::Adjust)?;

    if mode != ColorMode::BlackWhite {
        clahe_raw(
            &mut data,
            w,
            h,
            ch,
            DEFAULT_CLAHE_CLIP,
            DEFAULT_CLAHE_TILES,
            true,
            cancel,
        )?;
    }
    mark(Stage::Clahe)?;

    let encoding = if mode == ColorMode::BlackWhite {
        let gray = GrayImage::from_raw(w, h, data)
            .ok_or_else(|| ScanError::invalid("buffer size mismatch"))?;
        let window = sauvola_window(w, h);
        let mut binary = sauvola(
            &gray,
            window,
            DEFAULT_SAUVOLA_K,
            DEFAULT_SAUVOLA_STRIP_ROWS,
            cancel,
        )?
        .into_raw();
        cap_at_stroke_midpoint(
            gray.as_raw(),
            &mut binary,
            w,
            h,
            stroke_radius(window),
            cancel,
        )?;
        data = binary;
        if request.params.denoise {
            remove_isolated_specks(&mut data, w, h, SPECK_MAX_AREA, SPECK_ISOLATION, cancel)?;
        }
        PageEncoding::Bilevel
    } else {
        PageEncoding::Jpeg
    };
    mark(Stage::Binarize)?;

    write_page(part, &data, w, h, ch, encoding)?;
    mark(Stage::Encode)?;
    std::fs::rename(part, output).map_err(ScanError::io)?;
    Ok(ProcessedPageInfo {
        width: w,
        height: h,
        encoding,
        deskew_degrees,
    })
}

fn image_error(err: ImageError) -> ScanError {
    match err {
        ImageError::IoError(e) => ScanError::io(e),
        ImageError::Limits(_) => ScanError::invalid("image exceeds decoder limits"),
        ImageError::Unsupported(_) => ScanError::invalid("unsupported image format"),
        _ => ScanError::invalid("corrupt image"),
    }
}

/// Decodes `path` as RGB with the long side capped at `max_long` and returns
/// the image with the factor applied to the original coordinates.
///
/// The app hands over upright images with metadata removed, so the orientation
/// tag is normally absent; if one is present it is applied before capping so
/// the pixels match the coordinates the user saw. Downscaling is an area
/// average computed one output row at a time.
pub(crate) fn decode_capped(path: &Path, max_long: u32) -> Result<(RgbImage, f32), ScanError> {
    decode_capped_sized(path, max_long).map(|(image, ratio, _)| (image, ratio))
}

/// [`decode_capped`] that also returns the upright size of the original
/// image, before capping.
pub(crate) fn decode_capped_sized(
    path: &Path,
    max_long: u32,
) -> Result<(RgbImage, f32, (u32, u32)), ScanError> {
    let reader = ImageReader::open(path)
        .map_err(ScanError::io)?
        .with_guessed_format()
        .map_err(ScanError::io)?;
    let mut decoder = reader.into_decoder().map_err(image_error)?;
    let orientation = decoder.orientation().unwrap_or(Orientation::NoTransforms);
    let mut image = DynamicImage::from_decoder(decoder).map_err(image_error)?;
    image.apply_orientation(orientation);
    let rgb = image.into_rgb8();
    let (w, h) = rgb.dimensions();
    if w == 0 || h == 0 || max_long == 0 {
        return Err(ScanError::invalid("empty image"));
    }
    let long = w.max(h);
    if long <= max_long {
        return Ok((rgb, 1.0, (w, h)));
    }
    let ratio = max_long as f64 / long as f64;
    let (dw, dh) = if w >= h {
        (max_long, ((h as f64 * ratio).round() as u32).max(1))
    } else {
        (((w as f64 * ratio).round() as u32).max(1), max_long)
    };
    let small = downscale_area(rgb.as_raw(), w, h, 3, dw, dh);
    drop(rgb);
    let out = RgbImage::from_raw(dw, dh, small)
        .ok_or_else(|| ScanError::invalid("buffer size mismatch"))?;
    Ok((out, ratio as f32, (w, h)))
}

/// Area-average resize of an interleaved 8-bit buffer. Each output row is
/// accumulated from the source rows it covers, so the only float buffers are
/// two rows wide.
pub(crate) fn downscale_area(src: &[u8], sw: u32, sh: u32, ch: usize, dw: u32, dh: u32) -> Vec<u8> {
    let (sw, sh, dw, dh) = (sw as usize, sh as usize, dw as usize, dh as usize);
    let fx = sw as f64 / dw as f64;
    let fy = sh as f64 / dh as f64;
    // Horizontal footprint of each output column: (first source column, weights).
    let mut spans: Vec<(usize, Vec<f32>)> = Vec::with_capacity(dw);
    for ox in 0..dw {
        let x0 = ox as f64 * fx;
        let x1 = ((ox + 1) as f64 * fx).min(sw as f64);
        let first = x0.floor() as usize;
        let last = (x1.ceil() as usize).min(sw);
        let weights = (first..last)
            .map(|sx| ((x1.min(sx as f64 + 1.0) - x0.max(sx as f64)) / (x1 - x0)) as f32)
            .collect();
        spans.push((first, weights));
    }
    let mut row = vec![0f32; dw * ch];
    let mut acc = vec![0f32; dw * ch];
    let mut out = vec![0u8; dw * dh * ch];
    for oy in 0..dh {
        let y0 = oy as f64 * fy;
        let y1 = ((oy + 1) as f64 * fy).min(sh as f64);
        acc.fill(0.0);
        for sy in (y0.floor() as usize)..(y1.ceil() as usize).min(sh) {
            let wy = ((y1.min(sy as f64 + 1.0) - y0.max(sy as f64)) / (y1 - y0)) as f32;
            let src_row = &src[sy * sw * ch..(sy + 1) * sw * ch];
            for (ox, (first, weights)) in spans.iter().enumerate() {
                for c in 0..ch {
                    let mut v = 0f32;
                    for (i, wx) in weights.iter().enumerate() {
                        v += src_row[(first + i) * ch + c] as f32 * wx;
                    }
                    row[ox * ch + c] = v;
                }
            }
            for (a, v) in acc.iter_mut().zip(&row) {
                *a += wy * v;
            }
        }
        for (o, a) in out[oy * dw * ch..(oy + 1) * dw * ch].iter_mut().zip(&acc) {
            *o = a.round().clamp(0.0, 255.0) as u8;
        }
    }
    out
}

fn scaled_quad(quad: &DocumentQuad, scale: f32) -> Result<DocumentQuad, ScanError> {
    let corners = quad.corners();
    if corners.iter().any(|p| !p.x.is_finite() || !p.y.is_finite()) {
        return Err(ScanError::invalid("quad corner is not finite"));
    }
    Ok(DocumentQuad::from_corners(corners.map(|p| DocumentPoint {
        x: p.x * scale,
        y: p.y * scale,
    })))
}

/// Perspective-corrects `img` so `quad` fills the output. Output size follows
/// the quad's longer opposing edges, scaled down to `max_long` when needed.
/// Samples that fall outside the source become white paper.
pub(crate) fn warp_page(
    img: RgbImage,
    quad: &DocumentQuad,
    max_long: u32,
    cancel: &CancelToken,
) -> Result<RgbImage, ScanError> {
    let (w, h) = img.dimensions();
    let (mut ow, mut oh) = suggested_output_dims(quad);
    let long = ow.max(oh);
    if long > max_long {
        let ratio = max_long as f64 / long as f64;
        ow = ((ow as f64 * ratio).round() as u32).clamp(1, max_long);
        oh = ((oh as f64 * ratio).round() as u32).clamp(1, max_long);
    }
    let mut rgba = Vec::with_capacity(w as usize * h as usize * 4);
    for px in img.as_raw().chunks_exact(3) {
        rgba.extend_from_slice(&[px[0], px[1], px[2], 255]);
    }
    drop(img);
    cancel.check()?;
    let warped = warp(&rgba, w, h, quad, ow, oh, false)
        .map_err(|_| ScanError::invalid("quad cannot be warped"))?;
    drop(rgba);
    let mut rgb = Vec::with_capacity(ow as usize * oh as usize * 3);
    for px in warped.rgba.chunks_exact(4) {
        if px[3] == 0 {
            rgb.extend_from_slice(&[255, 255, 255]);
        } else {
            rgb.extend_from_slice(&px[..3]);
        }
    }
    RgbImage::from_raw(ow, oh, rgb).ok_or_else(|| ScanError::invalid("buffer size mismatch"))
}

fn rotate_quarters(img: RgbImage, quarters: u8) -> RgbImage {
    match quarters % 4 {
        1 => image::imageops::rotate90(&img),
        2 => image::imageops::rotate180(&img),
        3 => image::imageops::rotate270(&img),
        _ => img,
    }
}

/// BT.601 luma with integer weights.
#[inline]
fn luma(r: u8, g: u8, b: u8) -> u8 {
    ((77 * r as u32 + 150 * g as u32 + 29 * b as u32 + 128) >> 8) as u8
}

fn rgb_to_luma(rgb: &[u8]) -> Vec<u8> {
    rgb.chunks_exact(3)
        .map(|p| luma(p[0], p[1], p[2]))
        .collect()
}

/// Quarter-scale binary image for skew estimation: dark pixels (0) are those
/// clearly below their local mean, which keeps text and drops soft shadows.
pub(crate) fn skew_binary_quarter(data: &[u8], w: u32, h: u32, ch: usize) -> GrayImage {
    let qw = w.div_ceil(4).max(1);
    let qh = h.div_ceil(4).max(1);
    let small = downscale_area(data, w, h, ch, qw, qh);
    let gray = if ch == 3 { rgb_to_luma(&small) } else { small };
    let (qw_us, qh_us) = (qw as usize, qh as usize);
    let stride = qw_us + 1;
    let mut integral = vec![0u64; stride * (qh_us + 1)];
    for y in 0..qh_us {
        let mut run = 0u64;
        for x in 0..qw_us {
            run += gray[y * qw_us + x] as u64;
            integral[(y + 1) * stride + x + 1] = integral[y * stride + x + 1] + run;
        }
    }
    let radius = 8usize;
    GrayImage::from_fn(qw, qh, |x, y| {
        let (x, y) = (x as usize, y as usize);
        let (xa, xb) = (x.saturating_sub(radius), (x + radius + 1).min(qw_us));
        let (ya, yb) = (y.saturating_sub(radius), (y + radius + 1).min(qh_us));
        let sum = integral[yb * stride + xb] + integral[ya * stride + xa]
            - integral[ya * stride + xb]
            - integral[yb * stride + xa];
        let n = ((xb - xa) * (yb - ya)) as u64;
        let v = gray[y * qw_us + x] as u64;
        if v * 100 * n < sum * 85 {
            image::Luma([0])
        } else {
            image::Luma([255])
        }
    })
}

/// Angle in degrees that `rotate_small` must apply to make text lines
/// horizontal: the candidate in ±3° (0.25° steps) whose horizontal projection
/// profile of dark pixels has the largest variance. Ties keep the smaller
/// correction; pages with almost no dark pixels return 0.
pub(crate) fn estimate_skew_degrees(binary_quarter: &GrayImage) -> f32 {
    let (w, h) = binary_quarter.dimensions();
    let (cx, cy) = (w as f32 / 2.0, h as f32 / 2.0);
    let points: Vec<(f32, f32)> = binary_quarter
        .enumerate_pixels()
        .filter(|(_, _, p)| p[0] < 128)
        .map(|(x, y, _)| (x as f32 + 0.5 - cx, y as f32 + 0.5 - cy))
        .collect();
    if points.len() < 32 {
        return 0.0;
    }
    let margin = (w as f32 * DESKEW_MAX_DEGREES.to_radians().sin()).ceil() + 2.0;
    let bins = (h as f32 + 2.0 * margin).ceil() as usize + 1;
    let mut hist = vec![0u64; bins];
    let steps = (DESKEW_MAX_DEGREES / DESKEW_STEP_DEGREES).round() as i32;
    let mut best = (0.0f32, 0u64);
    let mut level_score = 0u64;
    for i in 0..=(2 * steps) {
        // 0, +1, -1, +2, -2, …: smaller corrections are tried first and win ties.
        let k = if i % 2 == 1 { (i + 1) / 2 } else { -(i / 2) };
        let angle = k as f32 * DESKEW_STEP_DEGREES;
        let (sin, cos) = angle.to_radians().sin_cos();
        hist.fill(0);
        for &(x, y) in &points {
            let yr = -x * sin + y * cos + cy + margin;
            let bin = (yr.max(0.0) as usize).min(bins - 1);
            hist[bin] += 1;
        }
        let score: u64 = hist.iter().map(|c| c * c).sum();
        if i == 0 {
            level_score = score;
        }
        if score > best.1 {
            best = (angle, score);
        }
    }
    if (best.1 as f64) < level_score as f64 * DESKEW_MIN_GAIN {
        return 0.0;
    }
    best.0
}

/// Rotates the image content by `degrees` (positive is counter-clockwise on
/// screen) about its centre, keeping the size; uncovered corners are white.
#[cfg(test)]
pub(crate) fn rotate_small<P: Pixel<Subpixel = u8>>(
    img: &ImageBuffer<P, Vec<u8>>,
    degrees: f32,
) -> ImageBuffer<P, Vec<u8>> {
    let (w, h) = img.dimensions();
    let ch = P::CHANNEL_COUNT as usize;
    let data = rotate_small_raw(img.as_raw(), w, h, ch, degrees, &[255u8; 4][..ch]);
    ImageBuffer::from_raw(w, h, data).expect("rotation keeps the buffer size")
}

/// `rotate_small` on an interleaved buffer; corners the rotation uncovers
/// get `fill` (one value per channel), normally the page's paper colour.
fn rotate_small_raw(src: &[u8], w: u32, h: u32, ch: usize, degrees: f32, fill: &[u8]) -> Vec<u8> {
    let (wu, hu) = (w as usize, h as usize);
    let (sin, cos) = degrees.to_radians().sin_cos();
    let (cx, cy) = (w as f32 / 2.0, h as f32 / 2.0);
    let mut out: Vec<u8> = fill.iter().copied().cycle().take(wu * hu * ch).collect();
    for v in 0..hu {
        let dy = v as f32 + 0.5 - cy;
        for u in 0..wu {
            let dx = u as f32 + 0.5 - cx;
            // Inverse of the forward map (x, y) -> (x·cos + y·sin, −x·sin + y·cos).
            let sx = dx * cos - dy * sin + cx - 0.5;
            let sy = dx * sin + dy * cos + cy - 0.5;
            if sx < 0.0 || sy < 0.0 || sx > (w - 1) as f32 || sy > (h - 1) as f32 {
                continue;
            }
            let (x0, y0) = (sx.floor() as usize, sy.floor() as usize);
            let (x1, y1) = ((x0 + 1).min(wu - 1), (y0 + 1).min(hu - 1));
            let (fx, fy) = (sx - x0 as f32, sy - y0 as f32);
            for c in 0..ch {
                let p = |x: usize, y: usize| src[(y * wu + x) * ch + c] as f32;
                let top = p(x0, y0) * (1.0 - fx) + p(x1, y0) * fx;
                let bottom = p(x0, y1) * (1.0 - fx) + p(x1, y1) * fx;
                out[(v * wu + u) * ch + c] = (top * (1.0 - fy) + bottom * fy).round() as u8;
            }
        }
    }
    out
}

/// Paper colour of a page: per channel, the 90th percentile of every fourth
/// pixel of every fourth row. Text and pictures cover far less than 90 % of
/// a page, so the percentile lands on paper. Gray input fills only index 0.
pub(crate) fn estimate_paper_color(data: &[u8], w: u32, h: u32, ch: usize) -> [u8; 3] {
    let (wu, hu) = (w as usize, h as usize);
    let mut hist = [[0u32; 256]; 3];
    let mut n = 0u32;
    for y in (0..hu).step_by(4) {
        for x in (0..wu).step_by(4) {
            let i = (y * wu + x) * ch;
            for c in 0..ch {
                hist[c][data[i + c] as usize] += 1;
            }
            n += 1;
        }
    }
    let mut paper = [255u8; 3];
    for c in 0..ch {
        paper[c] = percentile_of(&hist[c], n, 0.90);
    }
    paper
}

/// Smallest value whose cumulative count reaches `q · n`.
fn percentile_of(hist: &[u32; 256], n: u32, q: f32) -> u8 {
    let target = ((n as f64) * q as f64).ceil().max(1.0) as u64;
    let mut cum = 0u64;
    for (v, &c) in hist.iter().enumerate() {
        cum += c as u64;
        if cum >= target {
            return v as u8;
        }
    }
    255
}

#[cfg(test)]
pub(crate) fn normalize_illumination_gray(
    img: &mut GrayImage,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    let (w, h) = img.dimensions();
    normalize_illumination_raw(img, w, h, 1, cancel)
}

#[cfg(test)]
pub(crate) fn normalize_illumination_rgb(
    img: &mut RgbImage,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    let (w, h) = img.dimensions();
    normalize_illumination_raw(img, w, h, 3, cancel)
}

/// Divides each channel by its estimated paper background, so the paper
/// becomes white and soft shadows vanish: `out = I / bg × 255`. The
/// background is a quarter-scale morphological closing (maximum, then
/// minimum with the same radius) followed by a small box blur, upsampled
/// bilinearly per row. Dark regions with sharp outlines are pictures (see
/// `picture_mask`): they are divided by the paper level only, so they keep
/// their tone and hue while the paper around them turns white.
fn normalize_illumination_raw(
    data: &mut [u8],
    w: u32,
    h: u32,
    ch: usize,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    let qw = w.div_ceil(4).max(1);
    let qh = h.div_ceil(4).max(1);
    let small = downscale_area(data, w, h, ch, qw, qh);
    let (qw_us, qh_us) = (qw as usize, qh as usize);
    let radius = (qw.max(qh) / 64).clamp(3, 32) as usize;
    let mut closed_planes: Vec<Vec<u8>> = Vec::with_capacity(ch);
    let mut papers: Vec<f32> = Vec::with_capacity(ch);
    for c in 0..ch {
        let plane: Vec<u8> = small.iter().skip(c).step_by(ch).copied().collect();
        // Closing: the maximum removes text, the minimum with the same radius
        // pulls the result back to the edges of shadows and pictures.
        let maxed = max_filter(&plane, qw_us, qh_us, radius);
        let closed = min_filter(&maxed, qw_us, qh_us, radius);
        let mut hist = [0u32; 256];
        for &v in &closed {
            hist[v as usize] += 1;
        }
        let paper = (percentile_of(&hist, closed.len() as u32, PAPER_PERCENTILE) as f32)
            .max(MIN_BACKGROUND);
        closed_planes.push(closed);
        papers.push(paper);
    }
    drop(small);
    cancel.check()?;

    // Darkness relative to the paper, taken from the darkest channel so a
    // coloured picture counts as dark even when one channel is near paper.
    let ratio: Vec<f32> = (0..qw_us * qh_us)
        .map(|i| {
            (0..ch)
                .map(|c| closed_planes[c][i] as f32 / papers[c])
                .fold(f32::INFINITY, f32::min)
        })
        .collect();
    let picture = picture_mask(&ratio, qw_us, qh_us);
    drop(ratio);
    let mut planes: Vec<Vec<f32>> = Vec::with_capacity(ch);
    for (closed, &paper) in closed_planes.iter().zip(&papers) {
        let mut bg = box_blur(closed, qw_us, qh_us, ILLUMINATION_BLUR_RADIUS);
        for (v, &is_picture) in bg.iter_mut().zip(&picture) {
            *v = if is_picture {
                paper
            } else {
                v.max(SHADOW_MIN_RATIO * paper).max(MIN_BACKGROUND)
            };
        }
        planes.push(bg);
    }
    drop(closed_planes);
    cancel.check()?;

    let (wu, hu) = (w as usize, h as usize);
    let fx = w as f32 / qw as f32;
    let fy = h as f32 / qh as f32;
    let columns: Vec<(usize, usize, f32)> = (0..wu)
        .map(|x| bilinear_tap((x as f32 + 0.5) / fx - 0.5, qw_us))
        .collect();
    for y in 0..hu {
        if y as u32 % CANCEL_POLL_ROWS == 0 {
            cancel.check()?;
        }
        let (y0, y1, ay) = bilinear_tap((y as f32 + 0.5) / fy - 0.5, qh_us);
        let row = &mut data[y * wu * ch..(y + 1) * wu * ch];
        for (x, &(x0, x1, ax)) in columns.iter().enumerate() {
            for (c, plane) in planes.iter().enumerate() {
                let top = plane[y0 * qw_us + x0] * (1.0 - ax) + plane[y0 * qw_us + x1] * ax;
                let bottom = plane[y1 * qw_us + x0] * (1.0 - ax) + plane[y1 * qw_us + x1] * ax;
                let bg = (top * (1.0 - ay) + bottom * ay).max(MIN_BACKGROUND);
                let v = &mut row[x * ch + c];
                *v = (*v as f32 * 255.0 / bg).round().min(255.0) as u8;
            }
        }
    }
    Ok(())
}

/// Marks quarter-scale pixels that belong to pictures rather than shadows.
///
/// Dark regions (4-connected pixels with `ratio < DARK_REGION_RATIO`) are
/// told apart by their outline: a shadow's penumbra changes the background
/// slowly, while a printed picture starts with a step. A region is a picture
/// when at least half of its boundary pixels are sharp
/// (`PICTURE_EDGE_JUMP`). Image borders are not boundaries, so a shadow that
/// runs off the page is still a shadow. A shadow that overlaps a picture
/// forms one region and is judged by its outer outline.
fn picture_mask(ratio: &[f32], w: usize, h: usize) -> Vec<bool> {
    let dark = |i: usize| ratio[i] < DARK_REGION_RATIO;
    let mut seen = vec![false; w * h];
    let mut picture = vec![false; w * h];
    let mut region: Vec<usize> = Vec::new();
    for start in 0..w * h {
        if seen[start] || !dark(start) {
            continue;
        }
        region.clear();
        region.push(start);
        seen[start] = true;
        let (mut boundary, mut sharp) = (0usize, 0usize);
        let mut next = 0;
        while next < region.len() {
            let i = region[next];
            next += 1;
            let (x, y) = (i % w, i / w);
            let mut on_boundary = false;
            let neighbours = [
                (x > 0).then(|| i - 1),
                (x + 1 < w).then(|| i + 1),
                (y > 0).then(|| i - w),
                (y + 1 < h).then(|| i + w),
            ];
            for n in neighbours.into_iter().flatten() {
                if !dark(n) {
                    on_boundary = true;
                } else if !seen[n] {
                    seen[n] = true;
                    region.push(n);
                }
            }
            if on_boundary {
                boundary += 1;
                let (mut lo, mut hi) = (f32::INFINITY, f32::NEG_INFINITY);
                for yy in y.saturating_sub(1)..=(y + 1).min(h - 1) {
                    for xx in x.saturating_sub(1)..=(x + 1).min(w - 1) {
                        let v = ratio[yy * w + xx];
                        lo = lo.min(v);
                        hi = hi.max(v);
                    }
                }
                sharp += (hi - lo >= PICTURE_EDGE_JUMP) as usize;
            }
        }
        if boundary > 0 && 2 * sharp >= boundary {
            for &i in &region {
                picture[i] = true;
            }
        }
    }
    picture
}

/// Two neighbouring sample indices and the weight of the second for a
/// continuous coordinate clamped to `[0, n − 1]`.
fn bilinear_tap(pos: f32, n: usize) -> (usize, usize, f32) {
    let pos = pos.clamp(0.0, (n - 1) as f32);
    let i0 = pos.floor() as usize;
    let i1 = (i0 + 1).min(n - 1);
    (i0, i1, pos - i0 as f32)
}

/// Separable maximum over a `(2r + 1)²` window clipped at the borders.
fn max_filter(src: &[u8], w: usize, h: usize, r: usize) -> Vec<u8> {
    rank_filter(src, w, h, r, true)
}

/// Separable minimum over a `(2r + 1)²` window clipped at the borders.
fn min_filter(src: &[u8], w: usize, h: usize, r: usize) -> Vec<u8> {
    rank_filter(src, w, h, r, false)
}

fn rank_filter(src: &[u8], w: usize, h: usize, r: usize, max: bool) -> Vec<u8> {
    let pick = |a: u8, b: u8| if max { a.max(b) } else { a.min(b) };
    let mut tmp = vec![0u8; w * h];
    for y in 0..h {
        let row = &src[y * w..(y + 1) * w];
        for x in 0..w {
            let window = &row[x.saturating_sub(r)..(x + r + 1).min(w)];
            tmp[y * w + x] = window.iter().copied().reduce(pick).unwrap_or(0);
        }
    }
    let mut out = vec![0u8; w * h];
    for y in 0..h {
        let (ya, yb) = (y.saturating_sub(r), (y + r + 1).min(h));
        for x in 0..w {
            out[y * w + x] = (ya..yb).map(|yy| tmp[yy * w + x]).reduce(pick).unwrap_or(0);
        }
    }
    out
}

/// Separable box mean over a `(2r + 1)²` window clipped at the borders.
fn box_blur(src: &[u8], w: usize, h: usize, r: usize) -> Vec<f32> {
    let mut tmp = vec![0f32; w * h];
    for y in 0..h {
        let mut prefix = vec![0u32; w + 1];
        for x in 0..w {
            prefix[x + 1] = prefix[x] + src[y * w + x] as u32;
        }
        for x in 0..w {
            let (a, b) = (x.saturating_sub(r), (x + r + 1).min(w));
            tmp[y * w + x] = (prefix[b] - prefix[a]) as f32 / (b - a) as f32;
        }
    }
    let mut out = vec![0f32; w * h];
    let mut prefix = vec![0f64; h + 1];
    for x in 0..w {
        for y in 0..h {
            prefix[y + 1] = prefix[y] + tmp[y * w + x] as f64;
        }
        for y in 0..h {
            let (a, b) = (y.saturating_sub(r), (y + r + 1).min(h));
            out[y * w + x] = ((prefix[b] - prefix[a]) / (b - a) as f64) as f32;
        }
    }
    out
}

/// Removes isolated specks from a bilevel page (black 0, white 255).
///
/// A speck is an 8-connected black component of at most `max_area` pixels
/// with no other black pixel within `isolation` pixels of its bounding box.
/// Small marks close to other ink (dots of i, ç, ş, Arabic letters, full
/// stops) are kept, as is every larger component. Returns the number of
/// components removed.
///
/// Components are explored with a search capped at `max_area + 1` pixels.
/// Pixels of larger components are marked as they are met, so every black
/// pixel is explored a bounded number of times and no label image exists.
pub(crate) fn remove_isolated_specks(
    data: &mut [u8],
    w: u32,
    h: u32,
    max_area: usize,
    isolation: u32,
    cancel: &CancelToken,
) -> Result<usize, ScanError> {
    // Black pixels already handled and kept; restored to 0 at the end.
    const KEPT: u8 = 1;
    // Pixels of the component being examined.
    const CURRENT: u8 = 2;
    let (wu, hu) = (w as usize, h as usize);
    let iso = isolation as usize;
    let mut comp: Vec<usize> = Vec::with_capacity(max_area + 1);
    let mut removed = 0usize;
    for start in 0..wu * hu {
        if start % (wu * CANCEL_POLL_ROWS as usize) == 0 {
            cancel.check()?;
        }
        if data[start] != 0 {
            continue;
        }
        comp.clear();
        comp.push(start);
        data[start] = CURRENT;
        let mut large = false;
        let mut next = 0;
        'search: while next < comp.len() {
            let (x, y) = (comp[next] % wu, comp[next] / wu);
            next += 1;
            for ny in y.saturating_sub(1)..=(y + 1).min(hu - 1) {
                for nx in x.saturating_sub(1)..=(x + 1).min(wu - 1) {
                    let i = ny * wu + nx;
                    match data[i] {
                        0 => {
                            if comp.len() > max_area {
                                large = true;
                                break 'search;
                            }
                            data[i] = CURRENT;
                            comp.push(i);
                        }
                        KEPT => {
                            large = true;
                            break 'search;
                        }
                        _ => {}
                    }
                }
            }
        }
        if large || comp.len() > max_area {
            for &i in &comp {
                data[i] = KEPT;
            }
            continue;
        }
        let (mut x0, mut y0, mut x1, mut y1) = (usize::MAX, usize::MAX, 0, 0);
        for &i in &comp {
            let (x, y) = (i % wu, i / wu);
            x0 = x0.min(x);
            y0 = y0.min(y);
            x1 = x1.max(x);
            y1 = y1.max(y);
        }
        let near_ink = (y0.saturating_sub(iso)..=(y1 + iso).min(hu - 1)).any(|yy| {
            let row = &data[yy * wu..(yy + 1) * wu];
            row[x0.saturating_sub(iso)..=(x1 + iso).min(wu - 1)]
                .iter()
                .any(|&v| v == 0 || v == KEPT)
        });
        let value = if near_ink { KEPT } else { 255 };
        removed += (!near_ink) as usize;
        for &i in &comp {
            data[i] = value;
        }
    }
    for v in data.iter_mut() {
        if *v == KEPT {
            *v = 0;
        }
    }
    Ok(removed)
}

/// Self-guided box filter (He et al.) per channel: `q = mean(a)·I + mean(b)`
/// with `a = var / (var + eps)`, `b = (1 − a)·mean`. Flat areas are smoothed,
/// edges with variance far above `eps` pass through. Computed in row strips;
/// each strip holds integrals only for the rows its windows reach.
fn guided_denoise(
    src: &[u8],
    w: u32,
    h: u32,
    ch: usize,
    r: u32,
    eps: f32,
    cancel: &CancelToken,
) -> Result<Vec<u8>, ScanError> {
    let (wu, hu, r) = (w as usize, h as usize, r as usize);
    let stride = wu + 1;
    let strip = GUIDED_STRIP_ROWS as usize;
    let mut out = vec![0u8; src.len()];
    let mut sum = Vec::new();
    let mut sq = Vec::new();
    let mut a = Vec::new();
    let mut b = Vec::new();
    let mut sum_a = Vec::new();
    let mut sum_b = Vec::new();
    let mut y0 = 0usize;
    while y0 < hu {
        cancel.check()?;
        let y1 = (y0 + strip).min(hu);
        let (ra0, ra1) = (y0.saturating_sub(r), (y1 + r).min(hu));
        let (ri0, ri1) = (ra0.saturating_sub(r), (ra1 + r).min(hu));
        for c in 0..ch {
            // Integrals of I and I² over rows [ri0, ri1).
            let rows_i = ri1 - ri0;
            sum.clear();
            sum.resize(stride * (rows_i + 1), 0u64);
            sq.clear();
            sq.resize(stride * (rows_i + 1), 0u64);
            for yy in 0..rows_i {
                let (mut rs, mut rq) = (0u64, 0u64);
                for x in 0..wu {
                    let v = src[((ri0 + yy) * wu + x) * ch + c] as u64;
                    rs += v;
                    rq += v * v;
                    sum[(yy + 1) * stride + x + 1] = sum[yy * stride + x + 1] + rs;
                    sq[(yy + 1) * stride + x + 1] = sq[yy * stride + x + 1] + rq;
                }
            }
            // a and b for rows [ra0, ra1).
            let rows_a = ra1 - ra0;
            a.clear();
            a.resize(rows_a * wu, 0f32);
            b.clear();
            b.resize(rows_a * wu, 0f32);
            for yy in 0..rows_a {
                let y = ra0 + yy;
                let (ya, yb) = (y.saturating_sub(r) - ri0, (y + r + 1).min(hu) - ri0);
                for x in 0..wu {
                    let (xa, xb) = (x.saturating_sub(r), (x + r + 1).min(wu));
                    let n = ((yb - ya) * (xb - xa)) as f32;
                    let s = (sum[yb * stride + xb] + sum[ya * stride + xa]
                        - sum[ya * stride + xb]
                        - sum[yb * stride + xa]) as f32;
                    let q = (sq[yb * stride + xb] + sq[ya * stride + xa]
                        - sq[ya * stride + xb]
                        - sq[yb * stride + xa]) as f32;
                    let mean = s / n;
                    let var = (q / n - mean * mean).max(0.0);
                    let ak = var / (var + eps);
                    a[yy * wu + x] = ak;
                    b[yy * wu + x] = (1.0 - ak) * mean;
                }
            }
            // Integrals of a and b over rows [ra0, ra1).
            sum_a.clear();
            sum_a.resize(stride * (rows_a + 1), 0f64);
            sum_b.clear();
            sum_b.resize(stride * (rows_a + 1), 0f64);
            for yy in 0..rows_a {
                let (mut rs_a, mut rs_b) = (0f64, 0f64);
                for x in 0..wu {
                    rs_a += a[yy * wu + x] as f64;
                    rs_b += b[yy * wu + x] as f64;
                    sum_a[(yy + 1) * stride + x + 1] = sum_a[yy * stride + x + 1] + rs_a;
                    sum_b[(yy + 1) * stride + x + 1] = sum_b[yy * stride + x + 1] + rs_b;
                }
            }
            for y in y0..y1 {
                let (ya, yb) = (y.saturating_sub(r) - ra0, (y + r + 1).min(hu) - ra0);
                for x in 0..wu {
                    let (xa, xb) = (x.saturating_sub(r), (x + r + 1).min(wu));
                    let n = ((yb - ya) * (xb - xa)) as f64;
                    let box_sum = |t: &[f64]| {
                        t[yb * stride + xb] + t[ya * stride + xa]
                            - t[ya * stride + xb]
                            - t[yb * stride + xa]
                    };
                    let mean_a = box_sum(&sum_a) / n;
                    let mean_b = box_sum(&sum_b) / n;
                    let i = (y * wu + x) * ch + c;
                    out[i] = (mean_a * src[i] as f64 + mean_b).round().clamp(0.0, 255.0) as u8;
                }
            }
        }
        y0 = y1;
    }
    Ok(out)
}

/// Brightness offset (`brightness × 128`) and contrast gain around mid-gray,
/// through one lookup table.
fn adjust_levels(data: &mut [u8], brightness: f32, contrast: f32) {
    if brightness == 0.0 && contrast == 1.0 {
        return;
    }
    let mut lut = [0u8; 256];
    for (v, slot) in lut.iter_mut().enumerate() {
        let x = (v as f32 - 128.0) * contrast + 128.0 + brightness * 128.0;
        *slot = x.round().clamp(0.0, 255.0) as u8;
    }
    for v in data.iter_mut() {
        *v = lut[*v as usize];
    }
}

#[cfg(test)]
pub(crate) fn unsharp_gray(
    img: &mut GrayImage,
    sigma: f32,
    amount: f32,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    let (w, h) = img.dimensions();
    unsharp_raw(img, w, h, 1, sigma, amount, cancel)
}

/// Unsharp mask `I + amount · (I − G_σ * I)` with a separable Gaussian. The
/// horizontally blurred rows live in a ring of `2R + 1` rows; row `y` is
/// overwritten only after row `y + R` has been read, so the filter runs in
/// place.
fn unsharp_raw(
    data: &mut [u8],
    w: u32,
    h: u32,
    ch: usize,
    sigma: f32,
    amount: f32,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    if amount <= 0.0 || sigma <= 0.0 {
        return Ok(());
    }
    let (wu, hu) = (w as usize, h as usize);
    let radius = ((3.0 * sigma).ceil() as usize).max(1);
    let mut kernel: Vec<f32> = (0..=2 * radius)
        .map(|i| {
            let d = i as f32 - radius as f32;
            (-(d * d) / (2.0 * sigma * sigma)).exp()
        })
        .collect();
    let total: f32 = kernel.iter().sum();
    kernel.iter_mut().for_each(|k| *k /= total);

    let ring_len = 2 * radius + 1;
    let row_len = wu * ch;
    let mut ring = vec![0f32; ring_len * row_len];
    let hblur = |data: &[u8], y: usize, dst: &mut [f32]| {
        let row = &data[y * row_len..(y + 1) * row_len];
        for x in 0..wu {
            for c in 0..ch {
                let mut v = 0f32;
                for (k, kw) in kernel.iter().enumerate() {
                    let sx = (x + k).saturating_sub(radius).min(wu - 1);
                    v += row[sx * ch + c] as f32 * kw;
                }
                dst[x * ch + c] = v;
            }
        }
    };
    for y in 0..radius.min(hu) {
        hblur(data, y, &mut ring[(y % ring_len) * row_len..][..row_len]);
    }
    let mut blurred = vec![0f32; row_len];
    for y in 0..hu {
        if y as u32 % CANCEL_POLL_ROWS == 0 {
            cancel.check()?;
        }
        let ahead = y + radius;
        if ahead < hu {
            hblur(
                data,
                ahead,
                &mut ring[(ahead % ring_len) * row_len..][..row_len],
            );
        }
        blurred.fill(0.0);
        for (k, kw) in kernel.iter().enumerate() {
            let sy = (y + k).saturating_sub(radius).min(hu - 1);
            let src = &ring[(sy % ring_len) * row_len..][..row_len];
            for (acc, v) in blurred.iter_mut().zip(src) {
                *acc += kw * v;
            }
        }
        let row = &mut data[y * row_len..(y + 1) * row_len];
        for (v, g) in row.iter_mut().zip(&blurred) {
            let x = *v as f32;
            *v = (x + amount * (x - g)).round().clamp(0.0, 255.0) as u8;
        }
    }
    Ok(())
}

#[cfg(test)]
pub(crate) fn clahe_gray(
    img: &mut GrayImage,
    clip_limit: f32,
    tiles: u32,
    protect_paper: bool,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    let (w, h) = img.dimensions();
    clahe_raw(img, w, h, 1, clip_limit, tiles, protect_paper, cancel)
}

/// Contrast-limited adaptive histogram equalization of the luma. Tile
/// histograms are clipped at `clip_limit` times the mean bin height and the
/// excess is spread over all bins; mappings of the four nearest tiles are
/// interpolated bilinearly. A tile with a single gray level maps to itself,
/// so flat areas are left unchanged.
///
/// With `protect_paper`, the paper level is the 75th luma percentile minus
/// `CLAHE_PAPER_MARGIN`: luma at or above it is unchanged, and the mapping
/// fades in over `CLAHE_PAPER_RAMP` levels below it. Clean paper keeps its
/// flat white instead of having its sensor noise stretched; ink and pictures
/// get the full mapping.
///
/// Colour pixels are scaled by the luma gain `new / old`, capped so no channel
/// clips, which keeps hue and saturation.
#[allow(clippy::too_many_arguments)]
fn clahe_raw(
    data: &mut [u8],
    w: u32,
    h: u32,
    ch: usize,
    clip_limit: f32,
    tiles: u32,
    protect_paper: bool,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    if tiles == 0 || w < tiles || h < tiles {
        return Ok(());
    }
    let (wu, hu) = (w as usize, h as usize);
    let tw = wu.div_ceil(tiles as usize);
    let th = hu.div_ceil(tiles as usize);
    let ntx = wu.div_ceil(tw);
    let nty = hu.div_ceil(th);
    let pixel_luma = |p: &[u8]| {
        if ch == 3 {
            luma(p[0], p[1], p[2])
        } else {
            p[0]
        }
    };

    let mut hist = vec![0u32; ntx * nty * 256];
    let mut global = [0u32; 256];
    for y in 0..hu {
        let ty = y / th;
        for x in 0..wu {
            let l = pixel_luma(&data[(y * wu + x) * ch..]);
            hist[(ty * ntx + x / tw) * 256 + l as usize] += 1;
            global[l as usize] += 1;
        }
    }
    cancel.check()?;

    let mut weight = [1f32; 256];
    if protect_paper {
        let paper = percentile_of(&global, (wu * hu) as u32, 0.75) as i32 - CLAHE_PAPER_MARGIN;
        for (l, wt) in weight.iter_mut().enumerate() {
            *wt = ((paper - l as i32) as f32 / CLAHE_PAPER_RAMP).clamp(0.0, 1.0);
        }
    }

    let mut luts = vec![0u8; ntx * nty * 256];
    for (tile, lut) in luts.chunks_exact_mut(256).enumerate() {
        let bins = &mut hist[tile * 256..(tile + 1) * 256];
        let count: u32 = bins.iter().sum();
        let used = bins.iter().filter(|&&c| c > 0).count();
        if count == 0 || used <= 1 {
            for (v, slot) in lut.iter_mut().enumerate() {
                *slot = v as u8;
            }
            continue;
        }
        let limit = ((clip_limit * count as f32 / 256.0) as u32).max(1);
        let mut excess = 0u32;
        for c in bins.iter_mut() {
            if *c > limit {
                excess += *c - limit;
                *c = limit;
            }
        }
        let batch = excess / 256;
        let residual = (excess % 256) as usize;
        for (i, c) in bins.iter_mut().enumerate() {
            *c += batch + (i < residual) as u32;
        }
        let mut cdf = 0u32;
        for (slot, c) in lut.iter_mut().zip(bins.iter()) {
            cdf += c;
            *slot = ((cdf as f64 * 255.0 / count as f64).round()).min(255.0) as u8;
        }
    }

    let columns: Vec<(usize, usize, f32)> = (0..wu)
        .map(|x| bilinear_tap((x as f32 + 0.5) / tw as f32 - 0.5, ntx))
        .collect();
    for y in 0..hu {
        if y as u32 % CANCEL_POLL_ROWS == 0 {
            cancel.check()?;
        }
        let (ty0, ty1, ay) = bilinear_tap((y as f32 + 0.5) / th as f32 - 0.5, nty);
        for (x, &(tx0, tx1, ax)) in columns.iter().enumerate() {
            let i = (y * wu + x) * ch;
            let l = pixel_luma(&data[i..]) as usize;
            if weight[l] == 0.0 {
                continue;
            }
            let at = |ty: usize, tx: usize| luts[(ty * ntx + tx) * 256 + l] as f32;
            let top = at(ty0, tx0) * (1.0 - ax) + at(ty0, tx1) * ax;
            let bottom = at(ty1, tx0) * (1.0 - ax) + at(ty1, tx1) * ax;
            let mapped = top * (1.0 - ay) + bottom * ay;
            let target = l as f32 + weight[l] * (mapped - l as f32);
            if ch == 1 {
                data[i] = target.round().clamp(0.0, 255.0) as u8;
            } else if l == 0 {
                let v = target.round().clamp(0.0, 255.0) as u8;
                data[i..i + ch].fill(v);
            } else {
                let px = &mut data[i..i + ch];
                let top_channel = *px.iter().max().unwrap_or(&1) as f32;
                let gain = (target / l as f32).min(255.0 / top_channel);
                for v in px.iter_mut() {
                    *v = (*v as f32 * gain).round().clamp(0.0, 255.0) as u8;
                }
            }
        }
    }
    Ok(())
}

/// Sauvola window for a page: 1/40 of the short side, at least
/// `DEFAULT_SAUVOLA_WINDOW_MIN`, always odd.
pub(crate) fn sauvola_window(w: u32, h: u32) -> u32 {
    (w.min(h) / 40).max(DEFAULT_SAUVOLA_WINDOW_MIN) | 1
}

/// Integral buffers for one Sauvola strip: `strip_rows + window` image rows of
/// sums and sums of squares, independent of the page height.
pub(crate) struct SauvolaScratch {
    sum: Vec<u64>,
    sq: Vec<u64>,
}

impl SauvolaScratch {
    pub(crate) fn new(width: u32, height: u32, window: u32, strip_rows: u32) -> Self {
        let rows = (strip_rows.max(1) + window).min(height) as usize + 1;
        let len = rows * (width as usize + 1);
        Self {
            sum: vec![0; len],
            sq: vec![0; len],
        }
    }

    #[cfg(test)]
    pub(crate) fn bytes(&self) -> usize {
        (self.sum.len() + self.sq.len()) * std::mem::size_of::<u64>()
    }
}

/// Sauvola threshold of one pixel from exact integer window sums; shared by
/// the strip and the full-image paths so both give identical output.
#[inline]
fn sauvola_pixel(v: u8, sum: u64, sq: u64, n: u64, k: f64) -> u8 {
    let n = n as f64;
    let mean = sum as f64 / n;
    let var = (sq as f64 / n - mean * mean).max(0.0);
    let threshold = mean * (1.0 + k * (var.sqrt() / SAUVOLA_R - 1.0));
    if v as f64 <= threshold { 0 } else { 255 }
}

/// Sauvola binarization (text 0, paper 255) with a `window × window`
/// neighbourhood clipped at the borders. Integrals are built per strip of
/// `strip_rows` output rows plus the window overlap, so memory does not grow
/// with the page height.
pub(crate) fn sauvola(
    img: &GrayImage,
    window: u32,
    k: f32,
    strip_rows: u32,
    cancel: &CancelToken,
) -> Result<GrayImage, ScanError> {
    let (w, h) = img.dimensions();
    let (wu, hu) = (w as usize, h as usize);
    let half = (window / 2) as usize;
    let strip = strip_rows.max(1) as usize;
    let stride = wu + 1;
    let src = img.as_raw();
    let k = k as f64;
    let mut scratch = SauvolaScratch::new(w, h, window, strip_rows);
    let mut out = vec![0u8; wu * hu];
    let mut y0 = 0usize;
    while y0 < hu {
        cancel.check()?;
        let y1 = (y0 + strip).min(hu);
        let ri0 = y0.saturating_sub(half);
        let ri1 = (y1 + half).min(hu);
        let rows = ri1 - ri0;
        for yy in 0..rows {
            let (mut rs, mut rq) = (0u64, 0u64);
            for x in 0..wu {
                let v = src[(ri0 + yy) * wu + x] as u64;
                rs += v;
                rq += v * v;
                scratch.sum[(yy + 1) * stride + x + 1] = scratch.sum[yy * stride + x + 1] + rs;
                scratch.sq[(yy + 1) * stride + x + 1] = scratch.sq[yy * stride + x + 1] + rq;
            }
        }
        for y in y0..y1 {
            let (ya, yb) = (y.saturating_sub(half) - ri0, (y + half + 1).min(hu) - ri0);
            for x in 0..wu {
                let (xa, xb) = (x.saturating_sub(half), (x + half + 1).min(wu));
                let box_sum = |t: &[u64]| {
                    t[yb * stride + xb] + t[ya * stride + xa]
                        - t[ya * stride + xb]
                        - t[yb * stride + xa]
                };
                let n = ((yb - ya) * (xb - xa)) as u64;
                out[y * wu + x] = sauvola_pixel(
                    src[y * wu + x],
                    box_sum(&scratch.sum),
                    box_sum(&scratch.sq),
                    n,
                    k,
                );
            }
        }
        y0 = y1;
    }
    GrayImage::from_raw(w, h, out).ok_or_else(|| ScanError::invalid("buffer size mismatch"))
}

/// Radius of the neighbourhood that finds a stroke's ink and paper levels:
/// wide enough to reach paper past the blurred rim of a stroke and of a
/// thin line drawn beside it.
pub(crate) fn stroke_radius(window: u32) -> usize {
    (window / 16 + 1).clamp(3, 5) as usize
}

/// Smallest ink-to-paper difference, in grey levels, at which a pixel's
/// neighbourhood counts as a stroke edge.
const STROKE_EDGE_CONTRAST: u8 = 40;

/// Smallest amount, summed over the four neighbours, by which a pixel must
/// be darker than its neighbours to count as a dip of its own. Above the
/// pixel noise of a processed page, below the dip of a light stroke beside
/// print.
const STROKE_DIP_MIN: i32 = 6;

/// Turns ink pixels white when they are lighter than the midpoint between
/// the darkest and lightest value within `radius`, wherever that range is at
/// least `STROKE_EDGE_CONTRAST`, one of its eight neighbours is at or below
/// that midpoint (the pixel is the first one past the crossing), and the
/// pixel is not darker than its four neighbours by more than
/// `STROKE_DIP_MIN` in sum. Sauvola's threshold sits close to the local
/// mean, so it counts the blurred rim of a dark stroke as ink and thickens
/// print; the midpoint is where a blurred step edge crosses its true
/// position, and on the light side of that crossing the profile curves
/// down towards the paper level. A separate lighter stroke next to the
/// print (pencil, ballpoint) is a dip of its own: darker than its
/// neighbours, so it keeps Sauvola's result even when the print is its
/// darkest neighbour. The cap only removes ink: paper never turns black, a
/// stroke's core stays black, and flat dark areas (range below the
/// contrast limit) keep Sauvola's result.
///
/// The neighbourhood minimum and maximum are separable: running row
/// extremes (van Herk / Gil-Werman, constant cost per pixel) are kept for
/// the `2 · radius + 1` rows around the current one, and only ink pixels
/// combine them vertically. Extra memory is `2 · (2 · radius + 1)` rows.
pub(crate) fn cap_at_stroke_midpoint(
    gray: &[u8],
    binary: &mut [u8],
    w: u32,
    h: u32,
    radius: usize,
    cancel: &CancelToken,
) -> Result<(), ScanError> {
    let (w, h) = (w as usize, h as usize);
    if w == 0 || h == 0 {
        return Ok(());
    }
    let k = 2 * radius + 1;
    let mut row_lo = vec![0u8; k * w];
    let mut row_hi = vec![0u8; k * w];
    let mut extremes = RunningExtremes::new(w, radius);
    let mut filled = 0usize;
    for y in 0..h {
        if y % CANCEL_POLL_ROWS as usize == 0 {
            cancel.check()?;
        }
        let last = (y + radius).min(h - 1);
        while filled <= last {
            let slot = (filled % k) * w;
            extremes.run(
                &gray[filled * w..(filled + 1) * w],
                &mut row_lo[slot..slot + w],
                &mut row_hi[slot..slot + w],
            );
            filled += 1;
        }
        let (ya, yb) = (y.saturating_sub(radius), last + 1);
        for x in 0..w {
            let i = y * w + x;
            if binary[i] != 0 {
                continue;
            }
            let (mut lo, mut hi) = (u8::MAX, u8::MIN);
            for yy in ya..yb {
                let slot = (yy % k) * w + x;
                lo = lo.min(row_lo[slot]);
                hi = hi.max(row_hi[slot]);
            }
            let v = gray[i];
            if hi - lo < STROKE_EDGE_CONTRAST || 2 * v as u16 <= lo as u16 + hi as u16 {
                continue;
            }
            if x == 0 || y == 0 || x + 1 == w || y + 1 == h {
                continue;
            }
            let near = [gray[i - 1], gray[i + 1], gray[i - w], gray[i + w]];
            let mid2 = lo as u16 + hi as u16;
            let diagonal = [
                gray[i - w - 1],
                gray[i - w + 1],
                gray[i + w - 1],
                gray[i + w + 1],
            ];
            let beside_core = near
                .iter()
                .chain(&diagonal)
                .any(|&n| 2 * (n as u16) <= mid2);
            let around: i32 = near.iter().map(|&n| n as i32).sum();
            // Only the first pixel past the midpoint crossing is rim; a dip of
            // its own is a separate light stroke.
            if beside_core && around - 4 * v as i32 <= STROKE_DIP_MIN {
                binary[i] = 255;
            }
        }
    }
    Ok(())
}

/// Running minimum and maximum over `2 · radius + 1` samples of a row, with
/// the window clipped at the row ends (van Herk / Gil-Werman: block prefix
/// and suffix extremes, three comparisons per sample and extreme).
struct RunningExtremes {
    radius: usize,
    prefix_lo: Vec<u8>,
    suffix_lo: Vec<u8>,
    prefix_hi: Vec<u8>,
    suffix_hi: Vec<u8>,
}

impl RunningExtremes {
    fn new(width: usize, radius: usize) -> Self {
        let k = 2 * radius + 1;
        let padded = (width + 2 * radius).div_ceil(k) * k;
        Self {
            radius,
            prefix_lo: vec![0; padded],
            suffix_lo: vec![0; padded],
            prefix_hi: vec![0; padded],
            suffix_hi: vec![0; padded],
        }
    }

    fn run(&mut self, row: &[u8], lo: &mut [u8], hi: &mut [u8]) {
        let r = self.radius;
        let k = 2 * r + 1;
        let n = self.prefix_lo.len();
        // Padded sample j is row[j − r]; padding never wins (255 for the
        // minimum, 0 for the maximum).
        let at = |j: usize| -> Option<u8> { j.checked_sub(r).and_then(|x| row.get(x).copied()) };
        for j in 0..n {
            let (vl, vh) = at(j).map_or((u8::MAX, u8::MIN), |v| (v, v));
            if j % k == 0 {
                self.prefix_lo[j] = vl;
                self.prefix_hi[j] = vh;
            } else {
                self.prefix_lo[j] = self.prefix_lo[j - 1].min(vl);
                self.prefix_hi[j] = self.prefix_hi[j - 1].max(vh);
            }
        }
        for j in (0..n).rev() {
            let (vl, vh) = at(j).map_or((u8::MAX, u8::MIN), |v| (v, v));
            if j % k == k - 1 {
                self.suffix_lo[j] = vl;
                self.suffix_hi[j] = vh;
            } else {
                self.suffix_lo[j] = self.suffix_lo[j + 1].min(vl);
                self.suffix_hi[j] = self.suffix_hi[j + 1].max(vh);
            }
        }
        // Output x covers padded samples x ..= x + 2r.
        for x in 0..row.len() {
            let e = x + 2 * r;
            lo[x] = self.suffix_lo[x].min(self.prefix_lo[e]);
            hi[x] = self.suffix_hi[x].max(self.prefix_hi[e]);
        }
    }
}

/// Sauvola over one integral of the whole image; reference for the strip path.
#[cfg(test)]
pub(crate) fn sauvola_full_reference(img: &GrayImage, window: u32, k: f32) -> GrayImage {
    let (w, h) = img.dimensions();
    let (wu, hu) = (w as usize, h as usize);
    let half = (window / 2) as usize;
    let stride = wu + 1;
    let src = img.as_raw();
    let mut sum = vec![0u64; stride * (hu + 1)];
    let mut sq = vec![0u64; stride * (hu + 1)];
    for y in 0..hu {
        let (mut rs, mut rq) = (0u64, 0u64);
        for x in 0..wu {
            let v = src[y * wu + x] as u64;
            rs += v;
            rq += v * v;
            sum[(y + 1) * stride + x + 1] = sum[y * stride + x + 1] + rs;
            sq[(y + 1) * stride + x + 1] = sq[y * stride + x + 1] + rq;
        }
    }
    GrayImage::from_fn(w, h, |x, y| {
        let (x, y) = (x as usize, y as usize);
        let (ya, yb) = (y.saturating_sub(half), (y + half + 1).min(hu));
        let (xa, xb) = (x.saturating_sub(half), (x + half + 1).min(wu));
        let box_sum = |t: &[u64]| {
            t[yb * stride + xb] + t[ya * stride + xa] - t[ya * stride + xb] - t[yb * stride + xa]
        };
        let n = ((yb - ya) * (xb - xa)) as u64;
        image::Luma([sauvola_pixel(
            src[y * wu + x],
            box_sum(&sum),
            box_sum(&sq),
            n,
            k as f64,
        )])
    })
}

/// Encodes the page into `part` and syncs it to disk. The encoders write
/// pixel data only: JPEG gets a JFIF header and no EXIF/XMP segments, PNG
/// gets no text or metadata chunks.
fn write_page(
    part: &Path,
    data: &[u8],
    w: u32,
    h: u32,
    ch: usize,
    encoding: PageEncoding,
) -> Result<(), ScanError> {
    let file = File::create(part).map_err(ScanError::io)?;
    let mut writer = BufWriter::new(file);
    let color = if ch == 3 {
        ExtendedColorType::Rgb8
    } else {
        ExtendedColorType::L8
    };
    let encoded = match encoding {
        PageEncoding::Jpeg => {
            JpegEncoder::new_with_quality(&mut writer, JPEG_QUALITY).write_image(data, w, h, color)
        }
        PageEncoding::Bilevel => PngEncoder::new(&mut writer).write_image(data, w, h, color),
    };
    encoded.map_err(|e| match e {
        ImageError::IoError(io) => ScanError::io(io),
        _ => ScanError::invalid("page cannot be encoded"),
    })?;
    let file = writer
        .into_inner()
        .map_err(|e| ScanError::io(e.into_error()))?;
    file.sync_all().map_err(ScanError::io)
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{GrayImage, Luma, Rgb, RgbImage};
    use std::path::{Path, PathBuf};
    use translator::doc_align::DocumentPoint;

    /// Deterministic xorshift generator so synthetic inputs are identical on every run.
    struct Rng(u64);

    impl Rng {
        fn next(&mut self) -> u64 {
            let mut x = self.0;
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            self.0 = x;
            x
        }

        fn below(&mut self, n: u64) -> u64 {
            self.next() % n
        }
    }

    fn never() -> Arc<CancelToken> {
        CancelToken::new()
    }

    fn test_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir()
            .join("okumahane-scan-tests")
            .join(format!("{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn pt(x: f32, y: f32) -> DocumentPoint {
        DocumentPoint { x, y }
    }

    fn full_quad(w: u32, h: u32) -> DocumentQuad {
        DocumentQuad {
            top_left: pt(0.0, 0.0),
            top_right: pt(w as f32, 0.0),
            bottom_right: pt(w as f32, h as f32),
            bottom_left: pt(0.0, h as f32),
        }
    }

    fn default_params() -> FilterParams {
        FilterParams {
            brightness: 0.0,
            contrast: 1.0,
            sharpness: 0.5,
            shadow_removal: true,
            denoise: true,
            deskew: true,
        }
    }

    /// White page with dark word blocks on horizontal text lines.
    fn text_page(w: u32, h: u32, seed: u64) -> GrayImage {
        let mut rng = Rng(seed);
        let mut img = GrayImage::from_pixel(w, h, Luma([235]));
        let mut y = h / 12;
        while y + 14 < h - h / 12 {
            let mut x = w / 10;
            while x < w - w / 10 {
                let word = 20 + rng.below(60) as u32;
                for yy in y..y + 12 {
                    for xx in x..(x + word).min(w - w / 10) {
                        img.put_pixel(xx, yy, Luma([30]));
                    }
                }
                x += word + 12;
            }
            y += 36;
        }
        img
    }

    fn write_jpeg(path: &Path, img: &RgbImage) {
        img.save_with_format(path, image::ImageFormat::Jpeg)
            .unwrap();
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
                .unwrap();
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

    fn dark_centroid(img: &RgbImage, cx: f64, cy: f64, radius: i64) -> (f64, f64) {
        let (mut sx, mut sy, mut n) = (0.0, 0.0, 0.0);
        for y in (cy as i64 - radius)..=(cy as i64 + radius) {
            for x in (cx as i64 - radius)..=(cx as i64 + radius) {
                if x < 0 || y < 0 || x >= img.width() as i64 || y >= img.height() as i64 {
                    continue;
                }
                let p = img.get_pixel(x as u32, y as u32);
                let dark = 255.0 - (p[0] as f64 + p[1] as f64 + p[2] as f64) / 3.0;
                if dark > 128.0 {
                    sx += (x as f64 + 0.5) * dark;
                    sy += (y as f64 + 0.5) * dark;
                    n += dark;
                }
            }
        }
        assert!(n > 0.0, "no marker near ({cx}, {cy})");
        (sx / n, sy / n)
    }

    #[test]
    fn homography_round_trip() {
        // Flat document: white page, thin grid, solid 9x9 markers near each corner.
        let (dw, dh) = (600u32, 800u32);
        let markers = [(40.0, 40.0), (560.0, 40.0), (560.0, 760.0), (40.0, 760.0)];
        let doc = |x: f64, y: f64| -> u8 {
            for (mx, my) in markers {
                if (x - mx).abs() <= 4.5 && (y - my).abs() <= 4.5 {
                    return 0;
                }
            }
            if (x % 50.0) < 1.0 || (y % 50.0) < 1.0 {
                160
            } else {
                250
            }
        };
        let quad = DocumentQuad {
            top_left: pt(130.0, 90.0),
            top_right: pt(820.0, 150.0),
            bottom_right: pt(760.0, 1010.0),
            bottom_left: pt(70.0, 930.0),
        };
        let q = quad.corners();
        let rect = [
            (0.0, 0.0),
            (dw as f64, 0.0),
            (dw as f64, dh as f64),
            (0.0, dh as f64),
        ];
        let quad_pts = q.map(|p| (p.x as f64, p.y as f64));
        let to_doc = homography(quad_pts, rect);
        let canvas = RgbImage::from_fn(900, 1100, |x, y| {
            let (u, v) = apply(&to_doc, x as f64 + 0.5, y as f64 + 0.5);
            if u < 0.0 || v < 0.0 || u >= dw as f64 || v >= dh as f64 {
                Rgb([90, 90, 90])
            } else {
                let g = doc(u, v);
                Rgb([g, g, g])
            }
        });

        let out = warp_page(canvas, &quad, MAX_LONG_SIDE, &never()).unwrap();
        let (sx, sy) = (
            out.width() as f64 / dw as f64,
            out.height() as f64 / dh as f64,
        );
        for (mx, my) in markers {
            let (ex, ey) = (mx * sx, my * sy);
            let (fx, fy) = dark_centroid(&out, ex, ey, 12);
            assert!(
                (fx - ex).abs() <= 1.5 && (fy - ey).abs() <= 1.5,
                "marker expected ({ex:.1}, {ey:.1}) found ({fx:.1}, {fy:.1})"
            );
        }
    }

    #[test]
    fn illumination_removes_synthetic_shadow() {
        let (w, h) = (800u32, 600u32);
        let page = text_page(w, h, 7);
        let mut img = GrayImage::new(w, h);
        let mut is_text = vec![false; (w * h) as usize];
        for (x, y, p) in page.enumerate_pixels() {
            let shade = 0.4 + 0.6 * x as f32 / (w - 1) as f32;
            let text = p[0] < 128;
            is_text[(y * w + x) as usize] = text;
            let base = if text { 40.0 } else { 200.0 };
            img.put_pixel(x, y, Luma([(base * shade).round() as u8]));
        }
        normalize_illumination_gray(&mut img, &never()).unwrap();

        let (mut sum, mut sum2, mut n) = (0.0f64, 0.0f64, 0.0f64);
        let mut darkest_bg = 255u8;
        let mut lightest_text = 0u8;
        for (i, p) in img.pixels().enumerate() {
            let v = p[0];
            if is_text[i] {
                lightest_text = lightest_text.max(v);
            } else {
                sum += v as f64;
                sum2 += (v as f64) * (v as f64);
                n += 1.0;
                darkest_bg = darkest_bg.min(v);
            }
        }
        let mean = sum / n;
        let std = (sum2 / n - mean * mean).max(0.0).sqrt();
        assert!(
            std < 6.0,
            "background std {std:.2} (mean {mean:.1}, min {darkest_bg})"
        );
        assert!(lightest_text <= 80, "text pixel reached {lightest_text}");
    }

    #[test]
    fn illumination_rgb_normalizes_each_channel() {
        let (w, h) = (400u32, 300u32);
        let mut img = RgbImage::from_fn(w, h, |x, _| {
            let shade = 0.5 + 0.5 * x as f32 / (w - 1) as f32;
            Rgb([
                (220.0 * shade) as u8,
                (200.0 * shade) as u8,
                (180.0 * shade) as u8,
            ])
        });
        normalize_illumination_rgb(&mut img, &never()).unwrap();
        for p in img.pixels() {
            for c in 0..3 {
                assert!(p[c] >= 235, "channel {c} stayed at {}", p[c]);
            }
        }
    }

    #[test]
    fn clahe_raises_low_contrast() {
        let mut rng = Rng(11);
        let mut img = GrayImage::from_fn(512, 512, |_, _| Luma([110 + rng.below(31) as u8]));
        clahe_gray(
            &mut img,
            DEFAULT_CLAHE_CLIP,
            DEFAULT_CLAHE_TILES,
            false,
            &never(),
        )
        .unwrap();
        let min = img.pixels().map(|p| p[0]).min().unwrap();
        let max = img.pixels().map(|p| p[0]).max().unwrap();
        assert!(max - min >= 120, "range {min}..{max}");

        for value in [0u8, 30, 128, 250, 255] {
            let mut flat = GrayImage::from_pixel(300, 200, Luma([value]));
            clahe_gray(
                &mut flat,
                DEFAULT_CLAHE_CLIP,
                DEFAULT_CLAHE_TILES,
                false,
                &never(),
            )
            .unwrap();
            for p in flat.pixels() {
                assert!(
                    (p[0] as i32 - value as i32).abs() <= 1,
                    "{value} became {}",
                    p[0]
                );
            }
        }
    }

    #[test]
    fn sauvola_strips_equal_full_integral() {
        let mut rng = Rng(42);
        let img = GrayImage::from_fn(1700, 2300, |_, _| Luma([rng.below(256) as u8]));
        let reference =
            sauvola_full_reference(&img, DEFAULT_SAUVOLA_WINDOW_MIN | 1, DEFAULT_SAUVOLA_K);
        for strip in [64u32, 1, 37, 2300] {
            let out = sauvola(
                &img,
                DEFAULT_SAUVOLA_WINDOW_MIN | 1,
                DEFAULT_SAUVOLA_K,
                strip,
                &never(),
            )
            .unwrap();
            assert!(
                out == reference,
                "strip_rows {strip} differs from the full integral"
            );
        }
    }

    #[test]
    fn sauvola_memory_is_strip_bounded() {
        let window = sauvola_window(2480, 3508);
        let scratch = SauvolaScratch::new(2480, 3508, window, DEFAULT_SAUVOLA_STRIP_ROWS);
        assert!(
            scratch.bytes() < 16 * 1024 * 1024,
            "{} bytes",
            scratch.bytes()
        );
    }

    #[test]
    fn sauvola_separates_text_from_normalized_background() {
        let (w, h) = (1240u32, 1754u32);
        let page = text_page(w, h, 3);
        let mut rng = Rng(5);
        let mut img = GrayImage::from_fn(w, h, |x, y| {
            let shade = 0.55 + 0.45 * y as f32 / (h - 1) as f32;
            let base = if page.get_pixel(x, y)[0] < 128 {
                60.0
            } else {
                210.0
            };
            let noise = rng.below(13) as f32 - 6.0;
            Luma([(base * shade + noise).clamp(0.0, 255.0) as u8])
        });
        normalize_illumination_gray(&mut img, &never()).unwrap();
        let window = sauvola_window(w, h);
        let out = sauvola(
            &img,
            window,
            DEFAULT_SAUVOLA_K,
            DEFAULT_SAUVOLA_STRIP_ROWS,
            &never(),
        )
        .unwrap();
        let (mut text, mut text_black, mut bg, mut bg_white) = (0u32, 0u32, 0u32, 0u32);
        for (x, y, p) in out.enumerate_pixels() {
            assert!(p[0] == 0 || p[0] == 255);
            if page.get_pixel(x, y)[0] < 128 {
                text += 1;
                text_black += (p[0] == 0) as u32;
            } else {
                bg += 1;
                bg_white += (p[0] == 255) as u32;
            }
        }
        assert!(
            text_black as f64 / text as f64 >= 0.95,
            "text kept {text_black}/{text}"
        );
        assert!(
            bg_white as f64 / bg as f64 >= 0.99,
            "background kept {bg_white}/{bg}"
        );
    }

    #[test]
    fn speck_filter_keeps_dots_near_letters() {
        let (w, h) = (200u32, 120u32);
        let mut img = vec![255u8; (w * h) as usize];
        let mut fill = |x0: u32, y0: u32, x1: u32, y1: u32| {
            for y in y0..y1 {
                for x in x0..x1 {
                    img[(y * w + x) as usize] = 0;
                }
            }
        };
        fill(50, 40, 53, 70); // stem
        fill(51, 33, 53, 35); // dot above the stem (i)
        fill(51, 74, 53, 76); // dot below the stem (cedilla)
        fill(100, 60, 140, 63); // horizontal stroke
        fill(115, 54, 117, 56); // two dots above it
        fill(120, 54, 122, 56);
        fill(20, 100, 21, 101); // isolated specks
        fill(170, 20, 172, 22);
        fill(160, 100, 163, 102);
        fill(20, 10, 25, 15); // isolated 5x5 mark, larger than a speck
        let before = img.clone();
        let removed =
            remove_isolated_specks(&mut img, w, h, SPECK_MAX_AREA, SPECK_ISOLATION, &never())
                .unwrap();
        let black = |x: u32, y: u32| img[(y * w + x) as usize] == 0;
        assert_eq!(removed, 3, "removed {removed} components");
        for (x, y) in [(20, 100), (170, 20), (161, 100)] {
            assert!(!black(x, y), "speck at ({x}, {y}) survived");
        }
        for (x, y) in [
            (51, 33),
            (51, 74),
            (115, 54),
            (120, 54),
            (51, 50),
            (110, 61),
            (22, 12),
        ] {
            assert!(black(x, y), "mark at ({x}, {y}) was removed");
        }
        let changed = img.iter().zip(&before).filter(|(a, b)| a != b).count();
        assert_eq!(changed, 1 + 4 + 6);
    }

    #[test]
    fn deskew_fills_corners_with_paper_colour() {
        let (w, h) = (600u32, 800u32);
        let page = text_page(w, h, 27);
        let mut data = Vec::with_capacity((w * h * 3) as usize);
        for p in page.pixels() {
            if p[0] < 128 {
                data.extend_from_slice(&[40, 35, 30]);
            } else {
                data.extend_from_slice(&[240, 230, 200]);
            }
        }
        let paper = estimate_paper_color(&data, w, h, 3);
        for (c, want) in [240u8, 230, 200].into_iter().enumerate() {
            assert!(paper[c].abs_diff(want) <= 2, "paper {paper:?}");
        }
        let rotated = rotate_small_raw(&data, w, h, 3, 2.0, &paper);
        assert_eq!(&rotated[..3], &paper[..]);
        let last = rotated.len() - 3;
        assert_eq!(&rotated[last..], &paper[..]);
    }

    #[test]
    fn clahe_keeps_clean_paper_white() {
        let mut rng = Rng(28);
        let mut img = GrayImage::from_fn(512, 512, |_, _| {
            if rng.below(100) < 6 {
                Luma([30])
            } else {
                Luma([(250 + rng.below(5) as i32 - 2) as u8])
            }
        });
        let paper_std = |img: &GrayImage| {
            let v: Vec<f64> = img
                .pixels()
                .filter(|p| p[0] > 200)
                .map(|p| p[0] as f64)
                .collect();
            let mean = v.iter().sum::<f64>() / v.len() as f64;
            let var = v.iter().map(|x| (x - mean) * (x - mean)).sum::<f64>() / v.len() as f64;
            (mean, var.sqrt())
        };
        let (_, std_in) = paper_std(&img);
        clahe_gray(
            &mut img,
            DEFAULT_CLAHE_CLIP,
            DEFAULT_CLAHE_TILES,
            true,
            &never(),
        )
        .unwrap();
        let (mean, std) = paper_std(&img);
        assert!(
            mean >= 245.0 && std <= std_in + 0.5,
            "paper {mean:.1} std {std:.2} (in {std_in:.2})"
        );
        let text_max = img
            .pixels()
            .filter(|p| p[0] <= 200)
            .map(|p| p[0])
            .max()
            .unwrap();
        assert!(text_max <= 45, "text lightened to {text_max}");
    }

    #[test]
    fn unsharp_increases_edge_contrast() {
        // Vertical step edge 100 | 160 between columns 31 and 32.
        let mut img = GrayImage::from_fn(64, 32, |x, _| Luma([if x < 32 { 100 } else { 160 }]));
        let before = img.get_pixel(32, 16)[0] as i32 - img.get_pixel(31, 16)[0] as i32;
        unsharp_gray(&mut img, DEFAULT_UNSHARP_SIGMA, 1.0, &never()).unwrap();
        let after = img.get_pixel(32, 16)[0] as i32 - img.get_pixel(31, 16)[0] as i32;
        assert!(after > before + 10, "edge step {before} -> {after}");
        let max = img.pixels().map(|p| p[0]).max().unwrap();
        let min = img.pixels().map(|p| p[0]).min().unwrap();
        assert!(max > 160 && min < 100, "no overshoot: {min}..{max}");
    }

    #[test]
    fn skew_estimate_recovers_rotation() {
        for (seed, angle) in [(1u64, 1.75f32), (2, -2.5), (3, 0.0)] {
            let page = text_page(1600, 1200, seed);
            let rotated = rotate_small(&page, angle);
            let binary = skew_binary_quarter(rotated.as_raw(), 1600, 1200, 1);
            let estimate = estimate_skew_degrees(&binary);
            assert!(
                (estimate + angle).abs() <= 0.25,
                "rotated {angle}, estimated {estimate}"
            );
        }
    }

    #[test]
    fn process_page_writes_jpeg_or_png_by_mode() {
        let dir = test_dir("modes");
        let input = dir.join("orig.jpg");
        let gray = text_page(900, 1200, 4);
        let rgb = RgbImage::from_fn(900, 1200, |x, y| {
            let v = gray.get_pixel(x, y)[0];
            Rgb([v, v.saturating_sub(10), v.saturating_sub(20)])
        });
        write_jpeg(&input, &rgb);

        for (mode, encoding) in [
            (ColorMode::Color, PageEncoding::Jpeg),
            (ColorMode::Gray, PageEncoding::Jpeg),
            (ColorMode::BlackWhite, PageEncoding::Bilevel),
        ] {
            let output = dir.join(format!("{mode:?}.out"));
            let info = process_page(
                ProcessRequest {
                    original_path: input.to_string_lossy().into_owned(),
                    quad: full_quad(900, 1200),
                    rotation_quarters: 1,
                    mode,
                    params: default_params(),
                    output_path: output.to_string_lossy().into_owned(),
                },
                never(),
            )
            .unwrap();
            assert_eq!(info.encoding, encoding);
            assert_eq!(
                (info.width, info.height),
                (1200, 900),
                "quarter turn swaps sides"
            );
            let bytes = std::fs::read(&output).unwrap();
            assert!(!part_path(&output).exists());
            match encoding {
                PageEncoding::Jpeg => assert_eq!(&bytes[..2], &[0xFF, 0xD8]),
                PageEncoding::Bilevel => {
                    assert_eq!(&bytes[..4], b"\x89PNG");
                    let decoded = image::load_from_memory(&bytes).unwrap();
                    assert_eq!(decoded.color(), image::ColorType::L8);
                    assert!(
                        decoded
                            .to_luma8()
                            .pixels()
                            .all(|p| p[0] == 0 || p[0] == 255)
                    );
                }
            }
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn cancel_between_stages_removes_part() {
        let dir = test_dir("cancel");
        let input = dir.join("orig.jpg");
        write_jpeg(
            &input,
            &RgbImage::from_pixel(400, 500, Rgb([200, 200, 200])),
        );
        let output = dir.join("page.jpg");
        let token = CancelToken::new();
        token.cancel();
        let result = process_page(
            ProcessRequest {
                original_path: input.to_string_lossy().into_owned(),
                quad: full_quad(400, 500),
                rotation_quarters: 0,
                mode: ColorMode::Color,
                params: default_params(),
                output_path: output.to_string_lossy().into_owned(),
            },
            token,
        );
        assert!(matches!(result, Err(ScanError::Cancelled)), "{result:?}");
        assert!(!output.exists());
        assert!(!part_path(&output).exists());

        // A token cancelled before the write stage leaves nothing behind either.
        let late = CancelToken::new();
        let mut stages = 0;
        let result = process_page_with_hook(
            &ProcessRequest {
                original_path: input.to_string_lossy().into_owned(),
                quad: full_quad(400, 500),
                rotation_quarters: 0,
                mode: ColorMode::BlackWhite,
                params: default_params(),
                output_path: output.to_string_lossy().into_owned(),
            },
            &late,
            &mut |stage, _| {
                stages += 1;
                if stage == Stage::Binarize {
                    late.cancel();
                }
            },
        );
        assert!(matches!(result, Err(ScanError::Cancelled)), "{result:?}");
        assert!(stages > 3);
        assert!(!output.exists());
        assert!(!part_path(&output).exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    #[allow(non_snake_case)]
    fn extremeAspectAndHugeImageAreCapped() {
        let dir = test_dir("huge");
        for (w, h) in [(12000u32, 1000u32), (8200, 6150)] {
            let input = dir.join(format!("{w}x{h}.jpg"));
            let gray = text_page(w, h, 8);
            let rgb = RgbImage::from_fn(w, h, |x, y| {
                let v = gray.get_pixel(x, y)[0];
                Rgb([v, v, v])
            });
            drop(gray);
            write_jpeg(&input, &rgb);
            drop(rgb);

            let (img, scale) = decode_capped(&input, MAX_LONG_SIDE).unwrap();
            assert_eq!(img.width().max(img.height()), MAX_LONG_SIDE);
            let aspect_in = w as f64 / h as f64;
            let aspect_out = img.width() as f64 / img.height() as f64;
            assert!(
                (aspect_out / aspect_in - 1.0).abs() <= 0.005,
                "{aspect_in} -> {aspect_out}"
            );
            assert!((scale - MAX_LONG_SIDE as f32 / w.max(h) as f32).abs() < 1e-4);
            drop(img);

            for mode in [ColorMode::Color, ColorMode::BlackWhite] {
                let output = dir.join(format!("{w}x{h}-{mode:?}.out"));
                let info = process_page(
                    ProcessRequest {
                        original_path: input.to_string_lossy().into_owned(),
                        quad: full_quad(w, h),
                        rotation_quarters: 0,
                        mode,
                        params: default_params(),
                        output_path: output.to_string_lossy().into_owned(),
                    },
                    never(),
                )
                .unwrap();
                assert!(info.width.max(info.height) <= MAX_LONG_SIDE);
            }
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Minimal EXIF APP1 segment: a little-endian TIFF header whose single IFD
    /// entry is the orientation tag, followed by a GPS marker string.
    fn exif_segment(orientation: u16) -> Vec<u8> {
        let mut tiff = Vec::new();
        tiff.extend_from_slice(b"II*\0");
        tiff.extend_from_slice(&8u32.to_le_bytes());
        tiff.extend_from_slice(&1u16.to_le_bytes());
        tiff.extend_from_slice(&0x0112u16.to_le_bytes());
        tiff.extend_from_slice(&3u16.to_le_bytes());
        tiff.extend_from_slice(&1u32.to_le_bytes());
        tiff.extend_from_slice(&orientation.to_le_bytes());
        tiff.extend_from_slice(&[0, 0]);
        tiff.extend_from_slice(&0u32.to_le_bytes());
        tiff.extend_from_slice(b"GPSInfo 41.0N 29.0E");
        let mut payload = b"Exif\0\0".to_vec();
        payload.extend_from_slice(&tiff);
        let mut seg = vec![0xFF, 0xE1];
        seg.extend_from_slice(&((payload.len() + 2) as u16).to_be_bytes());
        seg.extend_from_slice(&payload);
        seg
    }

    fn jpeg_with_exif(path: &Path, img: &RgbImage, orientation: u16) {
        let mut plain = Vec::new();
        img.write_to(
            &mut std::io::Cursor::new(&mut plain),
            image::ImageFormat::Jpeg,
        )
        .unwrap();
        let mut bytes = plain[..2].to_vec();
        bytes.extend_from_slice(&exif_segment(orientation));
        bytes.extend_from_slice(&plain[2..]);
        std::fs::write(path, bytes).unwrap();
    }

    fn contains(haystack: &[u8], needle: &[u8]) -> bool {
        haystack.windows(needle.len()).any(|w| w == needle)
    }

    #[test]
    fn output_has_no_metadata() {
        let dir = test_dir("metadata");
        let input = dir.join("orig.jpg");
        let gray = text_page(600, 800, 6);
        let rgb = RgbImage::from_fn(600, 800, |x, y| {
            let v = gray.get_pixel(x, y)[0];
            Rgb([v, v, v])
        });
        jpeg_with_exif(&input, &rgb, 1);
        assert!(contains(&std::fs::read(&input).unwrap(), b"Exif"));
        for mode in [ColorMode::Color, ColorMode::Gray, ColorMode::BlackWhite] {
            let output = dir.join(format!("{mode:?}.out"));
            process_page(
                ProcessRequest {
                    original_path: input.to_string_lossy().into_owned(),
                    quad: full_quad(600, 800),
                    rotation_quarters: 0,
                    mode,
                    params: default_params(),
                    output_path: output.to_string_lossy().into_owned(),
                },
                never(),
            )
            .unwrap();
            let bytes = std::fs::read(&output).unwrap();
            assert!(!contains(&bytes, b"Exif"), "{mode:?} kept Exif");
            assert!(!contains(&bytes, b"GPS"), "{mode:?} kept GPS");
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn decode_applies_exif_orientation_as_guard() {
        let dir = test_dir("orientation");
        let input = dir.join("rotated.jpg");
        jpeg_with_exif(
            &input,
            &RgbImage::from_pixel(300, 200, Rgb([180, 180, 180])),
            6,
        );
        let (img, scale) = decode_capped(&input, MAX_LONG_SIDE).unwrap();
        assert_eq!((img.width(), img.height()), (200, 300));
        assert_eq!(scale, 1.0);
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Per-stage timings on an A4 page at 300 dpi; run with
    /// `--release -- --ignored --nocapture stage_timings`.
    #[test]
    #[ignore]
    fn stage_timings_a4_300dpi() {
        let dir = test_dir("timings");
        let input = dir.join("a4.jpg");
        let gray = text_page(2480, 3508, 12);
        let rgb = RgbImage::from_fn(2480, 3508, |x, y| {
            let v = gray.get_pixel(x, y)[0];
            let shade = 0.6 + 0.4 * x as f32 / 2479.0;
            let c = (v as f32 * shade) as u8;
            Rgb([c, c, c])
        });
        drop(gray);
        write_jpeg(&input, &rgb);
        drop(rgb);
        for mode in [ColorMode::Color, ColorMode::Gray, ColorMode::BlackWhite] {
            let output = dir.join(format!("{mode:?}.out"));
            let request = ProcessRequest {
                original_path: input.to_string_lossy().into_owned(),
                quad: DocumentQuad {
                    top_left: pt(30.0, 25.0),
                    top_right: pt(2450.0, 40.0),
                    bottom_right: pt(2460.0, 3490.0),
                    bottom_left: pt(20.0, 3480.0),
                },
                rotation_quarters: 0,
                mode,
                params: default_params(),
                output_path: output.to_string_lossy().into_owned(),
            };
            let mut line = String::new();
            let start = std::time::Instant::now();
            process_page_with_hook(&request, &never(), &mut |stage, elapsed| {
                line.push_str(&format!(" {stage:?}={}ms", elapsed.as_millis()));
            })
            .unwrap();
            println!("{mode:?} total={}ms:{line}", start.elapsed().as_millis());
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// A4 gray page at 300 dpi: paper 225, groups of 1 px text strokes every
    /// 60 rows, a hand shadow that halves the light left of column 1200 with
    /// a logistic edge of scale `edge`, and Gaussian-like noise.
    fn shadowed_page(edge: f32, seed: u64) -> GrayImage {
        let (w, h) = (2480u32, 3508u32);
        let mut rng = Rng(seed);
        GrayImage::from_fn(w, h, |x, y| {
            let shade = 0.5 + 0.5 / (1.0 + (-(x as f32 - 1200.0) / edge).exp());
            let in_text = (100..h - 100).contains(&y)
                && (y - 100) % 60 < 20
                && (y - 100) % 5 == 0
                && (150..w - 150).contains(&x);
            let base = if in_text { 40.0 } else { 225.0 };
            let noise = (rng.below(7) + rng.below(7)) as f32 - 6.0;
            Luma([(base * shade + noise).round().clamp(0.0, 255.0) as u8])
        })
    }

    #[test]
    fn illumination_keeps_paper_white_at_soft_shadow_edges() {
        // Edge widths are 10–90 % transition widths; a logistic of scale s
        // spans 4.39 s between those levels.
        for width in [30.0f32, 60.0, 90.0] {
            let edge = width / 4.39;
            let mut img = shadowed_page(edge, 21);
            normalize_illumination_gray(&mut img, &never()).unwrap();
            // Paper bands between text groups: rows 125..155 of every 60-row period.
            let mut worst = (255.0f64, 0u32, 0u32);
            let mut y0 = 100u32;
            while y0 + 60 < 3408 {
                for x in 150..2330u32 {
                    let mean = (y0 + 25..y0 + 55)
                        .map(|y| img.get_pixel(x, y)[0] as f64)
                        .sum::<f64>()
                        / 30.0;
                    if mean < worst.0 {
                        worst = (mean, x, y0);
                    }
                }
                y0 += 600;
            }
            assert!(
                worst.0 >= 240.0,
                "edge width {width}: paper mean {:.1} at x {} band {}",
                worst.0,
                worst.1,
                worst.2
            );
        }
    }

    /// Smooth texture with zero mean and unit standard deviation: bilinear
    /// interpolation of a seeded random grid with 24 px cells.
    fn texture(w: u32, h: u32, seed: u64) -> Vec<f32> {
        let cell = 24usize;
        let (gw, gh) = (w as usize / cell + 2, h as usize / cell + 2);
        let mut rng = Rng(seed);
        let grid: Vec<f32> = (0..gw * gh)
            .map(|_| rng.below(1001) as f32 / 1000.0 - 0.5)
            .collect();
        let mut out = Vec::with_capacity((w * h) as usize);
        for y in 0..h as usize {
            let (gy, fy) = (y / cell, (y % cell) as f32 / cell as f32);
            for x in 0..w as usize {
                let (gx, fx) = (x / cell, (x % cell) as f32 / cell as f32);
                let g = |xx: usize, yy: usize| grid[yy * gw + xx];
                let top = g(gx, gy) * (1.0 - fx) + g(gx + 1, gy) * fx;
                let bottom = g(gx, gy + 1) * (1.0 - fx) + g(gx + 1, gy + 1) * fx;
                out.push(top * (1.0 - fy) + bottom * fy);
            }
        }
        let mean = out.iter().sum::<f32>() / out.len() as f32;
        let var = out.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / out.len() as f32;
        let sd = var.sqrt();
        out.iter_mut().for_each(|v| *v = (*v - mean) / sd);
        out
    }

    /// A4 page, paper 225 with noise, one 600×600 picture at (800, 2400)
    /// given per picture pixel by `picture`.
    fn page_with_picture(seed: u64, picture: impl Fn(usize) -> [f32; 3]) -> RgbImage {
        let mut rng = Rng(seed);
        RgbImage::from_fn(2480, 3508, |x, y| {
            let noise = (rng.below(7) + rng.below(7)) as f32 - 6.0;
            let base = if (800..1400).contains(&x) && (2400..3000).contains(&y) {
                picture(((y - 2400) * 600 + (x - 800)) as usize)
            } else {
                [225.0; 3]
            };
            Rgb(base.map(|v| (v + noise).round().clamp(0.0, 255.0) as u8))
        })
    }

    fn picture_mean(img: &RgbImage, c: usize) -> f64 {
        let mut sum = 0.0f64;
        for y in 2400..3000 {
            for x in 800..1400 {
                sum += img.get_pixel(x, y)[c] as f64;
            }
        }
        sum / 360_000.0
    }

    #[test]
    fn illumination_keeps_textured_and_flat_pictures() {
        // Pictures keep their tone: the output mean stays within 25 levels of
        // the input mean rescaled by the paper level (225 -> 255).
        for (seed, mean, sd) in [
            (31u64, 70.0f32, 15.0f32),
            (32, 110.0, 20.0),
            (33, 110.0, 0.0),
        ] {
            let tex = texture(600, 600, seed);
            let page = page_with_picture(seed, |i| [mean + sd * tex[i]; 3]);
            let mut gray = GrayImage::from_fn(2480, 3508, |x, y| Luma([page.get_pixel(x, y)[0]]));
            normalize_illumination_gray(&mut gray, &never()).unwrap();
            let out = RgbImage::from_fn(2480, 3508, |x, y| {
                let v = gray.get_pixel(x, y)[0];
                Rgb([v, v, v])
            });
            let got = picture_mean(&out, 0);
            let want = mean as f64 * 255.0 / 225.0;
            assert!(
                (got - want).abs() <= 25.0,
                "picture mean {mean} sd {sd}: got {got:.1}, want {want:.1}"
            );
            let paper = gray.get_pixel(1600, 2700)[0];
            assert!(paper >= 240, "paper next to the picture is {paper}");
        }
    }

    #[test]
    fn illumination_keeps_skin_tone_picture() {
        let tex = texture(600, 600, 34);
        let skin = [200.0f32, 150.0, 120.0];
        let mut img = page_with_picture(34, |i| skin.map(|v| v + 8.0 * tex[i]));
        normalize_illumination_rgb(&mut img, &never()).unwrap();
        let means: Vec<f64> = (0..3).map(|c| picture_mean(&img, c)).collect();
        for c in 0..3 {
            let want = skin[c] as f64 * 255.0 / 225.0;
            assert!(
                (means[c] - want).abs() <= 25.0,
                "channel {c}: got {:.1}, want {want:.1}",
                means[c]
            );
        }
        let (gr, br) = (means[1] / means[0], means[2] / means[0]);
        assert!(
            (gr - 0.75).abs() <= 0.05 && (br - 0.6).abs() <= 0.05,
            "hue changed: {means:?}"
        );
    }

    #[test]
    fn illumination_keeps_dark_photo() {
        let (w, h) = (2480u32, 3508u32);
        let mut rng = Rng(22);
        let mut img = GrayImage::from_fn(w, h, |x, y| {
            let photo = (800..1400).contains(&x) && (2400..3000).contains(&y);
            let base = if photo { 70.0 } else { 225.0 };
            let noise = (rng.below(7) + rng.below(7)) as f32 - 6.0;
            Luma([(base + noise).round() as u8])
        });
        normalize_illumination_gray(&mut img, &never()).unwrap();
        let mut sum = 0.0f64;
        for y in 2400..3000 {
            for x in 800..1400 {
                sum += img.get_pixel(x, y)[0] as f64;
            }
        }
        let mean = sum / 360_000.0;
        assert!(mean <= 120.0, "photo mean became {mean:.1}");
        let paper = img.get_pixel(1600, 2700)[0];
        assert!(paper >= 240, "paper next to the photo is {paper}");
    }

    #[test]
    fn sauvola_keeps_light_pencil() {
        let (w, h) = (900u32, 600u32);
        let mut rng = Rng(23);
        let mut stroke = vec![false; (w * h) as usize];
        let mut img =
            GrayImage::from_fn(w, h, |_, _| Luma([(250 + rng.below(5) as i32 - 2) as u8]));
        for (i, v) in [195u8, 200, 205, 210].into_iter().enumerate() {
            let y0 = 100.0 + i as f32 * 120.0;
            for x in 100..800u32 {
                let y = (y0 + 20.0 * (x as f32 / 40.0).sin()) as u32;
                for yy in y..y + 3 {
                    img.put_pixel(x, yy, Luma([v]));
                    stroke[(yy * w + x) as usize] = true;
                }
            }
        }
        let window = sauvola_window(2480, 3508);
        let out = sauvola(&img, window, DEFAULT_SAUVOLA_K, 64, &never()).unwrap();
        let (mut kept, mut total, mut paper_black) = (0u32, 0u32, 0u32);
        for (i, p) in out.pixels().enumerate() {
            if stroke[i] {
                total += 1;
                kept += (p[0] == 0) as u32;
            } else {
                paper_black += (p[0] == 0) as u32;
            }
        }
        assert!(
            kept as f64 >= 0.95 * total as f64,
            "pencil kept {kept}/{total}"
        );
        assert_eq!(paper_black, 0, "paper turned black");
    }

    #[test]
    fn stroke_cap_keeps_blurred_print_at_printed_width() {
        // Dark 4 px bars on paper, blurred like a phone photo: Sauvola alone
        // counts the blurred rim as ink (about 1.5 times the printed area);
        // the midpoint cap must bring the ink area back to the printed area
        // without dropping a bar or the pencil line drawn beside them.
        let (w, h) = (800u32, 300u32);
        let mut printed = vec![false; (w * h) as usize];
        let mut pencil = vec![false; (w * h) as usize];
        let mut img = GrayImage::from_pixel(w, h, Luma([238]));
        for x0 in (40..560).step_by(24) {
            for y in 40..260 {
                for x in x0..x0 + 4 {
                    img.put_pixel(x, y, Luma([35]));
                    printed[(y * w + x) as usize] = true;
                }
            }
        }
        for y in 40..260 {
            for x in 680..683 {
                img.put_pixel(x, y, Luma([170]));
                pencil[(y * w + x) as usize] = true;
            }
        }
        let img = image::imageops::blur(&img, 1.3);
        let window = sauvola_window(2480, 3508);
        let mut out = sauvola(&img, window, DEFAULT_SAUVOLA_K, 64, &never())
            .unwrap()
            .into_raw();
        cap_at_stroke_midpoint(
            img.as_raw(),
            &mut out,
            w,
            h,
            stroke_radius(window),
            &never(),
        )
        .unwrap();
        let ink = |mask: &[bool]| {
            out.iter()
                .zip(mask)
                .filter(|(v, m)| **m && **v == 0)
                .count()
        };
        let printed_area = printed.iter().filter(|m| **m).count();
        let ink_left = out
            .iter()
            .enumerate()
            .filter(|(i, v)| (*i as u32 % w) < 600 && **v == 0)
            .count();
        let ratio = ink_left as f64 / printed_area as f64;
        assert!((0.9..=1.15).contains(&ratio), "ink/printed area {ratio:.2}");
        assert!(ink(&printed) as f64 >= 0.9 * printed_area as f64);
        let pencil_area = pencil.iter().filter(|m| **m).count();
        assert!(
            ink(&pencil) as f64 >= 0.9 * pencil_area as f64,
            "pencil lost: {} of {pencil_area}",
            ink(&pencil)
        );
    }

    #[test]
    fn running_extremes_match_brute_force() {
        let mut state = 7u32;
        for (width, radius) in [(1usize, 2usize), (5, 4), (9, 4), (37, 2), (64, 3)] {
            let row: Vec<u8> = (0..width)
                .map(|_| {
                    state = state.wrapping_mul(1_103_515_245).wrapping_add(12_345);
                    (state >> 16) as u8
                })
                .collect();
            let mut ext = RunningExtremes::new(width, radius);
            let (mut lo, mut hi) = (vec![0u8; width], vec![0u8; width]);
            ext.run(&row, &mut lo, &mut hi);
            for x in 0..width {
                let win = &row[x.saturating_sub(radius)..(x + radius + 1).min(width)];
                assert_eq!(
                    lo[x],
                    *win.iter().min().unwrap(),
                    "min w{width} r{radius} x{x}"
                );
                assert_eq!(
                    hi[x],
                    *win.iter().max().unwrap(),
                    "max w{width} r{radius} x{x}"
                );
            }
        }
    }

    #[test]
    fn stroke_cap_keeps_light_strokes_beside_print() {
        // A pencil or ballpoint stroke 1–3 px from a dark printed bar, as a
        // correction or underline touching the print. Its darkest
        // neighbour is the print, not the stroke itself, so a cap that took
        // the print as the stroke's ink level would erase it. The cap may
        // not remove what Sauvola keeps here. A 1 px stroke 1 px from the
        // print is no longer separate after the blur: it counts as kept
        // when its row has ink on the stroke or in the gap, joined to the
        // print.
        let window = sauvola_window(2480, 3508);
        let mut report = Vec::new();
        let mut lost = Vec::new();
        for (light, thick) in [(170u8, 2u32), (150, 2), (120, 2), (110, 1), (130, 1)] {
            for gap in [1u32, 2, 3] {
                let (w, h) = (200u32, 120u32);
                let mut img = GrayImage::from_pixel(w, h, Luma([238]));
                for y in 20..100 {
                    for x in 60..65 {
                        img.put_pixel(x, y, Luma([35]));
                    }
                    for x in 65 + gap..65 + gap + thick {
                        img.put_pixel(x, y, Luma([light]));
                    }
                }
                let img = image::imageops::blur(&img, 1.3);
                let from = if thick == 1 && gap == 1 { 65 } else { 65 + gap };
                let rows_kept = |o: &[u8]| {
                    (20..100u32)
                        .filter(|&y| (from..65 + gap + thick).any(|x| o[(y * w + x) as usize] == 0))
                        .count()
                };
                let mut out = sauvola(&img, window, DEFAULT_SAUVOLA_K, 64, &never())
                    .unwrap()
                    .into_raw();
                let plain = rows_kept(&out);
                cap_at_stroke_midpoint(
                    img.as_raw(),
                    &mut out,
                    w,
                    h,
                    stroke_radius(window),
                    &never(),
                )
                .unwrap();
                let capped = rows_kept(&out);
                report.push(format!("{light}/{thick}px gap {gap}: {plain} -> {capped}"));
                if (capped as f64) < 0.9 * plain as f64 {
                    lost.push((light, thick, gap, plain, capped));
                }
            }
        }
        eprintln!("{}", report.join("\n"));
        assert!(
            lost.is_empty(),
            "strokes erased (light, px, gap, sauvola rows, capped rows): {lost:?}"
        );
    }

    #[test]
    fn skew_ignores_text_free_texture() {
        // Quarter-scale binary inputs without text lines: random dots and
        // random blobs. Neither has a dominant line direction.
        let (w, h) = (620u32, 877u32);
        for seed in 0..6u64 {
            let mut rng = Rng(seed + 100);
            let mut dots = GrayImage::from_pixel(w, h, Luma([255]));
            for _ in 0..20_000 {
                let (x, y) = (rng.below(w as u64) as u32, rng.below(h as u64) as u32);
                dots.put_pixel(x, y, Luma([0]));
            }
            assert_eq!(estimate_skew_degrees(&dots), 0.0, "dots seed {seed}");

            let mut blobs = GrayImage::from_pixel(w, h, Luma([255]));
            for _ in 0..400 {
                let (cx, cy) = (rng.below(w as u64) as i64, rng.below(h as u64) as i64);
                for _ in 0..50 {
                    let dx = (rng.below(9) + rng.below(9)) as i64 - 8;
                    let dy = (rng.below(9) + rng.below(9)) as i64 - 8;
                    let (x, y) = (cx + dx, cy + dy);
                    if x >= 0 && y >= 0 && x < w as i64 && y < h as i64 {
                        blobs.put_pixel(x as u32, y as u32, Luma([0]));
                    }
                }
            }
            assert_eq!(estimate_skew_degrees(&blobs), 0.0, "blobs seed {seed}");
        }
    }

    #[test]
    fn clean_page_paper_stays_white_in_color_and_gray() {
        let dir = test_dir("clean");
        let input = dir.join("orig.jpg");
        let (w, h) = (1240u32, 1754u32);
        let page = text_page(w, h, 24);
        let mut rng = Rng(25);
        let rgb = RgbImage::from_fn(w, h, |x, y| {
            if page.get_pixel(x, y)[0] < 128 {
                Rgb([30, 30, 30])
            } else {
                let n = rng.below(5) as i32 - 2;
                Rgb([(232 + n) as u8, (228 + n) as u8, (218 + n) as u8])
            }
        });
        write_jpeg(&input, &rgb);
        let text: Vec<u8> = page
            .pixels()
            .map(|p| if p[0] < 128 { 255 } else { 0 })
            .collect();
        let near_text = max_filter(&text, w as usize, h as usize, 6);

        for mode in [ColorMode::Color, ColorMode::Gray] {
            let output = dir.join(format!("{mode:?}.jpg"));
            let mut params = default_params();
            params.deskew = false;
            process_page(
                ProcessRequest {
                    original_path: input.to_string_lossy().into_owned(),
                    quad: full_quad(w, h),
                    rotation_quarters: 0,
                    mode,
                    params,
                    output_path: output.to_string_lossy().into_owned(),
                },
                never(),
            )
            .unwrap();
            let out = image::open(&output).unwrap().into_rgb8();
            for c in 0..3 {
                let (mut sum, mut sum2, mut n) = (0.0f64, 0.0f64, 0.0f64);
                for (x, y, p) in out.enumerate_pixels() {
                    let border = x < 8 || y < 8 || x >= w - 8 || y >= h - 8;
                    if border || near_text[(y * w + x) as usize] != 0 {
                        continue;
                    }
                    let v = p[c] as f64;
                    sum += v;
                    sum2 += v * v;
                    n += 1.0;
                }
                let mean = sum / n;
                let std = (sum2 / n - mean * mean).max(0.0).sqrt();
                assert!(
                    mean >= 245.0 && std <= 3.0,
                    "{mode:?} channel {c}: paper mean {mean:.1} std {std:.2}"
                );
            }
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn color_clahe_preserves_hue() {
        let (w, h) = (512u32, 512u32);
        let mut rng = Rng(26);
        let mut data = Vec::with_capacity((w * h * 3) as usize);
        for _ in 0..w * h {
            let v = 110.0 + rng.below(31) as f32;
            data.extend_from_slice(&[v as u8, (v * 0.6) as u8, (v * 0.3) as u8]);
        }
        clahe_raw(
            &mut data,
            w,
            h,
            3,
            DEFAULT_CLAHE_CLIP,
            DEFAULT_CLAHE_TILES,
            false,
            &never(),
        )
        .unwrap();
        let mut checked = 0;
        for p in data.chunks_exact(3) {
            let r = p[0] as f32;
            if !(60.0..=250.0).contains(&r) {
                continue;
            }
            checked += 1;
            let (gr, br) = (p[1] as f32 / r, p[2] as f32 / r);
            assert!(
                (gr - 0.6).abs() <= 0.05 && (br - 0.3).abs() <= 0.05,
                "pixel {p:?} changed hue"
            );
        }
        assert!(checked > 10_000, "only {checked} pixels checked");
    }
}
