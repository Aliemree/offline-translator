//! Memory bound of the streaming scan PDF writer.
//!
//! A counting global allocator records the live heap and its peak while 300
//! gray, 20 colour and 20 bilevel A4 pages are written, so the test proves that memory
//! per page stays bounded and does not grow with the page count. It is a separate test binary because the allocator is
//! process-wide.

#![cfg(feature = "scan")]

use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering};

use bindings::scan::{
    CancelToken, PageEncoding, PdfMeta, PdfPageInput, PdfPageMode, QualityPreset, ScanPdfWriter,
    verify_scan_pdf,
};
use image::codecs::jpeg::JpegEncoder;
use image::codecs::png::PngEncoder;
use image::{ExtendedColorType, GrayImage, ImageEncoder, Luma, Rgb, RgbImage};
use std::path::Path;

struct Counting;

static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let p = unsafe { System.alloc(layout) };
        if !p.is_null() {
            grow(layout.size());
        }
        p
    }

    unsafe fn alloc_zeroed(&self, layout: Layout) -> *mut u8 {
        let p = unsafe { System.alloc_zeroed(layout) };
        if !p.is_null() {
            grow(layout.size());
        }
        p
    }

    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        unsafe { System.dealloc(ptr, layout) };
        LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
    }

    unsafe fn realloc(&self, ptr: *mut u8, layout: Layout, new_size: usize) -> *mut u8 {
        let p = unsafe { System.realloc(ptr, layout, new_size) };
        if !p.is_null() {
            LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
            grow(new_size);
        }
        p
    }
}

fn grow(size: usize) {
    let live = LIVE.fetch_add(size, Ordering::Relaxed) + size;
    PEAK.fetch_max(live, Ordering::Relaxed);
}

#[global_allocator]
static ALLOCATOR: Counting = Counting;

const MB: usize = 1024 * 1024;

/// Gray A4 page at 300 dpi with text-like dark bars on light paper.
fn gray_page() -> GrayImage {
    let (w, h) = (2480, 3508);
    GrayImage::from_fn(w, h, |x, y| {
        let line = (y / 58) % 2 == 0 && (y % 58) < 30;
        let word = ((x / 37) * 7 + y / 58) % 5 != 0;
        let inside = x > 240 && x < w - 240 && y > 290 && y < h - 290;
        if inside && line && word && (x + y) % 3 != 0 {
            Luma([35])
        } else {
            Luma([226 - ((x ^ y) % 7) as u8])
        }
    })
}

/// Colour A4 page at 300 dpi: dark text on tinted paper with a coloured
/// picture block.
fn colour_page() -> RgbImage {
    let gray = gray_page();
    RgbImage::from_fn(2480, 3508, |x, y| {
        let v = gray.get_pixel(x, y)[0];
        if (600..1400).contains(&x) && (900..1500).contains(&y) {
            Rgb([(x / 4 % 256) as u8, (y / 3 % 256) as u8, 140])
        } else {
            Rgb([v, v.saturating_sub(6), v.saturating_sub(18)])
        }
    })
}

/// Writes `pages` copies of `src` and returns the heap peak measured during
/// each `add_page`, plus the baseline before the first page.
fn write_document(
    src: &Path,
    encoding: PageEncoding,
    out: &Path,
    pages: usize,
) -> (usize, Vec<usize>, u64) {
    let writer = ScanPdfWriter::create(
        out.to_string_lossy().into_owned(),
        PdfMeta {
            title: "Bellek".to_string(),
            created_at_epoch_s: 1_798_034_700,
            origin: "scan".to_string(),
            subject: None,
            text_font: None,
            text_glyphs: None,
        },
        QualityPreset::Balanced,
    )
    .unwrap();
    let cancel = CancelToken::new();
    let input = PdfPageInput {
        processed_path: src.to_string_lossy().into_owned(),
        encoding,
        mode: PdfPageMode::Image,
        verified: false,
        recognizer: None,
        recognized: None,
        text_paragraphs: Vec::new(),
        append_original: false,
    };
    let baseline = LIVE.load(Ordering::Relaxed);
    let mut peaks = Vec::with_capacity(pages);
    for _ in 0..pages {
        PEAK.store(LIVE.load(Ordering::Relaxed), Ordering::Relaxed);
        writer.add_page(input.clone(), cancel.clone()).unwrap();
        peaks.push(PEAK.load(Ordering::Relaxed));
    }
    let summary = writer.finish().unwrap();
    assert_eq!(summary.page_count as usize, pages);
    verify_scan_pdf(out.to_string_lossy().into_owned(), pages as u32).unwrap();
    (baseline, peaks, summary.bytes)
}

fn write_jpeg(path: &Path, raw: &[u8], color: ExtendedColorType) {
    let mut jpeg = Vec::new();
    JpegEncoder::new_with_quality(&mut jpeg, 92)
        .write_image(raw, 2480, 3508, color)
        .unwrap();
    std::fs::write(path, jpeg).unwrap();
}

/// Both runs live in one test: the counting allocator is process-wide, so
/// parallel tests would disturb each other's peaks.
#[test]
fn page_peak_is_bounded_for_gray_and_colour_documents() {
    let dir = std::env::temp_dir().join(format!("okumahane-pdfmem-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();

    let gray_src = dir.join("gray.jpg");
    write_jpeg(&gray_src, gray_page().as_raw(), ExtendedColorType::L8);
    let (baseline, peaks, bytes) =
        write_document(&gray_src, PageEncoding::Jpeg, &dir.join("gray.pdf"), 300);
    let growth = peaks[1..].iter().max().unwrap() - baseline;
    let p10 = peaks[9];
    let p300 = peaks[299];
    eprintln!(
        "gray: baseline {} KB, max per-page peak growth {:.1} MB, page 10 peak {} KB, page 300 peak {} KB, file {:.1} MB",
        baseline / 1024,
        growth as f64 / MB as f64,
        p10 / 1024,
        p300 / 1024,
        bytes as f64 / MB as f64
    );
    assert!(growth < 50 * MB, "gray peak growth {growth} bytes");
    assert!(p10.abs_diff(p300) < MB, "page 10 {p10} vs page 300 {p300}");

    let colour_src = dir.join("colour.jpg");
    write_jpeg(&colour_src, colour_page().as_raw(), ExtendedColorType::Rgb8);
    let (baseline, peaks, bytes) =
        write_document(&colour_src, PageEncoding::Jpeg, &dir.join("colour.pdf"), 20);
    let growth = peaks[1..].iter().max().unwrap() - baseline;
    let (p2, p20) = (peaks[1], peaks[19]);
    eprintln!(
        "colour: baseline {} KB, max per-page peak growth {:.1} MB, page 2 peak {} KB, page 20 peak {} KB, file {:.1} MB",
        baseline / 1024,
        growth as f64 / MB as f64,
        p2 / 1024,
        p20 / 1024,
        bytes as f64 / MB as f64
    );
    assert!(growth < 50 * MB, "colour peak growth {growth} bytes");
    assert!(p2.abs_diff(p20) < MB, "page 2 {p2} vs page 20 {p20}");

    let bilevel_src = dir.join("bilevel.png");
    let mut bilevel = gray_page();
    for p in bilevel.pixels_mut() {
        p[0] = if p[0] < 128 { 0 } else { 255 };
    }
    let mut png = Vec::new();
    PngEncoder::new(&mut png)
        .write_image(bilevel.as_raw(), 2480, 3508, ExtendedColorType::L8)
        .unwrap();
    std::fs::write(&bilevel_src, png).unwrap();
    drop(bilevel);
    let (baseline, peaks, bytes) =
        write_document(&bilevel_src, PageEncoding::Bilevel, &dir.join("bw.pdf"), 20);
    let growth = peaks[1..].iter().max().unwrap() - baseline;
    let (p2, p20) = (peaks[1], peaks[19]);
    eprintln!(
        "bilevel: baseline {} KB, max per-page peak growth {:.1} MB, page 2 peak {} KB, page 20 peak {} KB, file {:.1} MB",
        baseline / 1024,
        growth as f64 / MB as f64,
        p2 / 1024,
        p20 / 1024,
        bytes as f64 / MB as f64
    );
    assert!(growth < 50 * MB, "bilevel peak growth {growth} bytes");
    assert!(p2.abs_diff(p20) < MB, "page 2 {p2} vs page 20 {p20}");

    std::fs::remove_dir_all(dir).ok();
}
